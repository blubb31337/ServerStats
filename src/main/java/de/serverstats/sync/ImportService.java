package de.serverstats.sync;

import de.serverstats.ServerStatsPlugin;
import de.serverstats.config.PluginConfig;
import de.serverstats.stats.PlayerSnapshot;
import de.serverstats.stats.StatsAggregator;
import de.serverstats.stats.StatsJsonParser;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Einmaliger Import aller Stats-Dateien.
 * A (Import-Thread): Ordner finden, Dateien filtern · B (Main, Budget): Namen · C (Import-Thread): parsen,
 * aggregieren, je Batch eine Transaktion · D: Zusammenfassung.
 */
public final class ImportService {

    private static final int MAX_DETAILED_ERRORS = 10;

    private static final class Candidate {
        final UUID uuid;
        final Path file;
        final long modified;
        String name;

        Candidate(UUID uuid, Path file, long modified) {
            this.uuid = uuid;
            this.file = file;
            this.modified = modified;
        }
    }

    private static final class Run {
        final CommandSender sender;
        final PluginConfig config;
        final StatsAggregator aggregator;
        final long startedNanos = System.nanoTime();
        final List<Candidate> candidates = new ArrayList<>();
        int skipped;
        int legacy;
        int errors;
        int imported;

        Run(CommandSender sender, PluginConfig config, StatsAggregator aggregator) {
            this.sender = sender;
            this.config = config;
            this.aggregator = aggregator;
        }
    }

    private final ServerStatsPlugin plugin;
    private final ExecutorService executor;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile boolean cancelled;

