package de.serverstats.stats;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

class StatsJsonParserTest {

    private static StatsJsonParser.Result parseResource(String name) throws Exception {
        try (InputStream in = StatsJsonParserTest.class.getResourceAsStream("/stats/" + name);
             Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return StatsJsonParser.parse(reader);
        }
    }

    @Test
    void currentFormat() throws Exception {
        var ok = assertInstanceOf(StatsJsonParser.Ok.class, parseResource("current.json"));
        RawStats raw = ok.stats();
        assertEquals(4671, raw.dataVersion());
        assertEquals(1200L, raw.mined().get("minecraft:stone"));
        assertEquals(64L, raw.used().get("minecraft:wheat_seeds"));
        assertEquals(3L, raw.killed().get("minecraft:cow"));
        assertEquals(360000L, raw.custom().get(RawStats.PLAY_TIME));
        assertEquals(150000L, raw.custom().get("minecraft:aviate_one_cm"));

        // Ende-zu-Ende mit dem Aggregator
        StatsAggregator aggregator = new StatsAggregator(
                Map.of("minecraft:wheat_seeds", "minecraft:wheat", "minecraft:stone", "minecraft:stone"),
                Set.of("minecraft:cow"), Set.of());
        PlayerStats.Totals t = aggregator.aggregate(raw).totals();
        assertEquals(1500, t.blocksMined());
        assertEquals(64 + 10, t.blocksPlaced());
        assertEquals("minecraft:wheat", t.topPlacedKey());
        assertEquals(3, t.animalKills());
        assertEquals(10_000 + 150_000, t.distanceCm());
    }

    @Test
    void playOneMinuteIsRenamedToPlayTime() throws Exception {
        var ok = assertInstanceOf(StatsJsonParser.Ok.class, parseResource("play_one_minute.json"));
        assertEquals(72000L, ok.stats().custom().get(RawStats.PLAY_TIME));
        assertFalse(ok.stats().custom().containsKey(RawStats.PLAY_ONE_MINUTE_LEGACY));
        assertNull(ok.stats().dataVersion());
    }

    @Test
    void pre113FileIsLegacy() throws Exception {
        assertInstanceOf(StatsJsonParser.Legacy.class, parseResource("pre_1_13.json"));
    }

    @Test
    void brokenFileIsReported() throws Exception {
        assertInstanceOf(StatsJsonParser.Broken.class, parseResource("broken.json"));
        assertInstanceOf(StatsJsonParser.Broken.class, StatsJsonParser.parse(new StringReader("")));
        assertInstanceOf(StatsJsonParser.Broken.class, StatsJsonParser.parse(new StringReader("[1,2]")));
        assertInstanceOf(StatsJsonParser.Broken.class, StatsJsonParser.parse(new StringReader("{\"stats\": 5}")));
    }
}
