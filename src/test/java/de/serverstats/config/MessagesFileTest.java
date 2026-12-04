package de.serverstats.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.Tag;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Jede Nachricht der Standard-messages.yml muss ohne liegengebliebene Tags rendern. */
class MessagesFileTest {

    private static final Set<String> PLACEHOLDERS = Set.of(
            "name", "mined", "placed", "top_mined", "top_placed", "distance", "elytra", "walk", "swim", "boat",
            "mount", "other", "mobs", "animals", "kills", "deaths", "playtime", "rank", "block", "count", "icon",
            "category", "value", "players", "page", "pages", "prev", "next", "input", "categories_1",
            "categories_2", "id", "minutes", "seconds", "error", "folder", "total", "skipped", "percent", "done",
            "imported", "legacy", "errors", "duration");

    private static YamlConfiguration load() throws Exception {
        try (InputStream in = MessagesFileTest.class.getClassLoader().getResourceAsStream("messages.yml")) {
            assertNotNull(in, "messages.yml fehlt");
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            return yaml;
        }
    }

    @Test
    void allMessagesRenderWithoutLeftoverTags() throws Exception {
        YamlConfiguration yaml = load();
        TagResolver placeholders = TagResolver.builder()
                .tag("link", Tag.styling(style -> { }))
                .tag("accent", Tag.styling(style -> { }))
                .resolver(TagResolver.resolver(PLACEHOLDERS, (args, ctx) -> Tag.selfClosingInserting(Component.text("X"))))
                .build();
        int checked = 0;
        for (String key : yaml.getKeys(true)) {
            if (!yaml.isString(key)) {
                continue;
            }
            String plain = PlainTextComponentSerializer.plainText()
                    .serialize(MiniMessage.miniMessage().deserialize(yaml.getString(key), placeholders));
            if (key.equals("help.ranglisten.top-category") || key.equals("top.subheader")) {
                assertTrue(plain.contains("/stats top <kategorie>"), plain);
            } else if (key.equals("help.meine.others")) {
                assertTrue(plain.contains("/stats <spieler>"), plain);
            } else if (key.equals("help.subheader")) {
                assertTrue(plain.contains("/stats hilfe <thema>"), plain);
            } else {
                assertFalse(plain.contains("<") || plain.contains(">"), key + " → " + plain);
            }
            checked++;
        }
        assertTrue(checked > 70, "zu wenige Nachrichten geprüft: " + checked);
    }

    @Test
    void hasMessagesVersionAndCategoryNames() throws Exception {
        YamlConfiguration yaml = load();
        assertEquals(3, yaml.getInt("messages-version"));
        for (de.serverstats.stats.Category category : de.serverstats.stats.Category.values()) {
            assertTrue(yaml.isString("category." + category.id()), "Name fehlt: " + category.id());
            assertNotNull(net.kyori.adventure.text.format.TextColor.fromHexString(
                    yaml.getString("color." + category.id(), "")), "Farbe fehlt/ungültig: " + category.id());
        }
    }
}