    public ImportService(ServerStatsPlugin plugin) {
        this.plugin = plugin;
        this.executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "ServerStats-Import");
            thread.setDaemon(true);
            return thread;
        });
    }

    public boolean isRunning() {
        return running.get();
    }

    /** Datei-Aufgaben außerhalb des Imports (z. B. Reload) auf demselben Datei-Thread. */
    public <T> CompletableFuture<T> runFileTask(Supplier<T> task) {
        return CompletableFuture.supplyAsync(task, executor);
    }

    /** Main-Thread. {@code false}, wenn bereits ein Import läuft. */
    public boolean start(CommandSender sender) {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        Run run = new Run(sender, plugin.config(), plugin.aggregator());
        String override = run.config.importSettings().statsFolder();
        Path overridePath = override.isBlank() ? null : Path.of(override);
        List<Path> starts = new ArrayList<>();
        starts.add(Bukkit.getServer().getLevelDirectory());
        for (World world : Bukkit.getWorlds()) {
            starts.add(world.getWorldPath());
        }
        Set<UUID> online = new HashSet<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            online.add(player.getUniqueId());
        }
        try {
            executor.execute(() -> guarded(run, () -> scan(run, overridePath, starts, online)));
        } catch (RuntimeException e) {
            running.set(false);
            throw e;
        }
        return true;
    }

    // ---------- A: Dateien finden (Import-Thread) ----------

    private void scan(Run run, Path override, List<Path> starts, Set<UUID> online) throws Exception {
        Path folder;
        if (override != null) {
            if (!Files.isDirectory(override)) {
                message(run.sender, "import.folder-missing", Placeholder.unparsed("folder", override.toString()));
                finish();
                return;
            }
            folder = override;
        } else {
            folder = findStatsFolder(starts);
            if (folder == null) {
                message(run.sender, "import.no-folder");
                finish();
                return;
            }
        }

        Map<UUID, Long> lastSync = plugin.database().read(c -> plugin.repository().lastSyncTimes(c)).join();
        try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, "*.json")) {
            for (Path file : files) {
                String fileName = file.getFileName().toString();
                UUID uuid;
                try {
                    uuid = UUID.fromString(fileName.substring(0, fileName.length() - ".json".length()));
                } catch (IllegalArgumentException e) {
                    run.skipped++;
                    continue;
                }
                long modified = Files.getLastModifiedTime(file).toMillis();
                Long synced = lastSync.get(uuid);
                if (online.contains(uuid) || (synced != null && modified <= synced)) {
                    run.skipped++;
                    continue;
                }
                run.candidates.add(new Candidate(uuid, file, modified));
            }
        }
        message(run.sender, "import.started",
                Placeholder.unparsed("folder", folder.toString()),
                Placeholder.unparsed("total", Integer.toString(run.candidates.size())),
                Placeholder.unparsed("skipped", Integer.toString(run.skipped)));
        if (run.candidates.isEmpty()) {
            summary(run);
            return;
        }
        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> resolveNames(run));
    }

    /** Weltordner aufwärts bis level.dat → players/stats, sonst Legacy-Ordner stats/. */
    static Path findStatsFolder(List<Path> starts) {
        for (Path start : starts) {
            Path dir = start.toAbsolutePath().normalize();
            while (dir != null) {
                if (Files.isRegularFile(dir.resolve("level.dat"))) {
                    Path modern = dir.resolve("players").resolve("stats");
                    if (Files.isDirectory(modern)) {
                        return modern;
                    }
                    Path legacy = dir.resolve("stats");
                    if (Files.isDirectory(legacy)) {
                        return legacy;
                    }
                    break;
                }
                dir = dir.getParent();
            }
        }
        return null;
    }

    // ---------- B: Namen (Main-Thread, Budget) ----------

    private void resolveNames(Run run) {
        long budgetNanos = (long) (run.config.importSettings().nameBudgetMs() * 1_000_000L);
        int[] index = {0};
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(plugin, task -> {
            if (cancelled) {
                task.cancel();
                return;
            }
            long deadline = System.nanoTime() + budgetNanos;
            List<Candidate> candidates = run.candidates;
            while (index[0] < candidates.size() && System.nanoTime() < deadline) {
                Candidate candidate = candidates.get(index[0]++);
                candidate.name = Bukkit.getOfflinePlayer(candidate.uuid).getName();
            }
            if (index[0] >= candidates.size()) {
                task.cancel();
                executor.execute(() -> guarded(run, () -> importAll(run)));
            }
        }, 1, 1);
    }

    // ---------- C: Parsen, Aggregieren, Schreiben (Import-Thread) ----------

    private void importAll(Run run) {
        int total = run.candidates.size();
        int batchSize = run.config.importSettings().batchSize();
        int done = 0;
        int lastDecile = 0;
        List<String> names = new ArrayList<>();
        for (int from = 0; from < total && !cancelled; from += batchSize) {
            List<Candidate> slice = run.candidates.subList(from, Math.min(total, from + batchSize));
            List<PlayerSnapshot> batch = new ArrayList<>(slice.size());
            for (Candidate candidate : slice) {
                PlayerSnapshot snapshot = parse(run, candidate);
                if (snapshot != null) {
                    batch.add(snapshot);
                    if (candidate.name != null) {
                        names.add(candidate.name);
                    }
                }
            }
            if (!batch.isEmpty()) {
                try {
                    int written = plugin.writeQueue().writeImportBatch(batch).join();
                    run.imported += written;
                    run.skipped += batch.size() - written;
                } catch (RuntimeException e) {
                    run.errors += batch.size();
                    plugin.getLogger().log(Level.WARNING, "Import-Batch konnte nicht geschrieben werden", e);
                }
            }
            done += slice.size();
            int decile = done * 10 / total;
            if (decile > lastDecile && done < total) {
                lastDecile = decile;
                message(run.sender, "import.progress",
                        Placeholder.unparsed("percent", Integer.toString(decile * 10)),
                        Placeholder.unparsed("done", Integer.toString(done)),
                        Placeholder.unparsed("total", Integer.toString(total)));
            }
        }
        plugin.nameIndex().putAll(names);
        plugin.rankingCache().clear();
        if (run.errors > MAX_DETAILED_ERRORS) {
            plugin.getLogger().warning("Import: insgesamt " + run.errors + " fehlerhafte Datei(en).");
        }
        summary(run);
    }

    private PlayerSnapshot parse(Run run, Candidate candidate) {
        StatsJsonParser.Result result;
        try (Reader reader = Files.newBufferedReader(candidate.file, StandardCharsets.UTF_8)) {
            result = StatsJsonParser.parse(reader);
        } catch (IOException e) {
            result = new StatsJsonParser.Broken(e.getMessage());
        }
        return switch (result) {
            case StatsJsonParser.Ok ok -> {
                String name = candidate.name != null ? candidate.name : candidate.uuid.toString();
                boolean hidden = run.config.rankings().isExcluded(candidate.uuid, candidate.name);
                yield new PlayerSnapshot(candidate.uuid, name, candidate.modified, PlayerSnapshot.Source.IMPORT,
                        ok.stats().dataVersion(), hidden, run.aggregator.aggregate(ok.stats()));
            }
            case StatsJsonParser.Legacy legacy -> {
                run.legacy++;
                yield null;
            }
            case StatsJsonParser.Broken broken -> {
                run.errors++;
                if (run.errors <= MAX_DETAILED_ERRORS) {
                    plugin.getLogger().warning("Import: " + candidate.file.getFileName() + " übersprungen ("
                            + broken.reason() + ")");
                }
                yield null;
            }
        };
    }

    // ---------- D: Zusammenfassung ----------

    private void summary(Run run) {
        long seconds = TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - run.startedNanos);
        message(run.sender, "import.summary",
                Placeholder.unparsed("imported", Integer.toString(run.imported)),
                Placeholder.unparsed("skipped", Integer.toString(run.skipped)),
                Placeholder.unparsed("legacy", Integer.toString(run.legacy)),
                Placeholder.unparsed("errors", Integer.toString(run.errors)),
                Placeholder.unparsed("duration", Long.toString(seconds)));
        if (run.legacy > 0) {
            plugin.getLogger().info("Import: " + run.legacy + " Datei(en) im Format vor 1.13 übersprungen.");
        }
        finish();
    }

    private void finish() {
        running.set(false);
    }

    @FunctionalInterface
    private interface Step {
        void run() throws Exception;
    }

    private void guarded(Run run, Step step) {
        try {
            step.run();
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "Import abgebrochen", e);
            message(run.sender, "import.failed", Placeholder.unparsed("error", String.valueOf(e.getMessage())));
            finish();
        }
    }

    private void message(CommandSender sender, String key, TagResolver... resolvers) {
        if (!plugin.isEnabled()) {
            return;
        }
        try {
            Bukkit.getGlobalRegionScheduler().execute(plugin, () -> plugin.messages().send(sender, key, resolvers));
        } catch (RuntimeException ignored) {
            // Plugin wird gerade beendet.
        }
    }

    public void shutdown() {
        cancelled = true;
        executor.shutdownNow();
        try {
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
