package de.serverstats.stats;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class StatsAggregatorTest {

    private static final Map<String, String> ITEM_TO_BLOCK = Map.of(
            "minecraft:stone", "minecraft:stone",
            "minecraft:wheat_seeds", "minecraft:wheat",
            "minecraft:redstone", "minecraft:redstone_wire",
            "minecraft:carrot", "minecraft:carrots",
            "minecraft:lily_pad", "minecraft:lily_pad",
            "minecraft:frogspawn", "minecraft:frogspawn");
    private static final Set<String> ANIMALS = Set.of("minecraft:cow", "minecraft:squid", "minecraft:bat");

    private static RawStats raw(Map<String, Long> mined, Map<String, Long> used, Map<String, Long> killed,
                                Map<String, Long> custom) {
        return new RawStats(mined, used, killed, custom, null);
    }

    @Test
    void placedMapsItemsToBlocksAndIgnoresNonBlockItems() {
        StatsAggregator aggregator = new StatsAggregator(ITEM_TO_BLOCK, ANIMALS, Set.of());
        PlayerStats stats = aggregator.aggregate(raw(Map.of(), Map.of(
                "minecraft:stone", 10L,
                "minecraft:wheat_seeds", 25L,
                "minecraft:redstone", 7L,
                "minecraft:diamond_sword", 99L,   // kein Block
                "minecraft:lily_pad", 2L), Map.of(), Map.of()));

        assertEquals(44, stats.totals().blocksPlaced());
        assertEquals("minecraft:wheat", stats.totals().topPlacedKey());
        assertEquals(25, stats.totals().topPlacedCount());
        assertEquals(new PlayerStats.BlockCount(0, 7), stats.blocks().get("minecraft:redstone_wire"));
        assertEquals(new PlayerStats.BlockCount(0, 2), stats.blocks().get("minecraft:lily_pad"));
        assertNull(stats.blocks().get("minecraft:diamond_sword"));
    }

    @Test
    void excludedItemsDoNotCountAsPlaced() {
        StatsAggregator aggregator = new StatsAggregator(ITEM_TO_BLOCK, ANIMALS, Set.of("minecraft:carrot"));
        PlayerStats stats = aggregator.aggregate(raw(Map.of(),
                Map.of("minecraft:carrot", 500L, "minecraft:stone", 3L), Map.of(), Map.of()));
        assertEquals(3, stats.totals().blocksPlaced());
        assertEquals("minecraft:stone", stats.totals().topPlacedKey());
    }

    @Test
    void minedSumsAllBlocksAndPicksTopDeterministically() {
        StatsAggregator aggregator = new StatsAggregator(ITEM_TO_BLOCK, ANIMALS, Set.of());
        PlayerStats stats = aggregator.aggregate(raw(Map.of(
                "minecraft:stone", 50L, "minecraft:dirt", 50L, "minecraft:sand", 10L),
                Map.of("minecraft:stone", 4L), Map.of(), Map.of()));
        assertEquals(110, stats.totals().blocksMined());
        // Gleichstand → alphabetisch kleinerer Schlüssel
        assertEquals("minecraft:dirt", stats.totals().topMinedKey());
        assertEquals(50, stats.totals().topMinedCount());
        assertEquals(new PlayerStats.BlockCount(50, 4), stats.blocks().get("minecraft:stone"));
    }

    @Test
    void emptyStatsHaveNoTopBlocks() {
        PlayerStats stats = new StatsAggregator(ITEM_TO_BLOCK, ANIMALS, Set.of())
                .aggregate(raw(Map.of(), Map.of(), Map.of(), Map.of()));
        assertNull(stats.totals().topMinedKey());
        assertNull(stats.totals().topPlacedKey());
        assertEquals(0, stats.totals().distanceCm());
        assertEquals(0, stats.blocks().size());
    }

    @Test
    void animalsCountOnlyConfiguredEntities() {
        StatsAggregator aggregator = new StatsAggregator(ITEM_TO_BLOCK, ANIMALS, Set.of());
        PlayerStats stats = aggregator.aggregate(raw(Map.of(), Map.of(), Map.of(
                "minecraft:cow", 12L, "minecraft:squid", 3L, "minecraft:bat", 1L,
                "minecraft:zombie", 40L, "minecraft:hoglin", 5L),
                Map.of(RawStats.MOB_KILLS, 61L, RawStats.PLAYER_KILLS, 2L, RawStats.DEATHS, 9L)));
        assertEquals(16, stats.totals().animalKills());
        assertEquals(61, stats.totals().mobKills());
        assertEquals(2, stats.totals().playerKills());
        assertEquals(9, stats.totals().deaths());
    }

    @Test
    void distanceGroupsExcludeFallAndCollectUnknown() {
        StatsAggregator aggregator = new StatsAggregator(ITEM_TO_BLOCK, ANIMALS, Set.of());
        PlayerStats stats = aggregator.aggregate(raw(Map.of(), Map.of(), Map.of(), Map.ofEntries(
                Map.entry("minecraft:walk_one_cm", 100L),
                Map.entry("minecraft:sprint_one_cm", 200L),
                Map.entry("minecraft:crouch_one_cm", 5L),
                Map.entry("minecraft:swim_one_cm", 10L),
                Map.entry("minecraft:walk_on_water_one_cm", 20L),
                Map.entry("minecraft:walk_under_water_one_cm", 30L),
                Map.entry("minecraft:aviate_one_cm", 1000L),
                Map.entry("minecraft:boat_one_cm", 40L),
                Map.entry("minecraft:horse_one_cm", 1L),
                Map.entry("minecraft:pig_one_cm", 2L),
                Map.entry("minecraft:strider_one_cm", 3L),
                Map.entry("minecraft:happy_ghast_one_cm", 4L),
                Map.entry("minecraft:nautilus_one_cm", 5L),
                Map.entry("minecraft:minecart_one_cm", 6L),
                Map.entry("minecraft:fly_one_cm", 7L),
                Map.entry("minecraft:climb_one_cm", 8L),
                Map.entry("minecraft:future_thing_one_cm", 9L),
                Map.entry("minecraft:fall_one_cm", 100000L),
                Map.entry(RawStats.PLAY_TIME, 72000L))));
        PlayerStats.Totals t = stats.totals();
        assertEquals(305, t.distWalkCm());
        assertEquals(60, t.distSwimCm());
        assertEquals(1000, t.distElytraCm());
        assertEquals(40, t.distBoatCm());
        assertEquals(15, t.distMountCm());
        assertEquals(30, t.distOtherCm());
        assertEquals(305 + 60 + 1000 + 40 + 15 + 30, t.distanceCm());
        assertEquals(72000, t.playTimeTicks());
    }

    @Test
    void normalizeKey() {
        assertEquals("minecraft:carrot", StatsAggregator.normalizeKey(" Carrot "));
        assertEquals("mymod:thing", StatsAggregator.normalizeKey("MyMod:Thing"));
    }
}
