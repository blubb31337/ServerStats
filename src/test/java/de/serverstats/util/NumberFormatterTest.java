package de.serverstats.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NumberFormatterTest {

    private final NumberFormatter f = new NumberFormatter(
            new NumberFormatter.Units("T", "Std", "Min", "km", "Mio", "Mrd", "Block", "Blöcke"));

    @Test
    void blocksWithUnit() {
        assertEquals("0 Blöcke", f.blocks(0));
        assertEquals("1 Block", f.blocks(1));
        assertEquals("123.456 Blöcke", f.blocks(123_456));
        assertEquals("999.999 Blöcke", f.compactBlocks(999_999));
        assertEquals("4,2 Mio Blöcke", f.compactBlocks(4_200_000));
    }

    @Test
    void countUsesGermanGrouping() {
        assertEquals("0", f.count(0));
        assertEquals("999", f.count(999));
        assertEquals("123.456", f.count(123_456));
        assertEquals("1.234.567.890", f.count(1_234_567_890L));
    }

    @Test
    void kilometersWithOneDecimal() {
        assertEquals("0,0 km", f.km(0));
        assertEquals("1.234,5 km", f.km(123_450_000L));
        assertEquals("0,1 km", f.km(5_000));      // 0,05 km → kaufmännisch gerundet
        assertEquals("12,0 km", f.km(1_200_000));
    }

    @Test
    void playTime() {
        long tick = 1, minute = 20 * 60, hour = 60 * minute, day = 24 * hour;
        assertEquals("0 Min", f.playTime(59 * 20 * tick));
        assertEquals("45 Min", f.playTime(45 * minute));
        assertEquals("4 Std 12 Min", f.playTime(4 * hour + 12 * minute));
        assertEquals("12 T 4 Std", f.playTime(12 * day + 4 * hour + 30 * minute));
        assertEquals("1.000 T 0 Std", f.playTime(1000 * day));
    }

    @Test
    void compact() {
        assertEquals("999.999", f.compact(999_999));
        assertEquals("4,2 Mio", f.compact(4_200_000));
        assertEquals("1,5 Mrd", f.compact(1_500_000_000L));
    }
}
