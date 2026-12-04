package de.serverstats.stats;

import org.bukkit.entity.Bat;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Creeper;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.Squid;
import org.bukkit.entity.Zombie;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GameDataTest {

    @Test
    void animalRuleFollowsPaperInterfaces() {
        assertTrue(GameData.isAnimal(Cow.class), "Animals");
        assertTrue(GameData.isAnimal(Squid.class), "WaterMob");
        assertTrue(GameData.isAnimal(Bat.class), "Ambient");
        assertFalse(GameData.isAnimal(Hoglin.class), "Animals + Enemy");
        assertFalse(GameData.isAnimal(Zombie.class));
        assertFalse(GameData.isAnimal(Creeper.class));
    }
}
