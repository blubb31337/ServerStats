package de.serverstats.database;

import de.serverstats.config.PluginConfig;
import de.serverstats.stats.Category;
import de.serverstats.stats.PlayerSnapshot;
import de.serverstats.stats.PlayerStats;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Migration, Upsert, Diff-Writes und Ranglisten gegen echtes SQLite. */
class SqliteRepositoryTest {

    @TempDir
    Path dir;

    private Database database;
    private StatsRepository repository;
    private WriteQueue queue;

    @BeforeEach
    void setUp() {
        PluginConfig.DatabaseSettings settings = new PluginConfig.DatabaseSettings(Dialect.SQLITE, "stats.db",
                "", 0, "", "", "", "", 3, "ss_");
        Logger logger = Logger.getLogger("test");
        database = Database.create(settings, dir, logger);
        database.start().join();
        repository = new StatsRepository(Dialect.SQLITE, "ss_");
        queue = new WriteQueue(database, repository, logger);
    }

    @AfterEach
    void tearDown() {
        database.shutdown(2_000);
    }

    private static PlayerSnapshot snapshot(UUID uuid, String name, long mined, Map<String, PlayerStats.BlockCount> blocks,
                                           boolean hidden) {
        PlayerStats.Totals totals = new PlayerStats.Totals(mined, 0, null, 0, null, 0,
                0, 0, 0, 0, 0, mined * 10, 0, 0, 0, 0, 0, 0);
        return new PlayerSnapshot(uuid, name, 1L, PlayerSnapshot.Source.ONLINE, null, hidden,
                new PlayerStats(totals, blocks));
    }

    @Test
    void pragmasAndSchema() throws Exception {
        try (Connection c = database.connection(); Statement s = c.createStatement()) {
            try (ResultSet rs = s.executeQuery("PRAGMA journal_mode")) {
                rs.next();
                assertEquals("wal", rs.getString(1).toLowerCase());
            }
            try (ResultSet rs = s.executeQuery("PRAGMA foreign_keys")) {
                rs.next();
                assertEquals(1, rs.getInt(1));
            }
            assertEquals(Migrator.LATEST, Migrator.currentVersion(c, "ss_"));
        }
        // Zweiter Start: keine erneute Migration, kein Fehler.
        database.shutdown(2_000);
        database = Database.create(new PluginConfig.DatabaseSettings(Dialect.SQLITE, "stats.db",
                "", 0, "", "", "", "", 3, "ss_"), dir, Logger.getLogger("test"));
        database.start().join();
    }

    @Test
    void writesDiffsAndRanks() throws Exception {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        UUID ghost = UUID.randomUUID();
        queue.submit(snapshot(alice, "Alice", 100, Map.of(
                "minecraft:stone", new PlayerStats.BlockCount(80, 5),
                "minecraft:dirt", new PlayerStats.BlockCount(20, 0)), false), true, false);
        queue.submit(snapshot(bob, ".BedrockBob", 300, Map.of(
                "minecraft:sand", new PlayerStats.BlockCount(300, 0)), false), true, false);
        queue.submit(snapshot(ghost, "Ghost", 999, Map.of(), true), true, false);
        assertEquals(0, queue.flush(Duration.ofSeconds(5)));

        // Delta: Alice baut weiter ab, dirt verschwindet (z. B. Stats zurückgesetzt), neuer Block kommt dazu.
        queue.submit(snapshot(alice, "Alice", 150, Map.of(
                "minecraft:stone", new PlayerStats.BlockCount(130, 5),
                "minecraft:gravel", new PlayerStats.BlockCount(20, 0)), false), false, false);
        assertEquals(0, queue.flush(Duration.ofSeconds(5)));

        var aliceRow = database.read(c -> repository.findByName(c, "alice")).join().orElseThrow();
        assertEquals(150, aliceRow.totals().blocksMined());
        List<StatsRepository.BlockEntry> blocks = database.read(c -> repository.topBlocks(c, aliceRow.id(), false, 10)).join();
        assertEquals(List.of(new StatsRepository.BlockEntry("minecraft:stone", 130),
                new StatsRepository.BlockEntry("minecraft:gravel", 20)), blocks);
        List<StatsRepository.BlockEntry> placed = database.read(c -> repository.topBlocks(c, aliceRow.id(), true, 10)).join();
        assertEquals(List.of(new StatsRepository.BlockEntry("minecraft:stone", 5)), placed);

        List<StatsRepository.RankEntry> ranking = database.read(c -> repository.ranking(c, Category.MINED, 0, 10)).join();
        assertEquals(List.of(new StatsRepository.RankEntry(".BedrockBob", 300), new StatsRepository.RankEntry("Alice", 150)),
                ranking);
        assertEquals(2, database.read(repository::rankedCount).join());
        assertEquals(2, database.read(c -> repository.rankOf(c, Category.MINED, 150)).join());
        assertEquals(1, database.read(c -> repository.rankOf(c, Category.DISTANCE, 3000)).join());

        StatsRepository.ServerTotals totals = database.read(repository::totals).join();
        assertEquals(3, totals.players());
        assertEquals(150 + 300 + 999, totals.blocksMined());

        assertTrue(database.read(c -> repository.findByUuid(c, ghost)).join().orElseThrow().hidden());
        assertEquals(3, database.read(repository::allNames).join().size());
    }

    @Test
    void importBatchSkipsPlayersSyncedThisSession() {
        UUID online = UUID.randomUUID();
        UUID offline = UUID.randomUUID();
        queue.submit(snapshot(online, "Online", 500, Map.of(), false), true, false);
        assertEquals(0, queue.flush(Duration.ofSeconds(5)));

        int written = queue.writeImportBatch(List.of(
                snapshot(online, "Online", 1, Map.of(), false),
                snapshot(offline, "Offline", 42, Map.of("minecraft:stone", new PlayerStats.BlockCount(42, 0)), false)))
                .join();
        assertEquals(1, written);
        assertEquals(500, database.read(c -> repository.findByUuid(c, online)).join().orElseThrow().totals().blocksMined());
        assertEquals(42, database.read(c -> repository.findByUuid(c, offline)).join().orElseThrow().totals().blocksMined());
        assertTrue(database.read(repository::lastSyncTimes).join().containsKey(offline));
    }
}
