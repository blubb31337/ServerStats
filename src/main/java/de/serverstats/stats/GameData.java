package de.serverstats.stats;

import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.entity.Ambient;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.WaterMob;
import org.bukkit.inventory.ItemType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Aus der Paper-API abgeleitete, unveränderliche Spieldaten: welche Statistiken abgefragt werden,
 * Item→Block-Zuordnung und Tier-Erkennung. Wird einmal im Main-Thread gebaut.
 */
public final class GameData {

    public enum Bucket { MINED, USED, KILLED, CUSTOM }

    /** Eine einzelne {@code Player#getStatistic}-Abfrage. Genau eines von material/entity ist gesetzt oder keines. */
    public record StatQuery(Statistic statistic, Material material, EntityType entity, Bucket bucket, String key) {
    }

    private final List<StatQuery> queries;
    private final Map<String, String> itemToBlock;
    private final Set<String> animalEntities;

    private GameData(List<StatQuery> queries, Map<String, String> itemToBlock, Set<String> animalEntities) {
        this.queries = List.copyOf(queries);
        this.itemToBlock = Map.copyOf(itemToBlock);
        this.animalEntities = Set.copyOf(animalEntities);
    }

    public static GameData build() {
        List<StatQuery> queries = new ArrayList<>(2500);
        Map<String, String> itemToBlock = new HashMap<>();
        Set<String> animals = new HashSet<>();

        for (Material material : Material.values()) {
            // isLegacy() zuerst: isBlock()/isItem() würden bei Legacy-Materialien die Legacy-Unterstützung initialisieren.
            if (material.isLegacy()) {
                continue;
            }
            if (material.isBlock()) {
                queries.add(new StatQuery(Statistic.MINE_BLOCK, material, null, Bucket.MINED, material.getKey().toString()));
            }
            ItemType itemType = material.asItemType();
            if (itemType != null && itemType.hasBlockType()) {
                String itemKey = material.getKey().toString();
                itemToBlock.put(itemKey, itemType.getBlockType().getKey().toString());
                queries.add(new StatQuery(Statistic.USE_ITEM, material, null, Bucket.USED, itemKey));
            }
        }

        for (EntityType type : EntityType.values()) {
            Class<? extends Entity> entityClass = type.getEntityClass();
            if (type == EntityType.UNKNOWN || entityClass == null || !isAnimal(entityClass)) {
                continue;
            }
            String key = type.getKey().toString();
            animals.add(key);
            queries.add(new StatQuery(Statistic.KILL_ENTITY, null, type, Bucket.KILLED, key));
        }

        for (Statistic statistic : Statistic.values()) {
            if (statistic.getType() != Statistic.Type.UNTYPED) {
                continue;
            }
            boolean wanted = statistic.name().endsWith("_ONE_CM")
                    || statistic == Statistic.PLAY_ONE_MINUTE
                    || statistic == Statistic.MOB_KILLS
                    || statistic == Statistic.PLAYER_KILLS
                    || statistic == Statistic.DEATHS;
            if (wanted) {
                queries.add(new StatQuery(statistic, null, null, Bucket.CUSTOM, customKey(statistic)));
            }
        }
        return new GameData(queries, itemToBlock, animals);
    }

    /** Tier = Animals, WaterMob oder Ambient, aber nicht Enemy (schließt z. B. Hoglin aus). */
    public static boolean isAnimal(Class<?> entityClass) {
        boolean animalLike = Animals.class.isAssignableFrom(entityClass)
                || WaterMob.class.isAssignableFrom(entityClass)
                || Ambient.class.isAssignableFrom(entityClass);
        return animalLike && !Enemy.class.isAssignableFrom(entityClass);
    }

    /** Vanilla-Schlüssel einer untypisierten Statistik; Bukkit nennt play_time noch PLAY_ONE_MINUTE. */
    static String customKey(Statistic statistic) {
        if (statistic == Statistic.PLAY_ONE_MINUTE) {
            return RawStats.PLAY_TIME;
        }
        return statistic.getKey().toString();
    }

    public List<StatQuery> queries() {
        return queries;
    }

    public StatsAggregator aggregator(Set<String> excludedItems) {
        return new StatsAggregator(itemToBlock, animalEntities, excludedItems);
    }
}
