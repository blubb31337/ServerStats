package de.serverstats.sync;

import de.serverstats.ServerStatsPlugin;
import de.serverstats.config.Messages;
import de.serverstats.config.PluginConfig;
import de.serverstats.stats.PlayerStats;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** Dezente, einzeilige Chat-Ansage beim Join und danach periodisch. Zustand nur im Main-Thread. */
public final class Announcer {

    private record Shown(long mined, long placed, String topPlaced, long distance) {
    }

    private final ServerStatsPlugin plugin;
    private final NamespacedKey enabledKey;
    private final Map<UUID, ScheduledTask> tasks = new HashMap<>();
    private final Map<UUID, Shown> lastShown = new HashMap<>();

    public Announcer(ServerStatsPlugin plugin) {
        this.plugin = plugin;
        this.enabledKey = new NamespacedKey(plugin, "announce");
    }

    public void start(Player player) {
        stop(player.getUniqueId());
        PluginConfig.Announce settings = plugin.config().announce();
        if (!settings.enabled()) {
            return;
        }
        long delay = Math.max(1, settings.joinDelaySeconds() * 20L);
        long period = settings.intervalMinutes() * 60L * 20L;
        UUID uuid = player.getUniqueId();
        ScheduledTask task = player.getScheduler().runAtFixedRate(plugin, t -> announce(player), null, delay, period);
        if (task != null) {
            tasks.put(uuid, task);
        }
    }

    public void stop(UUID uuid) {
        ScheduledTask task = tasks.remove(uuid);
        if (task != null) {
            task.cancel();
        }
        lastShown.remove(uuid);
    }

    public void stopAll() {
        tasks.values().forEach(ScheduledTask::cancel);
        tasks.clear();
        lastShown.clear();
    }

    /** Nach Reload: Intervalle/Schalter neu übernehmen. */
    public void restartAll() {
        stopAll();
        for (Player player : Bukkit.getOnlinePlayers()) {
            start(player);
        }
    }

    public boolean isEnabledFor(Player player) {
        Boolean value = player.getPersistentDataContainer().get(enabledKey, PersistentDataType.BOOLEAN);
        return value == null || value;
    }

    /** @return neuer Zustand */
    public boolean toggle(Player player) {
        boolean enabled = !isEnabledFor(player);
        player.getPersistentDataContainer().set(enabledKey, PersistentDataType.BOOLEAN, enabled);
        lastShown.remove(player.getUniqueId());
        return enabled;
    }

    private void announce(Player player) {
        if (!player.isOnline() || !isEnabledFor(player)) {
            return;
        }
        PlayerStats stats = plugin.sync().latest(player.getUniqueId());
        if (stats == null) {
            return;
        }
        PlayerStats.Totals t = stats.totals();
        Shown now = new Shown(t.blocksMined(), t.blocksPlaced(), t.topPlacedKey(), t.distanceCm());
        if (now.equals(lastShown.get(player.getUniqueId()))) {
            return;
        }
        lastShown.put(player.getUniqueId(), now);

        Messages messages = plugin.messages();
        var mined = Placeholder.unparsed("mined", messages.format().blocks(t.blocksMined()));
        var placed = Placeholder.unparsed("placed", messages.format().blocks(t.blocksPlaced()));
        var distance = Placeholder.unparsed("distance", messages.format().km(t.distanceCm()));
        if (t.topPlacedKey() == null) {
            messages.send(player, "announce.line-no-top", mined, placed, distance);
        } else {
            var block = Placeholder.component("block",
                    messages.blockName(t.topPlacedKey(), plugin.config().blockNames()));
            messages.send(player, "announce.line", mined, placed, block, distance);
        }
    }
}
