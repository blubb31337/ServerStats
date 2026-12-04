package de.serverstats.database;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import de.serverstats.config.PluginConfig;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Verbindungspool und Datenbank-Threads. Schreibzugriffe und Migrationen laufen ausschließlich auf
 * {@code ServerStats-DB-Write}, Lesezugriffe auf {@code ServerStats-DB-Read}.
 */
public final class Database {

    @FunctionalInterface
    public interface SqlFunction<T> {
        T apply(Connection connection) throws SQLException;
    }

    /** Datenbank (noch) nicht bereit oder nicht erreichbar. */
    public static final class UnavailableException extends RuntimeException {
        public UnavailableException(String message) {
            super(message, null, false, false);
        }
    }

    private static final long MIGRATION_RETRY_MAX_MS = 60_000;

    private final HikariDataSource dataSource;
    private final Dialect dialect;
    private final String prefix;
    private final Logger logger;
    private final ScheduledExecutorService writeExecutor;
    private final ExecutorService readExecutor;
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private final AtomicBoolean down = new AtomicBoolean();
    private long migrationBackoffMs = 5_000;

    private Database(HikariDataSource dataSource, Dialect dialect, String prefix, Logger logger) {
        this.dataSource = dataSource;
        this.dialect = dialect;
        this.prefix = prefix;
        this.logger = logger;
        this.writeExecutor = Executors.newSingleThreadScheduledExecutor(threads("ServerStats-DB-Write"));
        this.readExecutor = Executors.newFixedThreadPool(2, threads("ServerStats-DB-Read"));
    }

    /** Baut den Pool, ohne bereits eine Verbindung aufzubauen. */
    public static Database create(PluginConfig.DatabaseSettings s, Path dataFolder, Logger logger) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("ServerStats");
        config.setDriverClassName(s.type().driverClass());
        config.setMaximumPoolSize(s.poolSize());
        config.setConnectionTimeout(5_000);
        config.setInitializationFailTimeout(-1);
        switch (s.type()) {
            case SQLITE -> {
                Path file = dataFolder.resolve(s.sqliteFile()).toAbsolutePath().normalize();
                config.setJdbcUrl("jdbc:sqlite:" + file);
                config.addDataSourceProperty("journal_mode", "WAL");
                config.addDataSourceProperty("synchronous", "NORMAL");
                config.addDataSourceProperty("foreign_keys", "true");
                config.addDataSourceProperty("busy_timeout", "10000");
            }
            case MYSQL, MARIADB -> {
                String scheme = s.type() == Dialect.MYSQL ? "mysql" : "mariadb";
                String url = "jdbc:" + scheme + "://" + s.host() + ":" + s.port() + "/" + s.database();
                if (!s.properties().isBlank()) {
                    url += (s.properties().startsWith("?") ? "" : "?") + s.properties();
                }
                config.setJdbcUrl(url);
                config.setUsername(s.user());
                config.setPassword(s.password());
            }
        }
        return new Database(new HikariDataSource(config), s.type(), s.tablePrefix(), logger);
    }

    /** Startet die Migrationen auf dem Write-Thread. MySQL/MariaDB: bei Verbindungsfehlern erneuter Versuch. */
    public CompletableFuture<Void> start() {
        submitWrite(this::attemptMigration, 0);
        return ready;
    }

    private void attemptMigration() {
        try (Connection connection = connection()) {
            Migrator.migrate(connection, dialect, prefix, logger);
            markAvailable();
            ready.complete(null);
        } catch (Migrator.MigrationException e) {
            ready.completeExceptionally(e);
        } catch (SQLException e) {
            if (dialect == Dialect.SQLITE || !isConnectionProblem(e)) {
                ready.completeExceptionally(e);
                return;
            }
            markUnavailable(e);
            submitWrite(this::attemptMigration, migrationBackoffMs);
            migrationBackoffMs = Math.min(migrationBackoffMs * 2, MIGRATION_RETRY_MAX_MS);
        }
    }

    private static boolean isConnectionProblem(SQLException e) {
        String state = e.getSQLState();
        return e instanceof SQLTransientConnectionException || (state != null && state.startsWith("08"));
    }

    private void submitWrite(Runnable task, long delayMs) {
        try {
            writeExecutor.schedule(task, delayMs, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException ignored) {
            // Shutdown läuft.
        }
    }

    public boolean isReady() {
        return ready.isDone() && !ready.isCompletedExceptionally();
    }

    public Connection connection() throws SQLException {
        return dataSource.getConnection();
    }

    /** Führt eine Leseoperation auf dem Read-Pool aus. Schlägt sofort fehl, wenn die DB nicht bereit ist. */
    public <T> CompletableFuture<T> read(SqlFunction<T> function) {
        if (!isReady()) {
            return CompletableFuture.failedFuture(new UnavailableException("Datenbank nicht bereit"));
        }
        try {
            return CompletableFuture.supplyAsync(() -> {
                try (Connection connection = connection()) {
                    T result = function.apply(connection);
                    markAvailable();
                    return result;
                } catch (SQLException e) {
                    markUnavailable(e);
                    throw new CompletionException(e);
                }
            }, readExecutor);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(new UnavailableException("Plugin wird beendet"));
        }
    }

    /** Eine Log-Meldung pro Ausfall. */
    public void markUnavailable(SQLException e) {
        if (down.compareAndSet(false, true)) {
            logger.log(Level.WARNING, "Datenbankfehler (" + dialect + "): " + e.getMessage()
                    + " – Daten bleiben im Speicher, neuer Versuch folgt.");
        }
    }

    public void markAvailable() {
        if (down.compareAndSet(true, false)) {
            logger.info("Datenbank wieder erreichbar.");
        }
    }

    public ScheduledExecutorService writeExecutor() {
        return writeExecutor;
    }

    public Dialect dialect() {
        return dialect;
    }

    public String prefix() {
        return prefix;
    }

    /** Beendet Lese-Threads sofort und wartet begrenzt auf den Write-Thread. Danach Pool schließen. */
    public void shutdown(long writeTimeoutMs) {
        readExecutor.shutdownNow();
        writeExecutor.shutdownNow();
        try {
            if (!writeExecutor.awaitTermination(Math.max(1, writeTimeoutMs), TimeUnit.MILLISECONDS)) {
                logger.warning("Write-Thread hat sich nicht rechtzeitig beendet.");
            }
            readExecutor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        dataSource.close();
    }

    static ThreadFactory threads(String name) {
        AtomicInteger counter = new AtomicInteger();
        return runnable -> {
            Thread thread = new Thread(runnable, name.endsWith("Read") ? name + "-" + counter.incrementAndGet() : name);
            thread.setDaemon(true);
            return thread;
        };
    }
}
