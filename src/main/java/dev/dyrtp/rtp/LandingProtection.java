package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A few seconds without damage after an RTP, so a player is not killed by a fall, a mob or lava before they can look
 * around. Off until landing-protection.enabled is true. With end-on-attack the protection ends as soon as the player
 * hits something. Time-based and thread-safe, so damage events from any Folia region can ask.
 */
public final class LandingProtection {
    private final DyRTP plugin;
    private final Map<UUID, Long> until = new ConcurrentHashMap<>();

    public LandingProtection(DyRTP plugin) {
        this.plugin = plugin;
    }

    public boolean enabled() {
        return plugin.getConfig().getBoolean("landing-protection.enabled", false);
    }

    public int seconds() {
        return Math.max(1, Math.min(300, plugin.getConfig().getInt("landing-protection.seconds", 5)));
    }

    public boolean endOnAttack() {
        return plugin.getConfig().getBoolean("landing-protection.end-on-attack", true);
    }

    /** Starts the protection; returns the seconds granted, or 0 when the feature is off. */
    public int protect(Player player) {
        if (!enabled()) return 0;
        int seconds = seconds();
        until.put(player.getUniqueId(), System.currentTimeMillis() + seconds * 1000L);
        return seconds;
    }

    public boolean isProtected(UUID player) {
        Long expires = until.get(player);
        if (expires == null) return false;
        if (expires < System.currentTimeMillis()) {
            until.remove(player, expires);
            return false;
        }
        return true;
    }

    /** Ends the protection; true when the player had one. */
    public boolean end(UUID player) {
        Long expires = until.remove(player);
        return expires != null && expires >= System.currentTimeMillis();
    }

    /** Cheapest check for the damage listener: almost always nobody is protected. */
    public boolean isEmpty() {
        return until.isEmpty();
    }

    public void clear() {
        until.clear();
    }
}
