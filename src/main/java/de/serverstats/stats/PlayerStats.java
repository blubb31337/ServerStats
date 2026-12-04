package de.serverstats.stats;

import java.util.Map;

/** Aggregierte Werte eines Spielers: Zeile in {@code player} plus Zeilen in {@code block}. */
public record PlayerStats(Totals totals, Map<String, BlockCount> blocks) {

    public PlayerStats {
        blocks = Map.copyOf(blocks);
    }

    public record BlockCount(long mined, long placed) {
    }

    public record Totals(
            long blocksMined, long blocksPlaced,
            String topMinedKey, long topMinedCount,
            String topPlacedKey, long topPlacedCount,
            long mobKills, long animalKills, long playerKills, long deaths,
            long playTimeTicks,
            long distanceCm, long distWalkCm, long distSwimCm, long distElytraCm,
            long distBoatCm, long distMountCm, long distOtherCm) {
    }
}
