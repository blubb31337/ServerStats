package de.serverstats.config;

import de.serverstats.util.NumberFormatter;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

import java.util.HashMap;
import java.util.Map;

/** Texte aus der messages.yml (MiniMessage). Unveränderlich; bei Reload neu geladen. */
public final class Messages {

    private final Map<String, String> texts;
    private final NumberFormatter formatter;
    private final MiniMessage miniMessage = MiniMessage.miniMessage();

    private Messages(Map<String, String> texts) {
        this.texts = Map.copyOf(texts);
        this.formatter = new NumberFormatter(new NumberFormatter.Units(
                raw("unit.days"), raw("unit.hours"), raw("unit.minutes"),
                raw("unit.km"), raw("unit.million"), raw("unit.billion"),
                raw("unit.block"), raw("unit.blocks")));
    }

    /** Lädt alle Texte; fehlende Schlüssel kommen aus der Standarddatei im Jar. */
    public static Messages load(YamlConfiguration file, YamlConfiguration defaults) {
        Map<String, String> texts = new HashMap<>();
        collect(defaults, texts);
        collect(file, texts);
        return new Messages(texts);
    }

    private static void collect(ConfigurationSection section, Map<String, String> target) {
        for (String key : section.getKeys(true)) {
            if (section.isString(key)) {
                target.put(key, section.getString(key));
            }
        }
    }

    public String raw(String key) {
        return texts.getOrDefault(key, key);
    }

    public Component get(String key, TagResolver... resolvers) {
        return miniMessage.deserialize(raw(key), resolvers);
    }

    public void send(Audience audience, String key, TagResolver... resolvers) {
        audience.sendMessage(get(key, resolvers));
    }

    public NumberFormatter format() {
        return formatter;
    }

    /**
     * Anzeigename eines Blocks: übersetzt in der Client-Sprache ({@code block.<ns>.<pfad>}, Vanilla-Schema)
     * oder als Schlüssel. {@code null} → Text {@code common.none}.
     */
    public Component blockName(String key, PluginConfig.BlockNames mode) {
        if (key == null) {
            return get("common.none");
        }
        int colon = key.indexOf(':');
        String namespace = colon >= 0 ? key.substring(0, colon) : "minecraft";
        String path = colon >= 0 ? key.substring(colon + 1) : key;
        if (mode == PluginConfig.BlockNames.KEY) {
            return Component.text("minecraft".equals(namespace) ? path : key);
        }
        return Component.translatable("block." + namespace + "." + path.replace('/', '.'));
    }
}
