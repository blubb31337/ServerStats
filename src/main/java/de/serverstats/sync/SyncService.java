package de.serverstats.sync;

import de.serverstats.ServerStatsPlugin;
import de.serverstats.stats.GameData;
import de.serverstats.stats.PlayerSnapshot;
import de.serverstats.stats.PlayerStats;
import de.serverstats.stats.RawStats;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Liest Vanilla-Statistiken von Online-Spielern im Main-Thread, verteilt über Ticks (Tick-Budget),
 * und übergibt die Snapshots an die Write-Queue. Gesamter Zustand nur im Main-Thread.
 */
public final class SyncService implements Listener {

    private static final class Job {
        final UUID uuid;
        final long[] values;
        boolean full;
        int index;

        Job(UUID uuid, int size, boolean full) {
            this.uuid = uuid;
            this.values = new long[size];
            this.full = full;
        }
    }

    private static final int TIME_CHECK_INTERVAL = 32;

    private final ServerStatsPlugin plugin;
    private final List<GameData.StatQuery> queries;
    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    private final Map<UUID, Job> jobs = new HashMap<>();
    private final Map<UUID, PlayerStats> latest = new HashMap<>();
    private final BitSet unsupported = new BitSet();
    private ScheduledTask tickTask;
    private ScheduledTask periodicTask;
    private boolean stopped;

    public SyncService(ServerStatsPlugin plugin) {
        this.plugin = plugin;
        this.queries = plugin.gameData().queries();
    }

    public void start() {
        tickTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, task -> tick(), 1, 1);
        schedulePeriodic();
        for (Player player : Bukkit.getOnlinePlayers()) {
            onlineStart(player);
        }
    }

    /** (Neu) planen des periodischen Abgleichs, z. B. nach Reload. */
    public void schedulePeriodic() {
        if (periodicTask != null) {
            periodicTask.cancel();
        }
        long period = plugin.config().sync().intervalMinutes() * 60L * 20L;
        periodicTask = Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, task -> requestAll(false), period, period);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        onlineStart(event.getPlayer());
    }

    private void onlineStart(Player player) {
        plugin.nameIndex().put(player.getName());
        player.getScheduler().runDelayed(plugin, task -> request(player, true), null,
                plugin.config().sync().joinDelayTicks());
        plugin.announcer().start(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        if (stopped) {
            return;
        }
        Player player = event.getPlayer();
        plugin.announcer().stop(player.getUniqueId());
        snapshotNow(player, true);
    }

    /** Alle Online-Spieler zum Abgleich einreihen. */
    public int requestAll(boolean full) {
        int count = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            request(player, full);
            count++;
        }
        return count;
    }

    public void request(Player player, boolean full) {
        if (stopped || !player.isOnline()) {
            return;
        }
        Job existing = jobs.get(player.getUniqueId());
        if (existing != null) {
            existing.full |= full;
            return;
        }
        Job job = new Job(player.getUniqueId(), queries.size(), full);
        jobs.put(job.uuid, job);
        queue.addLast(job);
    }

    private void tick() {
        if (queue.isEmpty()) {
            return;
        }
        long deadline = System.nanoTime() + (long) (plugin.config().sync().tickBudgetMs() * 1_000_000L);
        while (!queue.isEmpty() && System.nanoTime() < deadline) {
            Job job = queue.peekFirst();
            Player player = Bukkit.getPlayer(job.uuid);
            if (player == null) {
                queue.pollFirst();
                jobs.remove(job.uuid);
                continue;
            }
            if (step(job, player, deadline)) {
                queue.pollFirst();
                jobs.remove(job.uuid);
                complete(player, job.values, job.full, false);
            }
        }
    }

    private boolean step(Job job, Player player, long deadline) {
        while (job.index < queries.size()) {
            job.values[job.index] = read(player, job.index);
            job.index++;
            if (job.index % TIME_CHECK_INTERVAL == 0 && System.nanoTime() >= deadline) {
                break;
            }
        }
        return job.index >= queries.size();
    }

    private long read(Player player, int index) {
        if (unsupported.get(index)) {
            return 0;
        }
        GameData.StatQuery query = queries.get(index);
        try {
            if (query.material() != null) {
                return player.getStatistic(query.statistic(), query.material());
            }
            if (query.entity() != null) {
                return player.getStatistic(query.statistic(), query.entity());
            }
            return player.getStatistic(query.statistic());
        } catch (IllegalArgumentException e) {
            unsupported.set(index);
            plugin.debug("Statistik nicht abfragbar, wird übersprungen: " + query.statistic() + " " + query.key());
            return 0;
        }
    }

    /**
     * Sofortiger, vollständiger Snapshot (Quit, Shutdown). Läuft synchron im Main-Thread.
     */
    public void snapshotNow(Player player, boolean forget) {
        Job pendingJob = jobs.remove(player.getUniqueId());
        if (pendingJob != null) {
            queue.remove(pendingJob);
        }
        long[] values = new long[queries.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = read(player, i);
        }
        complete(player, values, false, forget);
    }

    private void complete(Player player, long[] values, boolean full, boolean forget) {
        Map<String, Long> mined = new HashMap<>();
        Map<String, Long> used = new HashMap<>();
        Map<String, Long> killed = new HashMap<>();
        Map<String, Long> custom = new HashMap<>();
        for (int i = 0; i < values.length; i++) {
            if (values[i] == 0) {
                continue;
            }
            GameData.StatQuery query = queries.get(i);
            Map<String, Long> target = switch (query.bucket()) {
                case MINED -> mined;
                case USED -> used;
                case KILLED -> killed;
                case CUSTOM -> custom;
            };
            target.merge(query.key(), values[i], Long::sum);
        }
        PlayerStats stats = plugin.aggregator().aggregate(new RawStats(mined, used, killed, custom, null));
        UUID uuid = player.getUniqueId();
        String name = player.getName();
        boolean hidden = player.hasPermission(ServerStatsPlugin.PERM_HIDDEN)
                || plugin.config().rankings().isExcluded(uuid, name);
        PlayerSnapshot snapshot = new PlayerSnapshot(uuid, name, System.currentTimeMillis(),
                PlayerSnapshot.Source.ONLINE, null, hidden, stats);
        plugin.writeQueue().submit(snapshot, full, forget);
        plugin.nameIndex().put(name);
        if (forget) {
            latest.remove(uuid);
        } else {
            latest.put(uuid, stats);
        }
    }

    /** Letzter Online-Snapshot (für die Chat-Ansage) oder {@code null}. */
    public PlayerStats latest(UUID uuid) {
        return latest.get(uuid);
    }

    /** Shutdown: Tasks stoppen, Snapshots aller Online-Spieler in die Write-Queue. */
    public void stop() {
        if (stopped) {
            return;
        }
        if (tickTask != null) {
            tickTask.cancel();
        }
        if (periodicTask != null) {
            periodicTask.cancel();
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            snapshotNow(player, true);
        }
        stopped = true;
        queue.clear();
        jobs.clear();
    }
}
