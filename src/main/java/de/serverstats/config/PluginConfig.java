package de.serverstats.config;

import de.serverstats.database.Dialect;
import de.serverstats.stats.StatsAggregator;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** Typisierte, validierte config.yml. Unveränderlich; bei Reload wird eine neue Instanz erzeugt. */
public record PluginConfig(
        int configVersion,
        DatabaseSettings database,
        Sync sync,
        Import importSettings,
        Announce announce,
        Rankings rankings,
        Set<String> placedExcludeItems,
        BlockNames blockNames,
        int cooldownSeconds,
        boolean debug) {

    public static final int CURRENT_VERSION = 1;
    private static final Pattern PREFIX = Pattern.compile("[A-Za-z0-9_]{0,32}");

    public enum BlockNames { TRANSLATED, KEY }

    public record DatabaseSettings(Dialect type, String sqliteFile, String host, int port, String database,
                                   String user, String password, String properties, int poolSize,
                                   String tablePrefix) {
    }

    public record Sync(int intervalMinutes, int joinDelayTicks, double tickBudgetMs, int shutdownTimeoutSeconds) {
    }

    public record Import(String statsFolder, int batchSize, double nameBudgetMs) {
    }

    public record Announce(boolean enabled, int joinDelaySeconds, int intervalMinutes) {
    }

    /** @param excludedPlayers kleingeschriebene Namen und UUID-Strings */
    public record Rankings(int cacheSeconds, Set<String> excludedPlayers) {
        public boolean isExcluded(UUID uuid, String name) {
            return excludedPlayers.contains(uuid.toString())
                    || (name != null && excludedPlayers.contains(name.toLowerCase(Locale.ROOT)));
        }
    }

    /** Liest die Konfiguration; ungültige Werte werden über {@code warn} gemeldet und durch Standardwerte ersetzt. */
    public static PluginConfig load(FileConfiguration c, Consumer<String> warn) {
        String typeName = c.getString("database.type", "SQLITE").trim().toUpperCase(Locale.ROOT);
        Dialect type;
        try {
            type = Dialect.valueOf(typeName);
        } catch (IllegalArgumentException e) {
            warn.accept("database.type '" + typeName + "' unbekannt, verwende SQLITE.");
            type = Dialect.SQLITE;
        }
        String prefix = c.getString("database.table-prefix", "ss_");
        if (!PREFIX.matcher(prefix).matches()) {
            warn.accept("database.table-prefix '" + prefix + "' ungültig (nur A-Z, 0-9, _), verwende 'ss_'.");
            prefix = "ss_";
        }
        DatabaseSettings db = new DatabaseSettings(
                type,
                c.getString("database.sqlite.file", "stats.db"),
                c.getString("database.host", "localhost"),
                range(c.getInt("database.port", 3306), 1, 65535, 3306, "database.port", warn),
                c.getString("database.database", "serverstats"),
                c.getString("database.user", "serverstats"),
                c.getString("database.password", ""),
                c.getString("database.properties", ""),
                range(c.getInt("database.pool-size", 4), 3, 32, 4, "database.pool-size", warn),
                prefix);

        Sync sync = new Sync(
                range(c.getInt("sync.interval-minutes", 5), 1, 1440, 5, "sync.interval-minutes", warn),
                range(c.getInt("sync.join-delay-ticks", 20), 1, 1200, 20, "sync.join-delay-ticks", warn),
                range(c.getDouble("sync.tick-budget-ms", 2.0), 0.1, 20.0, 2.0, "sync.tick-budget-ms", warn),
                range(c.getInt("sync.shutdown-timeout-seconds", 15), 1, 120, 15, "sync.shutdown-timeout-seconds", warn));

        Import imp = new Import(
                c.getString("import.stats-folder", ""),
                range(c.getInt("import.batch-size", 100), 1, 5000, 100, "import.batch-size", warn),
                range(c.getDouble("import.name-budget-ms", 3.0), 0.1, 20.0, 3.0, "import.name-budget-ms", warn));

        Announce announce = new Announce(
                c.getBoolean("announce.enabled", true),
                range(c.getInt("announce.join-delay-seconds", 10), 0, 3600, 10, "announce.join-delay-seconds", warn),
                range(c.getInt("announce.interval-minutes", 30), 1, 1440, 30, "announce.interval-minutes", warn));

        Set<String> excludedPlayers = new HashSet<>();
        for (String entry : c.getStringList("rankings.excluded-players")) {
            String trimmed = entry.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) {
                excludedPlayers.add(trimmed);
            }
        }
        Rankings rankings = new Rankings(
                range(c.getInt("rankings.cache-seconds", 60), 0, 3600, 60, "rankings.cache-seconds", warn),
                Set.copyOf(excludedPlayers));

        Set<String> excludeItems = new HashSet<>();
        for (String item : c.getStringList("placed.exclude-items")) {
            if (!item.isBlank()) {
                excludeItems.add(StatsAggregator.normalizeKey(item));
            }
        }

        String namesValue = c.getString("display.block-names", "TRANSLATED").trim().toUpperCase(Locale.ROOT);
        BlockNames blockNames;
        try {
            blockNames = BlockNames.valueOf(namesValue);
        } catch (IllegalArgumentException e) {
            warn.accept("display.block-names '" + namesValue + "' unbekannt, verwende TRANSLATED.");
            blockNames = BlockNames.TRANSLATED;
        }

        return new PluginConfig(
                c.getInt("config-version", CURRENT_VERSION),
                db, sync, imp, announce, rankings,
                Set.copyOf(excludeItems),
                blockNames,
                range(c.getInt("display.cooldown-seconds", 3), 0, 3600, 3, "display.cooldown-seconds", warn),
                c.getBoolean("debug", false));
    }

    /** Für Hinweise beim Reload: wurde der database-Abschnitt geändert? */
    public static boolean sameDatabaseSection(FileConfiguration a, FileConfiguration b) {
        ConfigurationSection sa = a.getConfigurationSection("database");
        ConfigurationSection sb = b.getConfigurationSection("database");
        if (sa == null || sb == null) {
            return sa == sb;
        }
        return leaves(sa).equals(leaves(sb));
    }

    private static java.util.Map<String, Object> leaves(ConfigurationSection section) {
        java.util.Map<String, Object> result = new java.util.HashMap<>();
        section.getValues(true).forEach((k, v) -> {
            if (!(v instanceof ConfigurationSection)) {
                result.put(k, v);
            }
        });
        return result;
    }

    private static int range(int value, int min, int max, int fallback, String path, Consumer<String> warn) {
        if (value < min || value > max) {
            warn.accept(path + " = " + value + " außerhalb von " + min + ".." + max + ", verwende " + fallback + ".");
            return fallback;
        }
        return value;
    }

    private static double range(double value, double min, double max, double fallback, String path,
                                Consumer<String> warn) {
        if (value < min || value > max || Double.isNaN(value)) {
            warn.accept(path + " = " + value + " außerhalb von " + min + ".." + max + ", verwende " + fallback + ".");
            return fallback;
        }
        return value;
    }
}
