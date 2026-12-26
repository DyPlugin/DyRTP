package dev.dyrtp.listener;

import dev.dyrtp.DyRTP;
import dev.dyrtp.rtp.RtpCause;
import dev.dyrtp.rtp.RtpService;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import dev.dyrtp.platform.Scheduler;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;

public class PlayerEventListener implements Listener {

    private final DyRTP plugin;
    private final RtpService rtpService;
    private final Map<UUID, AutomaticRtp> automaticTasks = new java.util.concurrent.ConcurrentHashMap<>();

    public PlayerEventListener(DyRTP plugin, RtpService rtpService) {
        this.plugin = plugin;
        this.rtpService = rtpService;
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        if (!plugin.getConfig().getBoolean("first-join-rtp.enabled", false)) {
            return;
        }
        if (event.getPlayer().hasPlayedBefore()) {
            return;
        }
        int seconds = Math.max(0, plugin.getConfig().getInt("first-join-rtp.delay-seconds", 2));
        cancelAutomatic(event.getPlayer());
        long revision = rtpService.lifecycleRevision();
        UUID world = event.getPlayer().getWorld().getUID();
        AutomaticRtp operation = new AutomaticRtp();
        automaticTasks.put(event.getPlayer().getUniqueId(), operation);
        operation.task = plugin.scheduler().runLater(event.getPlayer(), () -> {
            Player player = event.getPlayer();
            if (!automaticTasks.remove(player.getUniqueId(), operation)) return;
            if (plugin.isEnabled() && rtpService.lifecycleRevision() == revision && player.isOnline() && !player.isDead()
                    && player.getWorld().getUID().equals(world) && plugin.getConfig().getBoolean("first-join-rtp.enabled", false)) {
                rtpService.request(player, RtpCause.FIRST_JOIN);
            }
        }, seconds * 20L);
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        cancelAutomatic(event.getPlayer());
        rtpService.cancelSilently(event.getPlayer());
        if (!plugin.getConfig().getBoolean("death-rtp.enabled", false)) {
            return;
        }
        if (plugin.getConfig().getBoolean("death-rtp.skip-if-bed-or-anchor", true)
                && (event.isBedSpawn() || event.isAnchorSpawn())) {
            return;
        }
        long delay = Math.max(0L, plugin.getConfig().getLong("death-rtp.delay-ticks", 5L));
        long revision = rtpService.lifecycleRevision();
        AutomaticRtp operation = new AutomaticRtp();
        operation.respawnWorld = event.getRespawnLocation().getWorld().getUID();
        operation.awaitingRespawnTransition = !event.getPlayer().getWorld().getUID().equals(operation.respawnWorld);
        automaticTasks.put(event.getPlayer().getUniqueId(), operation);
        operation.task = plugin.scheduler().runLater(event.getPlayer(), () -> {
            Player player = event.getPlayer();
            if (!automaticTasks.remove(player.getUniqueId(), operation)) return;
            if (plugin.isEnabled() && rtpService.lifecycleRevision() == revision && player.isOnline() && !player.isDead()
                    && player.getWorld().equals(event.getRespawnLocation().getWorld())
                    && plugin.getConfig().getBoolean("death-rtp.enabled", false)) {
                rtpService.request(player, RtpCause.DEATH);
            }
        }, delay);
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        // Almost no player has a warmup running: check that before reading the configuration.
        Player player = event.getPlayer();
        if (!rtpService.hasPending(player)) {
            return;
        }
        if (!plugin.getConfig().getBoolean("warmup.cancel-on-move", true)) {
            return;
        }
        Location start = rtpService.pendingStart(player);
        Location to = event.getTo();
        if (start == null || to == null) {
            return;
        }
        if (start.getBlockX() != to.getBlockX()
                || start.getBlockY() != to.getBlockY()
                || start.getBlockZ() != to.getBlockZ()
                || !start.getWorld().equals(to.getWorld())) {
            rtpService.cancelForMove(player);
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        // Damage events fire for every entity; only players with a warmup matter.
        if (event.getEntity() instanceof Player player && rtpService.hasPending(player)
                && plugin.getConfig().getBoolean("warmup.cancel-on-damage", true)) {
            rtpService.cancelForDamage(player);
        }
    }

    /** Landing protection: no damage for a few seconds after an RTP. Almost always nobody is protected. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onLandingDamage(EntityDamageEvent event) {
        if (rtpService.landing().isEmpty() || !(event.getEntity() instanceof Player player)) return;
        if (rtpService.landing().isProtected(player.getUniqueId())) event.setCancelled(true);
    }

    /** A protected player who attacks something loses the protection when landing-protection.end-on-attack is on. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLandingAttack(EntityDamageByEntityEvent event) {
        if (rtpService.landing().isEmpty()) return;
        Player attacker = event.getDamager() instanceof Player player ? player
                : event.getDamager() instanceof org.bukkit.entity.Projectile projectile
                        && projectile.getShooter() instanceof Player shooter ? shooter : null;
        if (attacker == null || attacker.equals(event.getEntity()) || !rtpService.landing().endOnAttack()) return;
        if (rtpService.landing().end(attacker.getUniqueId())) plugin.getMessages().send(attacker, "rtp.landing-protection-lost");
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        cancelAutomatic(event.getPlayer());
        rtpService.forgetPlayer(event.getPlayer());
        rtpService.groups().leave(event.getPlayer().getUniqueId());
        rtpService.cancelSilently(event.getPlayer());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        cancelAutomatic(event.getEntity());
        rtpService.cancelSilently(event.getEntity());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        if (!rtpService.isTeleporting(event.getPlayer())) {
            AutomaticRtp operation = automaticTasks.get(event.getPlayer().getUniqueId());
            if (operation != null && operation.awaitingRespawnTransition
                    && event.getPlayer().getWorld().getUID().equals(operation.respawnWorld)) {
                operation.awaitingRespawnTransition = false;
            } else {
                cancelAutomatic(event.getPlayer());
            }
            rtpService.cancelSilently(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (!rtpService.validateTeleport(event.getPlayer(), event.getTo())) event.setCancelled(true);
        else if (!rtpService.isTeleporting(event.getPlayer())) {
            cancelAutomatic(event.getPlayer());
            rtpService.cancelSilently(event.getPlayer());
        }
    }

    /** Ready spots, remembered chunks and return points of an unloaded world are dropped. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onWorldUnload(org.bukkit.event.world.WorldUnloadEvent event) {
        rtpService.forgetWorld(event.getWorld());
    }

    private void cancelAutomatic(Player player) {
        AutomaticRtp operation = automaticTasks.remove(player.getUniqueId());
        if (operation != null && operation.task != null) operation.task.cancel();
    }

    private static final class AutomaticRtp {
        private Scheduler.Task task;
        private UUID respawnWorld;
        private boolean awaitingRespawnTransition;
    }
}
