package de.serverstats.stats;

import java.util.Map;

/**
 * Vanilla-Statistiken eines Spielers mit vollständigen Schlüsseln ("minecraft:stone").
 * Gemeinsame Form für Online-Abfrage und JSON-Import.
 *
 * @param mined       minecraft:mined (Block → Anzahl)
 * @param used        minecraft:used (Item → Anzahl)
 * @param killed      minecraft:killed (Entity → Anzahl)
 * @param custom      minecraft:custom (Statistik → Wert)
 * @param dataVersion DataVersion der Datei oder {@code null}
 */
public record RawStats(Map<String, Long> mined, Map<String, Long> used, Map<String, Long> killed,
                       Map<String, Long> custom, Integer dataVersion) {

    public static final String PLAY_TIME = "minecraft:play_time";
    public static final String PLAY_ONE_MINUTE_LEGACY = "minecraft:play_one_minute";
    public static final String MOB_KILLS = "minecraft:mob_kills";
    public static final String PLAYER_KILLS = "minecraft:player_kills";
    public static final String DEATHS = "minecraft:deaths";

    public RawStats {
        mined = Map.copyOf(mined);
        used = Map.copyOf(used);
        killed = Map.copyOf(killed);
        custom = Map.copyOf(custom);
    }
}
