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
        long expiresAt = cooldowns.getOrDefault(key(player.getUniqueId(), world), 0L);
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
        cooldowns.put(key(player.getUniqueId(), world), System.currentTimeMillis() + seconds * 1000L);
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
