package de.serverstats.database;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

/** Versionierte Migrationen aus {@code db/migration/<dialekt>/V<n>__<name>.sql}. Kein Downgrade. */
public final class Migrator {

    record Migration(int version, String description) {
        String resource(Dialect dialect) {
            return "db/migration/" + dialect.migrationFolder() + "/V" + version + "__" + description + ".sql";
        }
    }

    /** Nicht behebbarer Migrationsfehler; das Plugin deaktiviert sich. */
    public static final class MigrationException extends Exception {
        MigrationException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    static final List<Migration> MIGRATIONS = List.of(new Migration(1, "initial"));
    public static final int LATEST = MIGRATIONS.getLast().version();

    private Migrator() {
    }

    public static void migrate(Connection connection, Dialect dialect, String prefix, Logger logger)
            throws SQLException, MigrationException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(dialect.schemaHistoryDdl(prefix));
        }
        int current = currentVersion(connection, prefix);
        if (current > LATEST) {
            throw new MigrationException("Datenbank-Schema V" + current + " ist neuer als dieses Plugin (V" + LATEST
                    + "). Bitte die passende Plugin-Version verwenden.", null);
        }
        for (Migration migration : MIGRATIONS) {
            if (migration.version() <= current) {
                continue;
            }
            apply(connection, dialect, prefix, migration);
            logger.info("Datenbank-Migration V" + migration.version() + " (" + migration.description() + ") angewendet.");
        }
    }

    static int currentVersion(Connection connection, String prefix) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT MAX(version) FROM " + prefix + "schema_history")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static void apply(Connection connection, Dialect dialect, String prefix, Migration migration)
            throws MigrationException {
        List<String> statements = loadStatements(migration.resource(dialect), prefix);
        boolean autoCommit = true;
        try {
            autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                for (String sql : statements) {
                    statement.execute(sql);
                }
            }
            try (PreparedStatement ps = connection.prepareStatement("INSERT INTO " + prefix
                    + "schema_history (version, description, applied_at) VALUES (?, ?, ?)")) {
                ps.setInt(1, migration.version());
                ps.setString(2, migration.description());
                ps.setLong(3, System.currentTimeMillis());
                ps.executeUpdate();
            }
            connection.commit();
        } catch (SQLException e) {
            try {
                connection.rollback();
            } catch (SQLException ignored) {
                // Ursprungsfehler ist relevanter.
            }
            throw new MigrationException("Migration V" + migration.version() + " fehlgeschlagen: " + e.getMessage(), e);
        } finally {
            try {
                connection.setAutoCommit(autoCommit);
            } catch (SQLException ignored) {
                // Verbindung wird ohnehin zurückgegeben.
            }
        }
    }

    static List<String> loadStatements(String resource, String prefix) throws MigrationException {
        String script;
        try (InputStream in = Migrator.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                throw new MigrationException("Migrationsdatei fehlt: " + resource, null);
            }
            script = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new MigrationException("Migrationsdatei nicht lesbar: " + resource, e);
        }
        StringBuilder cleaned = new StringBuilder();
        for (String line : script.split("\\R")) {
            if (!line.trim().startsWith("--")) {
                cleaned.append(line).append('\n');
            }
        }
        List<String> statements = new ArrayList<>();
        for (String part : cleaned.toString().replace("${p}", prefix).split(";")) {
            if (!part.isBlank()) {
                statements.add(part.trim());
            }
        }
        return statements;
    }
}
