package de.serverstats.util;

import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.NumberFormat;
import java.util.Locale;

/**
 * Deutsche Zahlenformate. Einheiten kommen aus der messages.yml.
 * Formatter-Instanzen sind nicht thread-sicher, daher pro Aufruf erzeugt.
 */
public final class NumberFormatter {

    public record Units(String days, String hours, String minutes, String km, String million, String billion) {
    }

    private static final long CM_PER_KM = 100_000L;
    private static final long TICKS_PER_MINUTE = 20L * 60L;

    private final Units units;

    public NumberFormatter(Units units) {
        this.units = units;
    }

    /** 123456 → "123.456" */
    public String count(long value) {
        return NumberFormat.getIntegerInstance(Locale.GERMANY).format(value);
    }

    /** Zentimeter → "1.234,5 km" */
    public String km(long centimeters) {
        return oneDecimal(centimeters / (double) CM_PER_KM) + " " + units.km();
    }

    /** Ticks → "12 T 4 Std", "4 Std 12 Min" oder "12 Min" */
    public String playTime(long ticks) {
        long totalMinutes = Math.max(0, ticks) / TICKS_PER_MINUTE;
        long days = totalMinutes / (24 * 60);
        long hours = (totalMinutes % (24 * 60)) / 60;
        long minutes = totalMinutes % 60;
        if (days > 0) {
            return count(days) + " " + units.days() + " " + hours + " " + units.hours();
        }
        if (hours > 0) {
            return hours + " " + units.hours() + " " + minutes + " " + units.minutes();
        }
        return minutes + " " + units.minutes();
    }

    /** Große Zahlen kompakt: 4234567 → "4,2 Mio", 1234567890 → "1,2 Mrd", sonst wie {@link #count}. */
    public String compact(long value) {
        long abs = Math.abs(value);
        if (abs >= 1_000_000_000L) {
            return oneDecimal(value / 1_000_000_000.0) + " " + units.billion();
        }
        if (abs >= 1_000_000L) {
            return oneDecimal(value / 1_000_000.0) + " " + units.million();
        }
        return count(value);
    }

    private static String oneDecimal(double value) {
        DecimalFormat format = new DecimalFormat("#,##0.0", DecimalFormatSymbols.getInstance(Locale.GERMANY));
        format.setRoundingMode(RoundingMode.HALF_UP);
        return format.format(value);
    }
}
