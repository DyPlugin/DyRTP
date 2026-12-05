package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import dev.dyrtp.lang.MessageService;
import dev.dyrtp.platform.Scheduler;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.Map;

/**
 * A live countdown during the warmup: a title that counts down, an action bar line, a boss bar that empties and a
 * short tick sound each second. Off until warmup.countdown.enabled is true; each part has its own switch.
 * Every update runs on the player's own thread (Folia-safe); stop() removes the boss bar on that thread too.
 */
final class WarmupDisplay {
    private final DyRTP plugin;
    private final MessageService messages;
    private final Player player;
    private final int seconds;
    private final boolean title;
    private final boolean actionbar;
    private final boolean bossbarEnabled;
    private final String tickSound;
    private volatile BossBar bossBar;
    private volatile Scheduler.Task task;
    private volatile boolean stopped;
    private int remaining;

    WarmupDisplay(DyRTP plugin, MessageService messages, Player player, int seconds) {
        this.plugin = plugin;
        this.messages = messages;
        this.player = player;
        this.seconds = Math.max(1, seconds);
        this.remaining = this.seconds;
        this.title = plugin.getConfig().getBoolean("warmup.countdown.title", true);
        this.actionbar = plugin.getConfig().getBoolean("warmup.countdown.actionbar", true);
        this.bossbarEnabled = plugin.getConfig().getBoolean("warmup.countdown.bossbar", true);
        this.tickSound = plugin.getConfig().getString("warmup.countdown.tick-sound", "");
    }

    static boolean enabled(DyRTP plugin) {
        return plugin.getConfig().getBoolean("warmup.countdown.enabled", false);
    }

    void start() {
        show();
        schedule();
    }

    private void schedule() {
        if (stopped || remaining <= 1) return;
        task = plugin.scheduler().runLater(player, () -> {
            if (stopped || !player.isOnline()) return;
            remaining--;
            show();
            schedule();
        }, 20L);
    }

    private void show() {
        Map<String, String> placeholders = Map.of("{seconds}", String.valueOf(remaining));
        if (title) {
            player.sendTitle(messages.get(player, "rtp.countdown-title", placeholders),
                    messages.get(player, "rtp.countdown-subtitle", placeholders), 0, 25, 5);
        }
        if (actionbar) {
            try {
                player.spigot().sendMessage(ChatMessageType.ACTION_BAR,
                        TextComponent.fromLegacyText(messages.get(player, "rtp.countdown-actionbar", placeholders)));
            } catch (RuntimeException | LinkageError noActionBar) {
                // CraftBukkit without Spigot chat components: the other parts still show.
            }
        }
        if (bossbarEnabled) updateBossBar(messages.get(player, "rtp.countdown-bossbar", placeholders));
        playTick();
    }

    private void updateBossBar(String text) {
        try {
            BossBar bar = bossBar;
            if (bar == null) {
                bar = Bukkit.createBossBar(text, color(), style());
                if (bar == null) return;
                bar.addPlayer(player);
                bossBar = bar;
            } else {
                bar.setTitle(text);
            }
            bar.setProgress(Math.max(0D, Math.min(1D, remaining / (double) seconds)));
        } catch (RuntimeException | LinkageError unavailable) {
            bossBar = null;
        }
    }

    private void playTick() {
        if (tickSound == null || tickSound.isBlank() || !plugin.getConfig().getBoolean("feedback.sounds.enabled", false)) return;
        try {
            Sound sound = Sound.valueOf(tickSound.trim().toUpperCase(Locale.ROOT));
            float volume = (float) plugin.getConfig().getDouble("feedback.sounds.volume", 1.0D);
            player.playSound(player.getLocation(), sound, volume, 1.0F + (seconds - remaining) * 0.1F);
        } catch (RuntimeException | LinkageError ignored) {
        }
    }

    private BarColor color() {
        try {
            return BarColor.valueOf(plugin.getConfig().getString("warmup.countdown.bossbar-color", "GREEN").toUpperCase(Locale.ROOT));
        } catch (RuntimeException invalid) {
            return BarColor.GREEN;
        }
    }

    private BarStyle style() {
        try {
            return BarStyle.valueOf(plugin.getConfig().getString("warmup.countdown.bossbar-style", "SOLID").toUpperCase(Locale.ROOT));
        } catch (RuntimeException invalid) {
            return BarStyle.SOLID;
        }
    }

    /** Ends the countdown and removes the boss bar; safe to call more than once and from any thread. */
    void stop() {
        stopped = true;
        Scheduler.Task running = task;
        task = null;
        if (running != null) running.cancel();
        BossBar bar = bossBar;
        bossBar = null;
        if (bar == null) return;
        if (Scheduler.FOLIA && plugin.isEnabled()) {
            try {
                plugin.scheduler().runFor(player, bar::removeAll);
                return;
            } catch (RuntimeException schedulerUnavailable) {
                // Shutting down: remove it here.
            }
        }
        try {
            bar.removeAll();
        } catch (RuntimeException ignored) {
        }
    }

    boolean showsTitle() {
        return title;
    }
}
