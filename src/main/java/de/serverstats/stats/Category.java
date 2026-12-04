package de.serverstats.stats;

import java.util.List;
import java.util.Locale;
import java.util.Optional;

/** Ranglisten-Kategorien. Spaltennamen stammen ausschließlich aus diesem Enum. */
public enum Category {
    MINED("abgebaut", "blocks_mined", Kind.COUNT),
    PLACED("platziert", "blocks_placed", Kind.COUNT),
    DISTANCE("strecke", "distance_cm", Kind.DISTANCE, "travel"),
    ELYTRA("elytra", "dist_elytra_cm", Kind.DISTANCE),
    MOBS("mobs", "mob_kills", Kind.COUNT),
    KILLS("kills", "player_kills", Kind.COUNT),
    DEATHS("tode", "deaths", Kind.COUNT),
    PLAYTIME("spielzeit", "play_time_ticks", Kind.TIME);

    public enum Kind { COUNT, DISTANCE, TIME }

    private final String id;
    private final String column;
    private final Kind kind;
    private final List<String> aliases;

    Category(String id, String column, Kind kind, String... aliases) {
        this.id = id;
        this.column = column;
        this.kind = kind;
        this.aliases = List.of(aliases);
    }

    public String id() {
        return id;
    }

    public String column() {
        return column;
    }

    public Kind kind() {
        return kind;
    }

    public List<String> aliases() {
        return aliases;
    }

    /** Wert dieser Kategorie aus einer Spielerzeile. */
    public long value(PlayerStats.Totals t) {
        return switch (this) {
            case MINED -> t.blocksMined();
            case PLACED -> t.blocksPlaced();
            case DISTANCE -> t.distanceCm();
            case ELYTRA -> t.distElytraCm();
            case MOBS -> t.mobKills();
            case KILLS -> t.playerKills();
            case DEATHS -> t.deaths();
            case PLAYTIME -> t.playTimeTicks();
        };
    }

    public static Optional<Category> byId(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        for (Category category : values()) {
            if (category.id.equals(lower) || category.aliases.contains(lower)) {
                return Optional.of(category);
            }
        }
        return Optional.empty();
    }
}
