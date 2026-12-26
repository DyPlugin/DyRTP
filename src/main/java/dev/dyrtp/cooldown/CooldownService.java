package dev.dyrtp.cooldown;

import dev.dyrtp.rank.RankRules;
import dev.dyrtp.DyRTP;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public class CooldownService {

    private final DyRTP plugin;
    private final Map<String, Long> cooldowns = new ConcurrentHashMap<>();
    private final RankRules ranks;

    public CooldownService(DyRTP plugin) {
        this.plugin = plugin;
        this.ranks = new RankRules(plugin);
    }

    public long remainingSeconds(Player player, World world) {
        if (!plugin.getConfig().getBoolean("cooldown.enabled", false)) {
            return 0L;
        }
        if (player.hasPermission("dyrtp.bypass.cooldown")) {
            return 0L;
        }
        long expiresAt = expiresAt(player.getUniqueId(), world);
        long remainingMillis = expiresAt - System.currentTimeMillis();
        return Math.max(0L, (remainingMillis + 999L) / 1000L);
    }

    public void start(Player player, World world) {
        if (!plugin.getConfig().getBoolean("cooldown.enabled", false)) {
            return;
        }
        int seconds = ranks.cooldownSeconds(player, world);
        long now = System.currentTimeMillis();
        // Expired cooldowns were never removed before; forget them now and then so the map stays small.
        if (cooldowns.size() >= 512) cooldowns.values().removeIf(expiresAt -> expiresAt <= now);
        cooldowns.put(key(player.getUniqueId(), world), now + seconds * 1000L);
        if (seconds > 0 && persistent()) {
            plugin.getPlayerDataStore().setCooldown(player.getUniqueId(), storedName(world), now + seconds * 1000L);
        }
    }

    /** cooldown.persist: running cooldowns are also written to players.yml and survive a restart. */
    private boolean persistent() {
        return plugin.getConfig().getBoolean("cooldown.persist", false) && plugin.getPlayerDataStore() != null;
    }

    private long expiresAt(UUID player, World world) {
        String key = key(player, world);
        Long known = cooldowns.get(key);
        if (known != null) return known;
        if (!persistent()) return 0L;
        // Read from players.yml once per player and world, then answered from memory.
        long stored = plugin.getPlayerDataStore().cooldown(player, storedName(world));
        cooldowns.put(key, stored);
        return stored;
    }

    private String storedName(World world) {
        return plugin.getConfig().getBoolean("cooldown.per-world", false) ? world.getName() : "*";
    }

    public void clear() {
        cooldowns.clear();
    }

    private String key(UUID uuid, World world) {
        if (plugin.getConfig().getBoolean("cooldown.per-world", false)) {
            return uuid + ":" + world.getName();
        }
        return uuid.toString();
    }
}
