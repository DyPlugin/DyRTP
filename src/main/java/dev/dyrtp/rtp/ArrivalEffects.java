package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Potion effects and a particle burst after a successful RTP, for example slow falling and a portal swirl.
 * Off until arrival-effects.enabled is true. Runs on the player's own thread (Folia-safe); unknown names are skipped.
 */
public final class ArrivalEffects {

    private ArrivalEffects() {
    }

    /** One configured effect: "NAME:seconds" or "NAME:seconds:amplifier". */
    record Potion(String name, int seconds, int amplifier) {
    }

    public static void apply(DyRTP plugin, Player player) {
        if (!plugin.getConfig().getBoolean("arrival-effects.enabled", false)) return;
        if (plugin.getConfig().getBoolean("arrival-effects.clear-hazards", false)) clearHazards(player);
        for (Potion potion : parse(plugin.getConfig().getStringList("arrival-effects.potions"))) {
            PotionEffectType type = type(potion.name());
            if (type == null) continue;
            try {
                player.addPotionEffect(new PotionEffect(type, potion.seconds() * 20, potion.amplifier(), false, false, true));
            } catch (RuntimeException ignored) {
                // An effect another plugin refuses is not a reason to spoil the arrival.
            }
        }
        String particleName = plugin.getConfig().getString("arrival-effects.particles.type", "PORTAL");
        int count = Math.max(0, Math.min(500, plugin.getConfig().getInt("arrival-effects.particles.count", 40)));
        if (count == 0 || particleName == null || particleName.isBlank()) return;
        try {
            Particle particle = Particle.valueOf(particleName.trim().toUpperCase(Locale.ROOT));
            Location at = player.getLocation().add(0, 1, 0);
            if (at.getWorld() != null) at.getWorld().spawnParticle(particle, at, count, 0.5D, 0.8D, 0.5D, 0.05D);
        } catch (RuntimeException | LinkageError ignored) {
            // Unknown particle names (they change between Minecraft versions) or particles needing extra data.
        }
    }

    /** Puts out fire, thaws the player and resets fall distance; FREEZING exists since 26.4 and is skipped before it. */
    static void clearHazards(Player player) {
        try {
            player.setFireTicks(0);
            player.setFreezeTicks(0);
            player.setFallDistance(0F);
            PotionEffectType freezing = type("FREEZING");
            if (freezing != null) player.removePotionEffect(freezing);
        } catch (RuntimeException | LinkageError ignored) {
            // The arrival itself is done; a server that refuses one of these keeps the rest.
        }
    }

    static List<Potion> parse(List<String> lines) {
        List<Potion> out = new ArrayList<>();
        for (String line : lines) {
            if (line == null || line.isBlank()) continue;
            String[] parts = line.trim().split(":");
            try {
                String name = parts[0].trim();
                int seconds = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : 5;
                int amplifier = parts.length > 2 ? Integer.parseInt(parts[2].trim()) : 0;
                if (name.isEmpty() || seconds <= 0) continue;
                out.add(new Potion(name, Math.min(3600, seconds), Math.max(0, Math.min(9, amplifier))));
            } catch (NumberFormatException ignored) {
                // Malformed lines are skipped; ConfigValidator reports them on reload.
            }
        }
        return out;
    }

    /** True when every line reads as NAME:seconds[:amplifier] with whole numbers. */
    public static boolean valid(String line) {
        if (line == null || line.isBlank()) return false;
        String[] parts = line.trim().split(":");
        if (parts.length > 3 || parts[0].isBlank()) return false;
        try {
            if (parts.length > 1 && Integer.parseInt(parts[1].trim()) <= 0) return false;
            if (parts.length > 2 && Integer.parseInt(parts[2].trim()) < 0) return false;
            return true;
        } catch (NumberFormatException malformed) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    static PotionEffectType type(String name) {
        String lower = name.trim().toLowerCase(Locale.ROOT);
        try {
            PotionEffectType byKey = PotionEffectType.getByKey(NamespacedKey.minecraft(lower));
            if (byKey != null) return byKey;
        } catch (RuntimeException | LinkageError ignored) {
        }
        try {
            return PotionEffectType.getByName(name.trim().toUpperCase(Locale.ROOT));
        } catch (RuntimeException | LinkageError ignored) {
            return null;
        }
    }
}
