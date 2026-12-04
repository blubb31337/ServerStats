package de.serverstats.database;

import de.serverstats.stats.Category;
import de.serverstats.stats.PlayerSnapshot;
import de.serverstats.stats.PlayerStats;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Sämtliches SQL. Nur PreparedStatements; Spaltennamen stammen aus Konstanten bzw. {@link Category}. */
public final class StatsRepository {

    public record PlayerRow(long id, UUID uuid, String name, Long lastSeen, long lastSync, boolean hidden,
                            PlayerStats.Totals totals) {
    }

    public record BlockEntry(String key, long count) {
    }

    public record RankEntry(String name, long value) {
    }

    public record ServerTotals(long players, long blocksMined, long blocksPlaced, long distanceCm, long mobKills,
                               long playTimeTicks) {
    }

    private static final List<String> PLAYER_COLUMNS = List.of(
            "uuid", "name", "name_lower", "last_seen", "last_sync", "source", "data_version", "hidden",
            "blocks_mined", "blocks_placed", "top_mined_key", "top_mined_count", "top_placed_key", "top_placed_count",
            "mob_kills", "animal_kills", "player_kills", "deaths", "play_time_ticks",
            "distance_cm", "dist_walk_cm", "dist_swim_cm", "dist_elytra_cm", "dist_boat_cm", "dist_mount_cm",
            "dist_other_cm");
    private static final String SELECT_PLAYER = "SELECT id, uuid, name, last_seen, last_sync, hidden, "
            + String.join(", ", PLAYER_COLUMNS.subList(8, PLAYER_COLUMNS.size()));

    private final String player;
    private final String block;
    private final String upsertPlayer;
    private final String upsertBlock;
    private final String insertBlock;

    public StatsRepository(Dialect dialect, String prefix) {
        this.player = prefix + "player";
        this.block = prefix + "block";
        this.upsertPlayer = dialect.upsert(player, PLAYER_COLUMNS, List.of("uuid"),
                PLAYER_COLUMNS.subList(1, PLAYER_COLUMNS.size()));
        List<String> blockColumns = List.of("player_id", "block_key", "mined", "placed");
        this.upsertBlock = dialect.upsert(block, blockColumns, List.of("player_id", "block_key"),
                List.of("mined", "placed"));
        this.insertBlock = "INSERT INTO " + block + " (player_id, block_key, mined, placed) VALUES (?, ?, ?, ?)";
    }

    // ---------- Schreiben (nur Write-Thread) ----------

