package de.serverstats.database;

import java.util.List;
import java.util.stream.Collectors;

/** Datenbank-Dialekte: Treiber, Migrationsordner, Upsert-Syntax. */
public enum Dialect {
    SQLITE("org.sqlite.JDBC", "sqlite"),
    MYSQL("com.mysql.cj.jdbc.Driver", "mysql"),
    MARIADB("org.mariadb.jdbc.Driver", "mysql");

    private final String driverClass;
    private final String migrationFolder;

    Dialect(String driverClass, String migrationFolder) {
        this.driverClass = driverClass;
        this.migrationFolder = migrationFolder;
    }

    public String driverClass() {
        return driverClass;
    }

    public String migrationFolder() {
        return migrationFolder;
    }

    /** Anlage der Migrationstabelle (vor allen Migrationen). */
    public String schemaHistoryDdl(String prefix) {
        if (this == SQLITE) {
            return "CREATE TABLE IF NOT EXISTS " + prefix + "schema_history "
                    + "(version INTEGER PRIMARY KEY, description TEXT NOT NULL, applied_at INTEGER NOT NULL)";
        }
        return "CREATE TABLE IF NOT EXISTS " + prefix + "schema_history "
                + "(version INT NOT NULL PRIMARY KEY, description VARCHAR(255) NOT NULL, applied_at BIGINT NOT NULL) "
                + "ENGINE=InnoDB DEFAULT CHARSET=utf8mb4";
    }

    /**
     * Baut ein Upsert. Tabellen- und Spaltennamen sind interne Konstanten, nie Benutzereingaben.
     */
    public String upsert(String table, List<String> columns, List<String> conflictColumns, List<String> updateColumns) {
        String placeholders = columns.stream().map(c -> "?").collect(Collectors.joining(", "));
        String insert = "INSERT INTO " + table + " (" + String.join(", ", columns) + ") VALUES (" + placeholders + ")";
        return switch (this) {
            case SQLITE -> insert + " ON CONFLICT (" + String.join(", ", conflictColumns) + ") DO UPDATE SET "
                    + updateColumns.stream().map(c -> c + " = excluded." + c).collect(Collectors.joining(", "));
            case MYSQL -> insert + " AS new ON DUPLICATE KEY UPDATE "
                    + updateColumns.stream().map(c -> c + " = new." + c).collect(Collectors.joining(", "));
            case MARIADB -> insert + " ON DUPLICATE KEY UPDATE "
                    + updateColumns.stream().map(c -> c + " = VALUES(" + c + ")").collect(Collectors.joining(", "));
        };
    }
}
