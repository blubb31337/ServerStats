package de.serverstats.stats;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.io.Reader;
import java.util.HashMap;
import java.util.Map;

/** Liest eine Vanilla-Stats-Datei ({@code <uuid>.json}) in {@link RawStats}. */
public final class StatsJsonParser {

    public sealed interface Result permits Ok, Legacy, Broken {
    }

    public record Ok(RawStats stats) implements Result {
    }

    /** Datei vor 1.13 (kein {@code stats}-Objekt). */
    public record Legacy() implements Result {
    }

    public record Broken(String reason) implements Result {
    }

    private StatsJsonParser() {
    }

    public static Result parse(Reader reader) {
        JsonElement root;
        try {
            root = JsonParser.parseReader(reader);
        } catch (JsonParseException | IllegalStateException e) {
            return new Broken(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        if (root == null || !root.isJsonObject()) {
            return new Broken("kein JSON-Objekt");
        }
        JsonObject object = root.getAsJsonObject();
        JsonElement statsElement = object.get("stats");
        if (statsElement == null) {
            return new Legacy();
        }
        if (!statsElement.isJsonObject()) {
            return new Broken("'stats' ist kein Objekt");
        }
        JsonObject stats = statsElement.getAsJsonObject();

        Integer dataVersion = null;
        JsonElement dv = object.get("DataVersion");
        if (dv != null && dv.isJsonPrimitive() && dv.getAsJsonPrimitive().isNumber()) {
            dataVersion = dv.getAsInt();
        }

        Map<String, Long> custom = readCategory(stats, "minecraft:custom");
        Long legacyPlayTime = custom.remove(RawStats.PLAY_ONE_MINUTE_LEGACY);
        if (legacyPlayTime != null) {
            custom.merge(RawStats.PLAY_TIME, legacyPlayTime, Long::sum);
        }

        return new Ok(new RawStats(
                readCategory(stats, "minecraft:mined"),
                readCategory(stats, "minecraft:used"),
                readCategory(stats, "minecraft:killed"),
                custom,
                dataVersion));
    }

    private static Map<String, Long> readCategory(JsonObject stats, String category) {
        Map<String, Long> result = new HashMap<>();
        JsonElement element = stats.get(category);
        if (element == null || !element.isJsonObject()) {
            return result;
        }
        for (Map.Entry<String, JsonElement> e : element.getAsJsonObject().entrySet()) {
            if (!e.getValue().isJsonPrimitive()) {
                continue;
            }
            JsonPrimitive value = e.getValue().getAsJsonPrimitive();
            if (!value.isNumber()) {
                continue;
            }
            long number = value.getAsLong();
            if (number != 0) {
                result.merge(StatsAggregator.normalizeKey(e.getKey()), number, Long::sum);
            }
        }
        return result;
    }
}
