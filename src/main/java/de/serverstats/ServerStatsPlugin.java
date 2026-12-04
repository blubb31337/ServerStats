package de.serverstats;

import de.serverstats.command.StatsCommand;
import de.serverstats.config.Messages;
import de.serverstats.config.PluginConfig;
import de.serverstats.database.Database;
import de.serverstats.database.RankingCache;
import de.serverstats.database.StatsRepository;
import de.serverstats.database.WriteQueue;
import de.serverstats.stats.GameData;
import de.serverstats.stats.StatsAggregator;
import de.serverstats.sync.Announcer;
import de.serverstats.sync.ImportService;
import de.serverstats.sync.SyncService;
import de.serverstats.util.NameIndex;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.logging.Level;

public final class ServerStatsPlugin extends JavaPlugin {

    public static final String PERM_USE = "serverstats.use";
    public static final String PERM_TOP = "serverstats.top";
    public static final String PERM_OTHERS = "serverstats.others";
    public static final String PERM_ADMIN_IMPORT = "serverstats.admin.import";
    public static final String PERM_ADMIN_SYNC = "serverstats.admin.sync";
    public static final String PERM_ADMIN_RELOAD = "serverstats.admin.reload";
    public static final String PERM_HIDDEN = "serverstats.hidden";
    public static final String PERM_BYPASS_COOLDOWN = "serverstats.bypass.cooldown";

    private record LoadedFiles(YamlConfiguration config, YamlConfiguration messages, YamlConfiguration messageDefaults) {
    }

    private volatile PluginConfig config;
    private volatile YamlConfiguration configFile;
    private volatile Messages messages;
    private volatile StatsAggregator aggregator;
    private GameData gameData;
    private Database database;
    private StatsRepository repository;
    private WriteQueue writeQueue;
    private RankingCache rankingCache;
    private final NameIndex nameIndex = new NameIndex();
    private SyncService sync;
    private Announcer announcer;
    private ImportService importer;
    private volatile boolean databaseFailed;

    @Override
    public void onEnable() {
        LoadedFiles files;
        try {
            // Beim Start läuft der Server noch nicht; das einmalige Lesen der kleinen YAML-Dateien ist hier vertretbar.
            files = loadFiles();
        } catch (IOException | InvalidConfigurationException e) {
            getLogger().log(Level.SEVERE, "config.yml/messages.yml nicht lesbar – Plugin wird deaktiviert.", e);
            getServer().getPluginManager().disablePlugin(this);
            return;
        }
        configFile = files.config();
        config = PluginConfig.load(files.config(), getLogger()::warning);
        if (config.configVersion() < PluginConfig.CURRENT_VERSION) {
            getLogger().warning("config.yml ist veraltet (config-version " + config.configVersion()
                    + "); fehlende Werte werden aus den Standardwerten ergänzt.");
        }
        messages = Messages.load(files.messages(), files.messageDefaults());
        gameData = GameData.build();
        aggregator = gameData.aggregator(config.placedExcludeItems());

        database = Database.create(config.database(), getDataFolder().toPath(), getLogger());
        repository = new StatsRepository(database.dialect(), database.prefix());
        writeQueue = new WriteQueue(database, repository, getLogger());
        rankingCache = new RankingCache(config.rankings().cacheSeconds());
        database.start().whenComplete((ignored, error) -> {
            if (error != null) {
                runOnMain(() -> databaseFailure(error));
            } else {
                database.read(c -> repository.allNames(c)).thenAccept(nameIndex::putAll);
            }
        });

        announcer = new Announcer(this);
        sync = new SyncService(this);
        importer = new ImportService(this);
        getServer().getPluginManager().registerEvents(sync, this);
        sync.start();

        StatsCommand command = new StatsCommand(this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event ->
                event.registrar().register(command.build(), messages.raw("command.description"),
                        List.of("serverstats")));
        debug("Statistik-Abfragen pro Spieler: " + gameData.queries().size());
    }

    @Override
    public void onDisable() {
        if (importer != null) {
            importer.shutdown();
        }
        if (announcer != null) {
            announcer.stopAll();
        }
        if (sync != null) {
            sync.stop();
        }
        if (writeQueue != null && !databaseFailed) {
            writeQueue.flush(Duration.ofSeconds(config.sync().shutdownTimeoutSeconds()));
        }
        if (database != null) {
            database.shutdown(5_000);
        }
    }

