package de.serverstats.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentSkipListMap;

/** In-Memory-Namensindex für die Tab-Completion (thread-sicher). */
public final class NameIndex {

    private final ConcurrentSkipListMap<String, String> names = new ConcurrentSkipListMap<>();

    public void put(String name) {
        if (name != null && !name.isBlank()) {
            names.put(name.toLowerCase(Locale.ROOT), name);
        }
    }

    public void putAll(Iterable<String> all) {
        for (String name : all) {
            put(name);
        }
    }

    public List<String> startingWith(String prefix, int limit) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> result = new ArrayList<>(Math.min(limit, 16));
        for (Map.Entry<String, String> entry : names.tailMap(lower, true).entrySet()) {
            if (!entry.getKey().startsWith(lower) || result.size() >= limit) {
                break;
            }
            result.add(entry.getValue());
        }
        return result;
    }
}
