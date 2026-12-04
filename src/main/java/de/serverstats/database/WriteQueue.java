package de.serverstats.database;

import de.serverstats.stats.PlayerSnapshot;
import de.serverstats.stats.PlayerStats;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

/**
 * Schreib-Queue: pro Spieler nur der neueste Snapshot, absolute und idempotente Writes, Retry mit Backoff.
 * Diff-Zustand ({@link #lastWritten}) wird ausschließlich auf dem Write-Thread angefasst.
 */
public final class WriteQueue {

    private record Pending(PlayerSnapshot snapshot, boolean full, boolean forget) {
        Pending merge(Pending newer) {
            return new Pending(newer.snapshot, full || newer.full, forget || newer.forget);
        }
    }

    private record Written(long playerId, PlayerSnapshot snapshot) {
    }

    private static final long MAX_BACKOFF_MS = 60_000;

    private final Database database;
    private final StatsRepository repository;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Map<UUID, Written> lastWritten = new HashMap<>();
    private final AtomicBoolean drainScheduled = new AtomicBoolean();
    private long backoffMs;

    public WriteQueue(Database database, StatsRepository repository, Logger logger) {
        this.database = database;
        this.repository = repository;
        this.logger = logger;
    }

    /**
     * @param full   alle Blockzeilen ersetzen statt nur geänderte
     * @param forget Diff-Zustand nach dem Schreiben verwerfen (Spieler hat den Server verlassen)
     */
    public void submit(PlayerSnapshot snapshot, boolean full, boolean forget) {
        pending.merge(snapshot.uuid(), new Pending(snapshot, full, forget), Pending::merge);
        scheduleDrain(0);
    }

    private void scheduleDrain(long delayMs) {
        if (!drainScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            database.writeExecutor().schedule(this::drain, delayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException e) {
            drainScheduled.set(false);
        }
    }

    private void drain() {
        drainScheduled.set(false);
        if (drainOnce()) {
            backoffMs = 0;
        } else {
            backoffMs = backoffMs == 0 ? 1_000 : Math.min(backoffMs * 2, MAX_BACKOFF_MS);
            scheduleDrain(backoffMs);
        }
    }

    /** Schreibt alle wartenden Snapshots. {@code false} bei Fehler (Rest bleibt in der Queue). */
    private boolean drainOnce() {
        if (pending.isEmpty()) {
            return true;
        }
        if (!database.isReady()) {
            return false;
        }
        for (UUID uuid : new ArrayList<>(pending.keySet())) {
            Pending entry = pending.remove(uuid);
            if (entry == null) {
                continue;
            }
            try (Connection connection = database.connection()) {
                write(connection, entry);
                database.markAvailable();
            } catch (SQLException e) {
                // Neuerer Snapshot (falls inzwischen eingetroffen) gewinnt, Flags bleiben erhalten.
                pending.merge(uuid, entry, (current, failed) -> failed.merge(current));
                database.markUnavailable(e);
                return false;
            }
        }
        return true;
    }

    private void write(Connection connection, Pending entry) throws SQLException {
        PlayerSnapshot snapshot = entry.snapshot();
        Written previous = lastWritten.get(snapshot.uuid());
        boolean full = entry.full() || previous == null;
        long playerId;
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try {
            if (full || !snapshot.sameRow(previous.snapshot())) {
                playerId = repository.upsertPlayer(connection, snapshot, System.currentTimeMillis());
            } else {
                playerId = previous.playerId();
            }
            Map<String, PlayerStats.BlockCount> blocks = snapshot.stats().blocks();
            if (full) {
                repository.replaceBlocks(connection, playerId, blocks);
            } else {
                Map<String, PlayerStats.BlockCount> before = previous.snapshot().stats().blocks();
                Map<String, PlayerStats.BlockCount> changed = new HashMap<>();
                for (Map.Entry<String, PlayerStats.BlockCount> e : blocks.entrySet()) {
                    if (!Objects.equals(before.get(e.getKey()), e.getValue())) {
                        changed.put(e.getKey(), e.getValue());
                    }
                }
                List<String> removed = new ArrayList<>();
                for (String key : before.keySet()) {
                    if (!blocks.containsKey(key)) {
                        removed.add(key);
                    }
                }
                repository.upsertBlocks(connection, playerId, changed);
                repository.deleteBlocks(connection, playerId, removed);
            }
            connection.commit();
        } catch (SQLException e) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
                // Ursprungsfehler ist relevanter.
            }
            throw e;
        } finally {
            connection.setAutoCommit(autoCommit);
        }
        if (entry.forget()) {
            lastWritten.remove(snapshot.uuid());
        } else {
            lastWritten.put(snapshot.uuid(), new Written(playerId, snapshot));
        }
    }

    /**
     * Schreibt einen Import-Batch in einer Transaktion. Spieler, die in dieser Sitzung online abgeglichen
     * wurden oder auf einen Write warten, werden übersprungen (die Live-Daten sind neuer).
     *
     * @return Anzahl geschriebener Spieler
     */
    public CompletableFuture<Integer> writeImportBatch(List<PlayerSnapshot> batch) {
        CompletableFuture<Integer> result = new CompletableFuture<>();
        try {
            database.writeExecutor().execute(() -> {
                if (!database.isReady()) {
                    result.completeExceptionally(new Database.UnavailableException("Datenbank nicht bereit"));
                    return;
                }
                try (Connection connection = database.connection()) {
                    boolean autoCommit = connection.getAutoCommit();
                    connection.setAutoCommit(false);
                    int written = 0;
                    try {
                        long now = System.currentTimeMillis();
                        for (PlayerSnapshot snapshot : batch) {
                            if (lastWritten.containsKey(snapshot.uuid()) || pending.containsKey(snapshot.uuid())) {
                                continue;
                            }
                            long id = repository.upsertPlayer(connection, snapshot, now);
                            repository.replaceBlocks(connection, id, snapshot.stats().blocks());
                            written++;
                        }
                        connection.commit();
                    } catch (SQLException e) {
                        connection.rollback();
                        throw e;
                    } finally {
                        connection.setAutoCommit(autoCommit);
                    }
                    database.markAvailable();
                    result.complete(written);
                } catch (SQLException e) {
                    database.markUnavailable(e);
                    result.completeExceptionally(e);
                }
            });
        } catch (RejectedExecutionException e) {
            result.completeExceptionally(new Database.UnavailableException("Plugin wird beendet"));
        }
        return result;
    }

    /**
     * Shutdown: leert die Queue innerhalb des Timeouts (blockiert den aufrufenden Thread).
     *
     * @return Anzahl nicht gespeicherter Snapshots
     */
    public int flush(Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!pending.isEmpty()) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            try {
                Future<Boolean> attempt = database.writeExecutor().submit(this::drainOnce);
                boolean ok = attempt.get(remaining, TimeUnit.NANOSECONDS);
                if (!ok) {
                    Thread.sleep(Math.min(1_000, Math.max(1, TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime()))));
                }
            } catch (RejectedExecutionException | ExecutionException | TimeoutException e) {
                break;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        int lost = pending.size();
        if (lost > 0) {
            logger.warning(lost + " Spieler-Snapshot(s) konnten vor dem Beenden nicht gespeichert werden.");
        }
        return lost;
    }
}