    private void databaseFailure(Throwable error) {
        databaseFailed = true;
        Throwable cause = error instanceof java.util.concurrent.CompletionException && error.getCause() != null
                ? error.getCause() : error;
        getLogger().log(Level.SEVERE, "Datenbank konnte nicht initialisiert werden: " + cause.getMessage()
                + " – Plugin wird deaktiviert.", cause);
        if (isEnabled()) {
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    private LoadedFiles loadFiles() throws IOException, InvalidConfigurationException {
        File configPath = new File(getDataFolder(), "config.yml");
        File messagesPath = new File(getDataFolder(), "messages.yml");
        if (!configPath.exists()) {
            saveResource("config.yml", false);
        }
        YamlConfiguration configDefaults = loadResource("config.yml");
        YamlConfiguration messageDefaults = loadResource("messages.yml");
        if (!messagesPath.exists()) {
            saveResource("messages.yml", false);
        } else {
            upgradeMessages(messagesPath, messageDefaults.getInt("messages-version", 1));
        }
        YamlConfiguration cfg = new YamlConfiguration();
        cfg.load(configPath);
        cfg.setDefaults(configDefaults);
        YamlConfiguration msg = new YamlConfiguration();
        msg.load(messagesPath);
        return new LoadedFiles(cfg, msg, messageDefaults);
    }

    /**
     * Ersetzt eine messages.yml mit älterer {@code messages-version} (fehlend = 1) durch die aktuelle aus dem Jar.
     * Die alte Datei bleibt als {@code messages-v<alt>.yml.bak} erhalten.
     */
    private void upgradeMessages(File messagesPath, int currentVersion) throws IOException, InvalidConfigurationException {
        YamlConfiguration existing = new YamlConfiguration();
        existing.load(messagesPath);
        int version = existing.getInt("messages-version", 1);
        if (version >= currentVersion) {
            return;
        }
        File backup = new File(getDataFolder(), "messages-v" + version + ".yml.bak");
        Files.move(messagesPath.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
        saveResource("messages.yml", false);
        getLogger().info("messages.yml auf Version " + currentVersion + " aktualisiert (neues Design). "
                + "Alte Datei gesichert als " + backup.getName() + ".");
    }

    private YamlConfiguration loadResource(String name) throws IOException, InvalidConfigurationException {
        try (InputStream in = getResource(name)) {
            if (in == null) {
                throw new IOException("Ressource fehlt im Jar: " + name);
            }
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            return yaml;
        }
    }

    /** /stats admin reload: Dateien auf dem Datei-Thread lesen, im Main-Thread übernehmen. */
    public void reload(CommandSender sender) {
        importer.runFileTask(() -> {
            try {
                return loadFiles();
            } catch (IOException | InvalidConfigurationException e) {
                throw new java.util.concurrent.CompletionException(e);
            }
        }).whenComplete((files, error) -> runOnMain(() -> {
            if (error != null) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                getLogger().log(Level.WARNING, "Reload fehlgeschlagen", cause);
                messages.send(sender, "admin.reload-failed",
                        net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("error",
                                String.valueOf(cause.getMessage())));
                return;
            }
            applyReload(sender, files);
        }));
    }

    private void applyReload(CommandSender sender, LoadedFiles files) {
        boolean databaseChanged = !PluginConfig.sameDatabaseSection(configFile, files.config());
        PluginConfig loaded = PluginConfig.load(files.config(), getLogger()::warning);
        config = new PluginConfig(loaded.configVersion(), config.database(), loaded.sync(), loaded.importSettings(),
                loaded.announce(), loaded.rankings(), loaded.placedExcludeItems(), loaded.blockNames(),
                loaded.cooldownSeconds(), loaded.debug());
        configFile = files.config();
        messages = Messages.load(files.messages(), files.messageDefaults());
        aggregator = gameData.aggregator(config.placedExcludeItems());
        rankingCache.setTtl(config.rankings().cacheSeconds());
        rankingCache.clear();
        sync.schedulePeriodic();
        announcer.restartAll();
        messages.send(sender, "admin.reload-done");
        if (databaseChanged) {
            messages.send(sender, "admin.reload-database");
        }
    }

    /** Führt Code im Main-Thread aus (sofern das Plugin noch aktiv ist). */
    public void runOnMain(Runnable task) {
        if (!isEnabled()) {
            return;
        }
        try {
            Bukkit.getGlobalRegionScheduler().execute(this, task);
        } catch (RuntimeException e) {
            getLogger().log(Level.FINE, "Task nach Deaktivierung verworfen", e);
        }
    }

    public void debug(String message) {
        if (config != null && config.debug()) {
            getLogger().info("[Debug] " + message);
        }
    }

    public PluginConfig config() {
        return config;
    }

    public Messages messages() {
        return messages;
    }

    public GameData gameData() {
        return gameData;
    }

    public StatsAggregator aggregator() {
        return aggregator;
    }

    public Database database() {
        return database;
    }

    public StatsRepository repository() {
        return repository;
    }

    public WriteQueue writeQueue() {
        return writeQueue;
    }

    public RankingCache rankingCache() {
        return rankingCache;
    }

    public NameIndex nameIndex() {
        return nameIndex;
    }

    public SyncService sync() {
        return sync;
    }

    public Announcer announcer() {
        return announcer;
    }

    public ImportService importer() {
        return importer;
    }
}
