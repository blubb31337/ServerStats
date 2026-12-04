package de.serverstats.stats;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Einzige Ableitungslogik für Online-Snapshots und Import. Rein, ohne Bukkit-Zugriff, thread-sicher.
 */
public final class StatsAggregator {

    private enum DistanceGroup { WALK, SWIM, ELYTRA, BOAT, MOUNT, OTHER }

    private static final String ONE_CM_SUFFIX = "_one_cm";
    private static final String FALL = "minecraft:fall_one_cm";
    private static final Map<String, DistanceGroup> DISTANCE_GROUPS = Map.ofEntries(
            Map.entry("minecraft:walk_one_cm", DistanceGroup.WALK),
            Map.entry("minecraft:sprint_one_cm", DistanceGroup.WALK),
            Map.entry("minecraft:crouch_one_cm", DistanceGroup.WALK),
            Map.entry("minecraft:swim_one_cm", DistanceGroup.SWIM),
            Map.entry("minecraft:walk_on_water_one_cm", DistanceGroup.SWIM),
            Map.entry("minecraft:walk_under_water_one_cm", DistanceGroup.SWIM),
            Map.entry("minecraft:aviate_one_cm", DistanceGroup.ELYTRA),
            Map.entry("minecraft:boat_one_cm", DistanceGroup.BOAT),
            Map.entry("minecraft:horse_one_cm", DistanceGroup.MOUNT),
            Map.entry("minecraft:pig_one_cm", DistanceGroup.MOUNT),
            Map.entry("minecraft:strider_one_cm", DistanceGroup.MOUNT),
            Map.entry("minecraft:happy_ghast_one_cm", DistanceGroup.MOUNT),
            Map.entry("minecraft:nautilus_one_cm", DistanceGroup.MOUNT));

    private final Map<String, String> itemToBlock;
    private final Set<String> animalEntities;
    private final Set<String> excludedItems;

    /**
     * @param itemToBlock    Item-Schlüssel → Block-Schlüssel (nur Items mit Blockform)
     * @param animalEntities Entity-Schlüssel, die als Tier zählen
     * @param excludedItems  Item-Schlüssel, die nicht als „platziert“ zählen
     */
    public StatsAggregator(Map<String, String> itemToBlock, Set<String> animalEntities, Set<String> excludedItems) {
        this.itemToBlock = Map.copyOf(itemToBlock);
        this.animalEntities = Set.copyOf(animalEntities);
        this.excludedItems = Set.copyOf(excludedItems);
    }

    public PlayerStats aggregate(RawStats raw) {
        Map<String, long[]> blocks = new HashMap<>();

        long mined = 0;
        for (Map.Entry<String, Long> e : raw.mined().entrySet()) {
            long count = e.getValue();
            if (count <= 0) {
                continue;
            }
            mined += count;
            blocks.computeIfAbsent(e.getKey(), k -> new long[2])[0] += count;
        }

        long placed = 0;
        for (Map.Entry<String, Long> e : raw.used().entrySet()) {
            long count = e.getValue();
            if (count <= 0 || excludedItems.contains(e.getKey())) {
                continue;
            }
            String block = itemToBlock.get(e.getKey());
            if (block == null) {
                continue;
            }
            placed += count;
            blocks.computeIfAbsent(block, k -> new long[2])[1] += count;
        }

        long animals = 0;
        for (Map.Entry<String, Long> e : raw.killed().entrySet()) {
            if (animalEntities.contains(e.getKey()) && e.getValue() > 0) {
                animals += e.getValue();
            }
        }

        long[] distance = new long[DistanceGroup.values().length];
        for (Map.Entry<String, Long> e : raw.custom().entrySet()) {
            String key = e.getKey();
            if (!key.endsWith(ONE_CM_SUFFIX) || key.equals(FALL) || e.getValue() <= 0) {
                continue;
            }
            DistanceGroup group = DISTANCE_GROUPS.getOrDefault(key, DistanceGroup.OTHER);
            distance[group.ordinal()] += e.getValue();
        }
        long distanceTotal = 0;
        for (long d : distance) {
            distanceTotal += d;
        }

        String topMinedKey = null;
        long topMined = 0;
        String topPlacedKey = null;
        long topPlaced = 0;
        Map<String, PlayerStats.BlockCount> blockCounts = new HashMap<>(blocks.size() * 2);
        for (Map.Entry<String, long[]> e : blocks.entrySet()) {
            String key = e.getKey();
            long m = e.getValue()[0];
            long p = e.getValue()[1];
            blockCounts.put(key, new PlayerStats.BlockCount(m, p));
            if (isBetter(key, m, topMinedKey, topMined)) {
                topMinedKey = key;
                topMined = m;
            }
            if (isBetter(key, p, topPlacedKey, topPlaced)) {
                topPlacedKey = key;
                topPlaced = p;
            }
        }

        Map<String, Long> custom = raw.custom();
        PlayerStats.Totals totals = new PlayerStats.Totals(
                mined, placed,
                topMinedKey, topMined,
                topPlacedKey, topPlaced,
                custom.getOrDefault(RawStats.MOB_KILLS, 0L),
                animals,
                custom.getOrDefault(RawStats.PLAYER_KILLS, 0L),
                custom.getOrDefault(RawStats.DEATHS, 0L),
                custom.getOrDefault(RawStats.PLAY_TIME, 0L),
                distanceTotal,
                distance[DistanceGroup.WALK.ordinal()],
                distance[DistanceGroup.SWIM.ordinal()],
                distance[DistanceGroup.ELYTRA.ordinal()],
                distance[DistanceGroup.BOAT.ordinal()],
                distance[DistanceGroup.MOUNT.ordinal()],
                distance[DistanceGroup.OTHER.ordinal()]);
        return new PlayerStats(totals, blockCounts);
    }

    /** Höherer Wert gewinnt; bei Gleichstand der alphabetisch kleinere Schlüssel (deterministisch). */
    private static boolean isBetter(String key, long value, String currentKey, long currentValue) {
        if (value <= 0) {
            return false;
        }
        if (currentKey == null || value > currentValue) {
            return true;
        }
        return value == currentValue && key.compareTo(currentKey) < 0;
    }

    /** Normalisiert Eingaben aus der Config: "Carrot" → "minecraft:carrot". */
    public static String normalizeKey(String key) {
        String lower = key.trim().toLowerCase(java.util.Locale.ROOT);
        return lower.indexOf(':') >= 0 ? lower : "minecraft:" + lower;
    }
}
