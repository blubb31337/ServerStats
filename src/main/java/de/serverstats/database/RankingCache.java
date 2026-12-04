package de.serverstats.database;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** Kurzlebiger Cache für Ranglisten-Abfragen. Laufende Abfragen werden geteilt, Fehler nicht gecacht. */
public final class RankingCache {

    private record Entry(long expiresAt, CompletableFuture<?> value) {
    }

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();
    private volatile long ttlMillis;

    public RankingCache(int ttlSeconds) {
        setTtl(ttlSeconds);
    }

    public void setTtl(int ttlSeconds) {
        this.ttlMillis = ttlSeconds * 1000L;
    }

    @SuppressWarnings("unchecked")
    public <T> CompletableFuture<T> get(String key, Supplier<CompletableFuture<T>> loader) {
        long now = System.currentTimeMillis();
        Entry entry = entries.compute(key, (k, old) ->
                old != null && old.expiresAt() > now ? old : new Entry(now + ttlMillis, loader.get()));
        entry.value().whenComplete((value, error) -> {
            if (error != null) {
                entries.remove(key, entry);
            }
        });
        return (CompletableFuture<T>) entry.value();
    }

    /** Bereits geladener, gültiger Wert ohne neue Abfrage (für Tab-Completion). */
    @SuppressWarnings("unchecked")
    public <T> Optional<T> peek(String key) {
        Entry entry = entries.get(key);
        if (entry == null || entry.expiresAt() <= System.currentTimeMillis() || !entry.value().isDone()
                || entry.value().isCompletedExceptionally()) {
            return Optional.empty();
        }
        return Optional.ofNullable((T) entry.value().getNow(null));
    }

    public void clear() {
        entries.clear();
    }
}
