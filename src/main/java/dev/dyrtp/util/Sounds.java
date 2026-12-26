package dev.dyrtp.util;

import org.bukkit.Sound;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Plays a sound by its configured name. Bukkit's Sound is an enum up to 1.21.2 and an interface with constants after it,
 * so the constant is looked up as a field, which both have. A Minecraft id such as block.note_block.pling also works.
 */
public final class Sounds {
    private static final Map<String, Optional<Sound>> KNOWN = new ConcurrentHashMap<>();

    private Sounds() {
    }

    /** Unknown and empty names play nothing. */
    public static void play(Player player, String name, float volume, float pitch) {
        if (name == null || name.isBlank()) return;
        String text = name.trim();
        try {
            if (text.indexOf('.') >= 0 || text.indexOf(':') >= 0) {
                player.playSound(player.getLocation(), text.toLowerCase(Locale.ROOT), volume, pitch);
                return;
            }
            Sound sound = find(text.toUpperCase(Locale.ROOT));
            if (sound != null) player.playSound(player.getLocation(), sound, volume, pitch);
        } catch (RuntimeException | LinkageError ignored) {
            // A sound is never a reason to stop a teleport.
        }
    }

    static Sound find(String constant) {
        return KNOWN.computeIfAbsent(constant, name -> {
            try {
                return Optional.ofNullable((Sound) Sound.class.getField(name).get(null));
            } catch (ReflectiveOperationException | ClassCastException | LinkageError unknown) {
                return Optional.empty();
            }
        }).orElse(null);
    }
}