    /** Schreibt die Spielerzeile (absolut, idempotent) und liefert deren id. */
    public long upsertPlayer(Connection c, PlayerSnapshot s, long now) throws SQLException {
        PlayerStats.Totals t = s.stats().totals();
        try (PreparedStatement ps = c.prepareStatement(upsertPlayer)) {
            int i = 1;
            ps.setString(i++, s.uuid().toString());
            ps.setString(i++, s.name());
            ps.setString(i++, s.name().toLowerCase(Locale.ROOT));
            if (s.lastSeen() == null) {
                ps.setNull(i++, Types.BIGINT);
            } else {
                ps.setLong(i++, s.lastSeen());
            }
            ps.setLong(i++, now);
            ps.setString(i++, s.source().name());
            if (s.dataVersion() == null) {
                ps.setNull(i++, Types.INTEGER);
            } else {
                ps.setInt(i++, s.dataVersion());
            }
            ps.setBoolean(i++, s.hidden());
            ps.setLong(i++, t.blocksMined());
            ps.setLong(i++, t.blocksPlaced());
            ps.setString(i++, t.topMinedKey());
            ps.setLong(i++, t.topMinedCount());
            ps.setString(i++, t.topPlacedKey());
            ps.setLong(i++, t.topPlacedCount());
            ps.setLong(i++, t.mobKills());
            ps.setLong(i++, t.animalKills());
            ps.setLong(i++, t.playerKills());
            ps.setLong(i++, t.deaths());
            ps.setLong(i++, t.playTimeTicks());
            ps.setLong(i++, t.distanceCm());
            ps.setLong(i++, t.distWalkCm());
            ps.setLong(i++, t.distSwimCm());
            ps.setLong(i++, t.distElytraCm());
            ps.setLong(i++, t.distBoatCm());
            ps.setLong(i++, t.distMountCm());
            ps.setLong(i, t.distOtherCm());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM " + player + " WHERE uuid = ?")) {
            ps.setString(1, s.uuid().toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SQLException("Spielerzeile nach Upsert nicht gefunden: " + s.uuid());
                }
                return rs.getLong(1);
            }
        }
    }

    /** Ersetzt alle Blockzeilen eines Spielers. */
    public void replaceBlocks(Connection c, long playerId, Map<String, PlayerStats.BlockCount> blocks)
            throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + block + " WHERE player_id = ?")) {
            ps.setLong(1, playerId);
            ps.executeUpdate();
        }
        writeBlocks(c, insertBlock, playerId, blocks);
    }

    /** Schreibt nur die übergebenen (geänderten) Blockzeilen. */
    public void upsertBlocks(Connection c, long playerId, Map<String, PlayerStats.BlockCount> blocks)
            throws SQLException {
        writeBlocks(c, upsertBlock, playerId, blocks);
    }

    public void deleteBlocks(Connection c, long playerId, Collection<String> keys) throws SQLException {
        if (keys.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM " + block + " WHERE player_id = ? AND block_key = ?")) {
            for (String key : keys) {
                ps.setLong(1, playerId);
                ps.setString(2, key);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static void writeBlocks(Connection c, String sql, long playerId,
                                    Map<String, PlayerStats.BlockCount> blocks) throws SQLException {
        if (blocks.isEmpty()) {
            return;
        }
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            for (Map.Entry<String, PlayerStats.BlockCount> e : blocks.entrySet()) {
                ps.setLong(1, playerId);
                ps.setString(2, e.getKey());
                ps.setLong(3, e.getValue().mined());
                ps.setLong(4, e.getValue().placed());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    // ---------- Lesen (Read-Threads) ----------

    public Optional<PlayerRow> findByUuid(Connection c, UUID uuid) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT_PLAYER + " FROM " + player + " WHERE uuid = ?")) {
            ps.setString(1, uuid.toString());
            return readPlayer(ps);
        }
    }

    /** Bei mehreren Treffern (Namenswechsel) der zuletzt gesehene. */
    public Optional<PlayerRow> findByName(Connection c, String name) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT_PLAYER + " FROM " + player
                + " WHERE name_lower = ? ORDER BY last_seen DESC, id DESC LIMIT 1")) {
            ps.setString(1, name.toLowerCase(Locale.ROOT));
            return readPlayer(ps);
        }
    }

    private static Optional<PlayerRow> readPlayer(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                return Optional.empty();
            }
            long lastSeen = rs.getLong("last_seen");
            Long lastSeenValue = rs.wasNull() ? null : lastSeen;
            PlayerStats.Totals totals = new PlayerStats.Totals(
                    rs.getLong("blocks_mined"), rs.getLong("blocks_placed"),
                    rs.getString("top_mined_key"), rs.getLong("top_mined_count"),
                    rs.getString("top_placed_key"), rs.getLong("top_placed_count"),
                    rs.getLong("mob_kills"), rs.getLong("animal_kills"),
                    rs.getLong("player_kills"), rs.getLong("deaths"),
                    rs.getLong("play_time_ticks"),
                    rs.getLong("distance_cm"), rs.getLong("dist_walk_cm"), rs.getLong("dist_swim_cm"),
                    rs.getLong("dist_elytra_cm"), rs.getLong("dist_boat_cm"), rs.getLong("dist_mount_cm"),
                    rs.getLong("dist_other_cm"));
            return Optional.of(new PlayerRow(rs.getLong("id"), UUID.fromString(rs.getString("uuid")),
                    rs.getString("name"), lastSeenValue, rs.getLong("last_sync"), rs.getBoolean("hidden"), totals));
        }
    }

    public List<BlockEntry> topBlocks(Connection c, long playerId, boolean placed, int limit) throws SQLException {
        String column = placed ? "placed" : "mined";
        try (PreparedStatement ps = c.prepareStatement("SELECT block_key, " + column + " FROM " + block
                + " WHERE player_id = ? AND " + column + " > 0 ORDER BY " + column + " DESC, block_key LIMIT ?")) {
            ps.setLong(1, playerId);
            ps.setInt(2, limit);
            List<BlockEntry> result = new ArrayList<>(limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new BlockEntry(rs.getString(1), rs.getLong(2)));
                }
            }
            return result;
        }
    }

    public List<RankEntry> ranking(Connection c, Category category, int offset, int limit) throws SQLException {
        String column = category.column();
        try (PreparedStatement ps = c.prepareStatement("SELECT name, " + column + " FROM " + player
                + " WHERE hidden = 0 ORDER BY " + column + " DESC, id LIMIT ? OFFSET ?")) {
            ps.setInt(1, limit);
            ps.setInt(2, offset);
            List<RankEntry> result = new ArrayList<>(limit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    result.add(new RankEntry(rs.getString(1), rs.getLong(2)));
                }
            }
            return result;
        }
    }

    public int rankedCount(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM " + player + " WHERE hidden = 0");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    /** Platz = Anzahl sichtbarer Spieler mit größerem Wert + 1. */
    public long rankOf(Connection c, Category category, long value) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*) FROM " + player
                + " WHERE hidden = 0 AND " + category.column() + " > ?")) {
            ps.setLong(1, value);
            try (ResultSet rs = ps.executeQuery()) {
                return (rs.next() ? rs.getLong(1) : 0) + 1;
            }
        }
    }

    public ServerTotals totals(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT COUNT(*), COALESCE(SUM(blocks_mined), 0), "
                + "COALESCE(SUM(blocks_placed), 0), COALESCE(SUM(distance_cm), 0), COALESCE(SUM(mob_kills), 0), "
                + "COALESCE(SUM(play_time_ticks), 0) FROM " + player);
             ResultSet rs = ps.executeQuery()) {
            rs.next();
            return new ServerTotals(rs.getLong(1), rs.getLong(2), rs.getLong(3), rs.getLong(4), rs.getLong(5),
                    rs.getLong(6));
        }
    }

    /** UUID → last_sync (Epoch-Millis) aller Spieler, für den Import. */
    public Map<UUID, Long> lastSyncTimes(Connection c) throws SQLException {
        Map<UUID, Long> result = new HashMap<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT uuid, last_sync FROM " + player);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                try {
                    result.put(UUID.fromString(rs.getString(1)), rs.getLong(2));
                } catch (IllegalArgumentException ignored) {
                    // Fremde Zeile mit ungültiger UUID ignorieren.
                }
            }
        }
        return result;
    }

    public List<String> allNames(Connection c) throws SQLException {
        List<String> names = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT name FROM " + player);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                names.add(rs.getString(1));
            }
        }
        return names;
    }
}
