package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import dev.dyrtp.api.event.DyRtpFailEvent;
import dev.dyrtp.api.event.DyRtpPostTeleportEvent;
import dev.dyrtp.api.event.DyRtpPreTeleportEvent;
import dev.dyrtp.api.event.DyRtpRequestEvent;
import dev.dyrtp.cooldown.CooldownService;
import dev.dyrtp.economy.EconomyService;
import dev.dyrtp.lang.Language;
import dev.dyrtp.lang.MessageService;
import dev.dyrtp.protection.ProtectionService;
import net.md_5.bungee.api.ChatMessageType;
import net.md_5.bungee.api.chat.ClickEvent;
import net.md_5.bungee.api.chat.TextComponent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import dev.dyrtp.platform.Scheduler;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

public class RtpService {

    private final DyRTP plugin;
    private final MessageService messages;
    private final EconomyService economy;
    private final CooldownService cooldownService;
    private final dev.dyrtp.rank.RankRules ranks;
    private final LocationFinder locationFinder;
    private final LocationQueue queue;
    private final GroupService groups;
    private final Map<UUID, PendingTeleport> pending = new ConcurrentHashMap<>();
    private final Map<UUID, PendingConfirmation> confirmations = new ConcurrentHashMap<>();
    private final Map<UUID, Request> active = new ConcurrentHashMap<>();
    private final Map<UUID, Request> teleporting = new ConcurrentHashMap<>();
    /** The near/far preset of a paid request waiting for confirmation. */
    private final Map<UUID, DistancePreset> confirmationPresets = new ConcurrentHashMap<>();
    /** Where each player stood before their last RTP, for /rtp back. */
    private final Map<UUID, ReturnPoint> returns = new ConcurrentHashMap<>();
    /** When each player last used /rtp back, for back.cooldown-seconds. */
    private final Map<UUID, Long> lastBack = new ConcurrentHashMap<>();
    // Bukkit tickets belong to a plugin, so simultaneous warmups sharing a chunk
    // must release the ticket only when the last request finishes.
    private final Map<DestinationChunk, Integer> warmupChunks = new HashMap<>();
    /** Read from entity threads on Folia (automatic RTP callbacks), changed on reload. */
    private volatile long lifecycleRevision;
    private final LandingProtection landing;
    private final DailyLimit daily;
    /** The "you can RTP again" reminder waiting for each player, for cooldown.notify-when-ready. */
    private final Map<UUID, Scheduler.Task> readyReminders = new ConcurrentHashMap<>();

    public RtpService(DyRTP plugin, MessageService messages, EconomyService economy, ProtectionService protection) {
        this.plugin = plugin;
        this.messages = messages;
        this.economy = economy;
        this.cooldownService = new CooldownService(plugin);
        this.ranks = new dev.dyrtp.rank.RankRules(plugin);
        this.locationFinder = new LocationFinder(plugin, protection);
        this.queue = new LocationQueue(plugin, locationFinder);
        this.groups = new GroupService(plugin);
        this.landing = new LandingProtection(plugin);
        this.daily = new DailyLimit(plugin, ranks);
    }

    public LandingProtection landing() {
        return landing;
    }

    public DailyLimit daily() {
        return daily;
    }

    /** Chunks remembered as unsafe terrain, for /dyrtp admin status; null when unknown. */
    public UnsafeChunkMemory searchMemory() {
        return locationFinder.memory();
    }

    /** Nearest and farthest distance /rtp would search for this player, or null when RTP is not allowed here. */
    public int[] distanceRange(Player player) {
        World world = destinationWorld(player);
        if (world == null) return null;
        WorldProfile profile = WorldProfile.load(plugin, world).withMaxRadius(ranks.maxRadius(player));
        return new int[]{profile.minRadius(), profile.maxRadius()};
    }

    public LocationQueue queue() {
        return queue;
    }

    public GroupService groups() {
        return groups;
    }

    public void reload() {
        cancelAll();
        queue.clear();
        groups.clear();
        locationFinder.clearMemory();
        queue.start();
    }

    /**
     * A world was unloaded: its ready spots, remembered chunks and /rtp back points hold a world object that is gone.
     * A world loaded again under the same id may also have new terrain.
     */
    public void forgetWorld(World world) {
        queue.forget(world);
        locationFinder.forget(world);
        returns.values().removeIf(point -> {
            World at = worldOf(point.location());
            return at == null || at.equals(world);
        });
    }

    /** The world of a stored location, or null once it is unloaded; Bukkit's own getter throws then. */
    private static World worldOf(Location location) {
        try {
            return location.getWorld();
        } catch (IllegalArgumentException unloaded) {
            return null;
        }
    }

    public void request(Player player, RtpCause cause) {
        request(player, cause, null, null, null);
    }

    /** Like request(player, cause), but only places in the given biome qualify; null means any biome. */
    public void request(Player player, RtpCause cause, String biome) {
        request(player, cause, null, biome, null);
    }

    /** RTP into a chosen world (/rtp world, an RTP sign or portal); null keeps the usual destination world. */
    public void request(Player player, RtpCause cause, String biome, World chosen) {
        request(player, cause, null, biome, chosen, null);
    }

    /** /rtp near or /rtp far: the search keeps between the preset's two distances. */
    public void request(Player player, RtpCause cause, DistancePreset preset) {
        request(player, cause, null, null, null, preset);
    }

    private void request(Player player, RtpCause cause, PendingConfirmation confirmed, String biome, World chosen) {
        request(player, cause, confirmed, biome, chosen, null);
    }

    private void request(Player player, RtpCause cause, PendingConfirmation confirmed, String biome, World chosen, DistancePreset preset) {
        if (confirmed != null) {
            biome = confirmed.biome();
            chosen = confirmed.chosenWorld() ? Bukkit.getWorld(confirmed.world()) : null;
            if (confirmed.chosenWorld() && chosen == null) {
                sendRtp(player, "rtp.world-disabled");
                return;
            }
        }
        if (!player.isOnline() || player.isDead() || !plugin.isEnabled()) return;
        if (cause == RtpCause.COMMAND && !player.hasPermission("dyrtp.use")) {
            messages.send(player, "general.no-permission");
            return;
        }
        if (!plugin.getConfig().getBoolean("rtp.enabled", true)) {
            sendRtp(player, "rtp.disabled");
            return;
        }
        UUID uuid = player.getUniqueId();
        confirmations.computeIfPresent(uuid, (id, value) -> value.expired() ? null : value);
        if (pending.containsKey(uuid) || confirmations.containsKey(uuid) || active.containsKey(uuid) || teleporting.containsKey(uuid)) {
            sendRtp(player, "rtp.already-running");
            return;
        }

        World world = chosen != null ? chosen : targetWorld(player, cause);
        if (world == null) {
            sendRtp(player, "rtp.world-disabled");
            return;
        }

        DyRtpRequestEvent requestEvent = new DyRtpRequestEvent(player, cause, world);
        Bukkit.getPluginManager().callEvent(requestEvent);
        if (requestEvent.isCancelled()) {
            sendRtp(player, "rtp.cancelled-by-plugin");
            return;
        }
        world = requestEvent.getWorld();
        if (world == null || dev.dyrtp.util.ConfigCache.stringSet(plugin.getConfig(), "rtp.disabled-worlds").contains(world.getName())) {
            sendRtp(player, "rtp.world-disabled");
            return;
        }

        if (!cause.ignoreCooldown(plugin)) {
            long remaining = cooldownService.remainingSeconds(player, world);
            if (remaining > 0L) {
                sendRtp(player, "rtp.cooldown", Map.of("{time}", formatTime(player, remaining)));
                return;
            }
        }
        if (DailyLimit.counts(cause) && daily.applies(player) && daily.remaining(player) <= 0) {
            sendRtp(player, "rtp.daily-limit", Map.of("{limit}", String.valueOf(daily.limit(player)),
                    "{time}", formatTime(player, daily.secondsUntilReset())));
            return;
        }

        double quotedCost = costApplies(player, cause, world) ? economy.cost(player, world) : 0;
        if (confirmed != null && (!confirmed.world().equals(world.getUID())
                || !confirmed.sourceWorld().equals(player.getWorld().getUID())
                || Double.compare(confirmed.cost(), quotedCost) != 0)) {
            sendRtp(player, "rtp.confirmation-changed");
            return;
        }
        if (quotedCost > 0) {
            if (!economy.available()) {
                sendRtp(player, "rtp.economy-missing");
                return;
            }
            try {
                if (!economy.has(player, quotedCost)) {
                    sendRtp(player, "rtp.not-enough-money", Map.of("{cost}", economy.format(quotedCost)));
                    return;
                }
            } catch (IllegalStateException providerFailure) {
                sendRtp(player, "rtp.economy-failed");
                return;
            }
            if (confirmed == null && plugin.getConfig().getBoolean("economy.confirmation.enabled", true)) {
                askConfirmation(player, cause, world, quotedCost, biome, chosen != null);
                if (preset != null) confirmationPresets.put(player.getUniqueId(), preset);
                else confirmationPresets.remove(player.getUniqueId());
                return;
            }
        }

        searchAndTeleport(player, world, cause, quotedCost, biome, preset);
    }

    public void confirm(Player player) {
        confirm(player, null);
    }

    public void confirm(Player player, String token) {
        PendingConfirmation confirmation = confirmations.get(player.getUniqueId());
        if (confirmation != null && token != null && !confirmation.token().equals(token)) {
            sendRtp(player, "rtp.no-confirmation");
            return;
        }
        if (confirmation != null) confirmations.remove(player.getUniqueId(), confirmation);
        if (confirmation == null || confirmation.expired()) {
            sendRtp(player, "rtp.no-confirmation");
            return;
        }
        DistancePreset preset = confirmationPresets.remove(player.getUniqueId());
        sendRtp(player, "rtp.confirmed");
        request(player, confirmation.cause(), confirmation, confirmation.biome(), null, preset);
    }

    public void reject(Player player) {
        reject(player, null);
    }

    public void reject(Player player, String token) {
        PendingConfirmation confirmation = confirmations.get(player.getUniqueId());
        if (confirmation != null && token != null && !confirmation.token().equals(token)) {
            sendRtp(player, "rtp.no-confirmation");
            return;
        }
        if (confirmation != null) confirmations.remove(player.getUniqueId(), confirmation);
        if (confirmation == null) {
            sendRtp(player, "rtp.no-confirmation");
            return;
        }
        sendRtp(player, "rtp.rejected");
    }

    public boolean hasPending(Player player) {
        return pending.containsKey(player.getUniqueId());
    }

    public void cancelForMove(Player player) {
        cancel(player, "rtp.cancel-move");
    }

    public void cancelForDamage(Player player) {
        cancel(player, "rtp.cancel-damage");
    }

    public void cancel(Player player, String messagePath) {
        if (!active.containsKey(player.getUniqueId())) return;
        cancelSilently(player);
        playSound(player, "feedback.sounds.cancel");
        sendRtp(player, messagePath);
    }

    public void cancelSilently(Player player) {
        PendingTeleport pendingTeleport = pending.remove(player.getUniqueId());
        if (pendingTeleport != null) {
            pendingTeleport.task.cancel();
        }
        Request request = active.remove(player.getUniqueId());
        if (request != null) {
            if (request.search != null) request.search.cancel(false);
            stopDisplay(request);
            clearBlindnessSafely(request);
            refund(request);
            releaseDestination(request);
        }
        confirmations.remove(player.getUniqueId());
    }

    public void cancelAll() {
        lifecycleRevision++;
        for (Request request : java.util.List.copyOf(active.values())) cancelSilently(request.player);
        pending.clear();
        confirmations.clear();
        confirmationPresets.clear();
        active.clear();
    }

    public long lifecycleRevision() { return lifecycleRevision; }

    public Location pendingStart(Player player) {
        PendingTeleport pendingTeleport = pending.get(player.getUniqueId());
        return pendingTeleport != null ? pendingTeleport.start : null;
    }

    private boolean warmupEnabled(Player player, RtpCause cause, World world) {
        if (cause == RtpCause.PORTAL && plugin.getConfig().getBoolean("portals.skip-warmup", true)) return false;
        return !cause.ignoreCooldown(plugin)
                && plugin.getConfig().getBoolean("warmup.enabled", false)
                && !player.hasPermission("dyrtp.bypass.warmup")
                && ranks.warmupSeconds(player, world) > 0;
    }

    private void startWarmup(Request request, Location location, int attempts, World world, RtpCause cause) {
        // Folia: tickets belong to the destination region; there the final check loads the chunk instead.
        if (!Scheduler.FOLIA) {
            DestinationChunk chunk = new DestinationChunk(location.getWorld(), location.getBlockX() >> 4, location.getBlockZ() >> 4);
            if (!warmupChunks.containsKey(chunk)) chunk.world().addPluginChunkTicket(chunk.x(), chunk.z(), plugin);
            warmupChunks.merge(chunk, 1, Integer::sum);
            request.destinationChunk = chunk;
        }
        Player player = request.player;
        int seconds = Math.max(1, ranks.warmupSeconds(player, world));
        sendRtp(player, "rtp.warmup", Map.of("{seconds}", String.valueOf(seconds)));
        WarmupDisplay display = WarmupDisplay.enabled(plugin) ? new WarmupDisplay(plugin, messages, player, seconds) : null;
        if (display == null || !display.showsTitle()) showTitle(player, "rtp.warmup-title-v2", "rtp.warmup-subtitle-v2", Map.of());
        playSound(player, "feedback.sounds.warmup");
        if (display != null) {
            request.display = display;
            display.start();
        }

        if (plugin.getConfig().getBoolean("feedback.effects.blindness.enabled", false)
                && !player.hasPotionEffect(PotionEffectType.BLINDNESS)) {
            int duration = seconds * 20 + 40;
            int amplifier = Math.max(0, plugin.getConfig().getInt("feedback.effects.blindness.amplifier", 0));
            PotionEffect effect = new PotionEffect(PotionEffectType.BLINDNESS, duration, amplifier, false, false, false);
            if (player.addPotionEffect(effect)) {
                request.blindness = effect;
                request.blindnessAppliedAt = player.getTicksLived();
            }
        }

        Scheduler.Task task = plugin.scheduler().runLater(player, () -> {
            if (!current(request)) return;
            pending.remove(player.getUniqueId());
            request.waited = true;
            stopDisplay(request);
            clearBlindness(request);
            finishTeleport(request, location, attempts, world, cause);
        }, seconds * 20L);

        pending.put(player.getUniqueId(), new PendingTeleport(task, player.getLocation()));
    }

    private void searchAndTeleport(Player player, World world, RtpCause cause, double cost, String biome, DistancePreset preset) {
        if (!player.isOnline()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        Request request = new Request(player, cause, cost, plugin.getConfig().getBoolean("economy.charge-on-success-only", true));
        if (active.putIfAbsent(uuid, request) != null) {
            sendRtp(player, "rtp.already-running");
            return;
        }
        sendRtp(player, "rtp.searching-safe");
        sendActionbar(player, messages.get(player, "rtp.searching-safe"));

        request.biome = biome;
        request.preset = preset;
        if (preset != null) {
            // Near and far keep to their own distances; ready spots and rank distances do not apply.
            request.search = locationFinder.findBetween(world, request.origin, preset.minRadius(), preset.maxRadius());
            awaitSearch(request, world, cause);
            return;
        }
        int rankRadius = ranks.maxRadius(player);
        Location queued = biome == null && rankRadius == 0 ? queue.take(world, request.origin) : null;
        if (queued != null) {
            request.fromQueue = true;
            request.search = locationFinder.ready(queued);
        } else {
            request.search = locationFinder.find(world, request.origin, biome, rankRadius);
        }
        if (biome == null && rankRadius == 0) {
            // Ready spots are found after this search, on the next tick: they never load chunks while the player waits.
            request.search.whenComplete((result, error) -> {
                if (plugin.isEnabled()) plugin.scheduler().runGlobal(() -> queue.refill(world));
            });
        }
        awaitSearch(request, world, cause);
    }

    /** A queued spot that turned unsafe is not a failure yet: a normal search runs instead. */
    private boolean retryLive(Request request, World world, RtpCause cause) {
        if (!request.fromQueue || !current(request)) return false;
        request.fromQueue = false;
        request.search = request.preset != null
                ? locationFinder.findBetween(world, request.origin, request.preset.minRadius(), request.preset.maxRadius())
                : locationFinder.find(world, request.origin, request.biome, ranks.maxRadius(request.player));
        awaitSearch(request, world, cause);
        return true;
    }

    private void awaitSearch(Request request, World world, RtpCause cause) {
        Player player = request.player;
        request.search.whenComplete((result, error) -> plugin.scheduler().runFor(player, () -> {
            if (!current(request)) return;
            if (!player.isOnline() || player.isDead() || !player.getWorld().equals(request.origin.getWorld())) {
                cancelSilently(player);
                return;
            }
            if (result != null && result.busy()) {
                // Too many searches at once is not a failed search: say so instead of "no safe place after 0 attempts".
                cancelSilently(player);
                sendRtp(player, "rtp.busy");
                playSound(player, "feedback.sounds.failed");
                return;
            }
            if (error != null || result == null || result.location() == null) {
                if (retryLive(request, world, cause)) return;
                fail(request, result != null ? result.attempts() : 0);
                return;
            }
            // A replacement for a ready spot that turned unsafe during the warmup needs no second warmup.
            if (!request.waited && warmupEnabled(player, cause, world)) {
                try {
                    startWarmup(request, result.location(), result.attempts(), world, cause);
                } catch (RuntimeException warmupFailure) {
                    plugin.getLogger().warning("RTP warmup could not retain its destination: " + warmupFailure.getMessage());
                    fail(request, result.attempts());
                }
            } else {
                finishTeleport(request, result.location(), result.attempts(), world, cause);
            }
        }));
    }

    private void finishTeleport(Request request, Location location, int attempts, World world, RtpCause cause) {
        Player player = request.player;
        if (!current(request)) return;
        if (!player.isOnline() || player.isDead() || !player.getWorld().equals(request.origin.getWorld())
                || (cause == RtpCause.COMMAND && !player.hasPermission("dyrtp.use"))) {
            cancelSilently(player);
            return;
        }
        DyRtpPreTeleportEvent preTeleportEvent = new DyRtpPreTeleportEvent(player, cause, location);
        Bukkit.getPluginManager().callEvent(preTeleportEvent);
        if (preTeleportEvent.isCancelled() || preTeleportEvent.getLocation() == null) {
            cancelSilently(player);
            sendRtp(player, "rtp.cancelled-by-plugin");
            return;
        }
        Location target = preTeleportEvent.getLocation().clone();
        if (!current(request)) return;
        // Public event handlers may change permission, session or world state.
        if (!eligible(request)) {
            cancelSilently(player);
            return;
        }
        if (Scheduler.FOLIA) {
            // The destination belongs to another region: load it again (no ticket is kept on Folia during the warmup),
            // check it there, then continue on the player's thread.
            locationFinder.checkLoaded(target, request.origin)
                    .whenComplete((safe, failure) -> plugin.scheduler().runFor(player, () -> {
                        if (!current(request)) return;
                        if (failure != null || !Boolean.TRUE.equals(safe) || !eligible(request)) {
                            if (eligible(request) && retryLive(request, world, cause)) return;
                            fail(request, attempts);
                            return;
                        }
                        payAndTeleport(request, target, attempts, world, cause);
                    }));
            return;
        }
        if (!locationFinder.isSafeNow(target, request.origin)) {
            if (retryLive(request, world, cause)) return;
            fail(request, attempts);
            return;
        }
        payAndTeleport(request, target, attempts, world, cause);
    }

    private void payAndTeleport(Request request, Location target, int attempts, World world, RtpCause cause) {
        Player player = request.player;
        double currentCost = costApplies(player, cause, world) ? economy.cost(player, world) : 0;
        if (Double.compare(currentCost, request.cost) != 0) {
            cancelSilently(player);
            sendRtp(player, "rtp.confirmation-changed");
            return;
        }
        if (request.cost > 0) {
            request.withdrawal = economy.withdraw(player, request.cost);
            if (request.withdrawal == null) {
                cancelSilently(player);
                sendRtp(player, "rtp.economy-failed");
                return;
            }
        }
        if (!current(request)) {
            refund(request);
            return;
        }

        target.setYaw(player.getLocation().getYaw());
        target.setPitch(player.getLocation().getPitch());
        teleporting.put(player.getUniqueId(), request);
        if (Scheduler.FOLIA) {
            plugin.scheduler().teleport(player, target).whenComplete((done, failure) -> plugin.scheduler().runFor(player, () -> {
                teleporting.remove(player.getUniqueId(), request);
                if (failure != null) plugin.getLogger().warning("RTP teleport failed: " + failure.getMessage());
                completeTeleport(request, failure == null && Boolean.TRUE.equals(done), attempts, world, cause);
            }));
            return;
        }
        boolean success;
        Listener finalGuard = new Listener() { };
        try {
            // Register last among HIGHEST handlers for this synchronous operation.
            // This sees destinations redirected by already registered plugins.
            Bukkit.getPluginManager().registerEvent(PlayerTeleportEvent.class, finalGuard, EventPriority.HIGHEST,
                    (listener, event) -> {
                        PlayerTeleportEvent teleportEvent = (PlayerTeleportEvent) event;
                        if (teleportEvent.getPlayer().getUniqueId().equals(player.getUniqueId())
                                && !validateTeleport(player, teleportEvent.getTo())) teleportEvent.setCancelled(true);
                    }, plugin, true);
            // The search loaded the target chunk. Keep the teleport and event dispatch
            // on the main thread so a cancelled request cannot later teleport asynchronously.
            success = player.teleport(target);
        } catch (RuntimeException exception) {
            plugin.getLogger().warning("RTP teleport failed: " + exception.getMessage());
            success = false;
        } finally {
            HandlerList.unregisterAll(finalGuard);
            teleporting.remove(player.getUniqueId(), request);
        }
        completeTeleport(request, success, attempts, world, cause);
    }

    private void completeTeleport(Request request, boolean success, int attempts, World world, RtpCause cause) {
        Player player = request.player;
        Location target;
        if (!current(request)) return;
            try {
                if (!success || !player.isOnline()) {
                    fail(request, attempts);
                    return;
                }
                request.withdrawal = null; // Completed payment must never be refunded by later cleanup.
                target = player.getLocation().clone();
                locationFinder.remember(target);
                if (!cause.ignoreCooldown(plugin)) {
                    World cooldownWorld = target.getWorld() != null ? target.getWorld() : world;
                    cooldownService.start(player, cooldownWorld);
                    scheduleReadyReminder(player, cooldownWorld);
                }
                if (DailyLimit.counts(cause)) daily.count(player);
                if (cause == RtpCause.FIRST_JOIN && plugin.getConfig().getBoolean("first-join-rtp.set-as-respawn", false)) {
                    player.setBedSpawnLocation(target, true);
                }

                Map<String, String> placeholders = coordinatePlaceholders(target, attempts);
                if (request.cost > 0) {
                    sendRtp(player, "rtp.fee-charged", Map.of("{cost}", economy.format(request.cost)));
                }
                sendRtp(player, "rtp.success-location-v2", placeholders);
                showTitle(player, "rtp.success-title", "rtp.success-subtitle-v2", placeholders);
                sendActionbar(player, messages.get(player, "rtp.success-location-v2", placeholders));
                playSound(player, "feedback.sounds.success");
                int protectedSeconds = landing.protect(player);
                if (protectedSeconds > 0) sendRtp(player, "rtp.landing-protected", Map.of("{seconds}", String.valueOf(protectedSeconds)));
                ArrivalEffects.apply(plugin, player);
                Bukkit.getPluginManager().callEvent(new DyRtpPostTeleportEvent(player, cause, target));
                if (cause == RtpCause.COMMAND) teleportGroup(request, target, world);
                sethomeHint(player);
                afterTeleport(request, target);
            } finally {
                active.remove(player.getUniqueId(), request);
                releaseDestination(request);
            }
    }

    /**
     * Brings the leader's group along: members who accepted, are online, in the leader's starting world and within
     * group.max-distance of where the leader stood. Each member is checked and moved on their own thread.
     */
    private void teleportGroup(Request request, Location target, World world) {
        Player leader = request.player;
        java.util.List<UUID> members = groups.members(leader.getUniqueId());
        if (members.isEmpty() || !groups.enabled()) return;
        groups.used(leader.getUniqueId());
        double maxDistance = Math.max(1, plugin.getConfig().getDouble("group.max-distance", 32));
        Location origin = request.origin.clone();
        // The leader hears how many members really arrived, once every member was handled on their own thread.
        java.util.concurrent.atomic.AtomicInteger left = new java.util.concurrent.atomic.AtomicInteger(members.size());
        java.util.concurrent.atomic.AtomicInteger arrived = new java.util.concurrent.atomic.AtomicInteger();
        Runnable handled = () -> {
            if (left.decrementAndGet() != 0 || arrived.get() == 0) return;
            plugin.scheduler().runFor(leader, () -> {
                if (leader.isOnline()) sendRtp(leader, "rtp.group-brought", Map.of("{count}", String.valueOf(arrived.get())));
            });
        };
        for (UUID id : members) {
            Player member = Bukkit.getPlayer(id);
            if (member == null) {
                handled.run();
                continue;
            }
            plugin.scheduler().runFor(member, () -> {
                if (!member.isOnline() || member.isDead() || active.containsKey(id) || teleporting.containsKey(id)) {
                    handled.run();
                    return;
                }
                Location at = member.getLocation();
                if (!origin.getWorld().equals(at.getWorld()) || at.distanceSquared(origin) > maxDistance * maxDistance) {
                    sendRtp(member, "rtp.group-too-far", Map.of("{leader}", leader.getName()));
                    handled.run();
                    return;
                }
                Location spot = target.clone();
                spot.setYaw(at.getYaw());
                spot.setPitch(at.getPitch());
                plugin.scheduler().teleport(member, spot).whenComplete((done, failure) -> plugin.scheduler().runFor(member, () -> {
                    if (failure == null && Boolean.TRUE.equals(done)) {
                        if (plugin.getConfig().getBoolean("group.member-cooldown", true)) cooldownService.start(member, world);
                        sendRtp(member, "rtp.group-arrived", Map.of("{leader}", leader.getName()));
                        playSound(member, "feedback.sounds.success");
                        arrived.incrementAndGet();
                    }
                    handled.run();
                }));
            });
        }
    }

    /** With cooldown.notify-when-ready, tells the player when the cooldown that just started is over. */
    private void scheduleReadyReminder(Player player, World world) {
        UUID id = player.getUniqueId();
        Scheduler.Task previous = readyReminders.remove(id);
        if (previous != null) previous.cancel();
        if (!plugin.getConfig().getBoolean("cooldown.notify-when-ready", false)) return;
        long seconds = cooldownService.remainingSeconds(player, world);
        if (seconds <= 0) return;
        remindLater(player, world, seconds);
    }

    private void remindLater(Player player, World world, long seconds) {
        UUID id = player.getUniqueId();
        Scheduler.Task[] own = new Scheduler.Task[1];
        own[0] = plugin.scheduler().runLater(player, () -> {
            if (!readyReminders.remove(id, own[0]) || !player.isOnline() || !plugin.isEnabled()) return;
            long left = cooldownService.remainingSeconds(player, world);
            if (left > 0) {
                remindLater(player, world, left);
                return;
            }
            sendRtp(player, "rtp.cooldown-ready");
            playSound(player, "feedback.sounds.ready");
        }, Math.min(Integer.MAX_VALUE, seconds * 20L + 2L));
        if (own[0] != null) readyReminders.put(id, own[0]);
    }

    /** True while a cooldown reminder is waiting for the player, for tests. */
    boolean hasReadyReminder(Player player) {
        return readyReminders.containsKey(player.getUniqueId());
    }

    /** Statistics, the /rtp back point and the configured after-teleport commands of a successful RTP. */
    private void afterTeleport(Request request, Location target) {
        Player player = request.player;
        boolean counting = plugin.getConfig().getBoolean("stats.enabled", false)
                || plugin.getConfig().getBoolean("after-teleport-commands.first-rtp-only", false);
        boolean first = false;
        if (counting && plugin.getPlayerDataStore() != null) {
            first = plugin.getPlayerDataStore().addRtp(player.getUniqueId()) == 1;
        }
        if (backEnabled() && (request.cause == RtpCause.COMMAND || request.cause == RtpCause.PORTAL)) {
            int expire = Math.max(0, plugin.getConfig().getInt("back.expire-seconds", 120));
            returns.put(player.getUniqueId(), new ReturnPoint(request.origin.clone(),
                    expire == 0 ? Long.MAX_VALUE : System.currentTimeMillis() + expire * 1000L));
        }
        AfterTeleportCommands.run(plugin, player, target, first);
    }

    private boolean backEnabled() {
        return plugin.getConfig().getBoolean("back.enabled", false);
    }

    /** The outcome of /rtp back. */
    public enum BackResult { DISABLED, NONE, BUSY, COOLDOWN, STARTED }

    /**
     * Sends the player back to where they stood before their last RTP, once. The point is kept for back.expire-seconds;
     * back.cooldown-seconds spaces out uses. The result of the teleport itself is reported with back.returned or back.failed.
     */
    public BackResult back(Player player) {
        if (!backEnabled()) return BackResult.DISABLED;
        UUID uuid = player.getUniqueId();
        if (active.containsKey(uuid) || teleporting.containsKey(uuid) || pending.containsKey(uuid)) return BackResult.BUSY;
        ReturnPoint point = returns.get(uuid);
        if (point == null || point.expiresAt() < System.currentTimeMillis() || worldOf(point.location()) == null) {
            returns.remove(uuid);
            return BackResult.NONE;
        }
        if (backCooldown(player) > 0) return BackResult.COOLDOWN;
        returns.remove(uuid, point);
        lastBack.put(uuid, System.currentTimeMillis());
        Location destination = point.location().clone();
        destination.setYaw(player.getLocation().getYaw());
        destination.setPitch(player.getLocation().getPitch());
        plugin.scheduler().teleport(player, destination).whenComplete((done, failure) -> plugin.scheduler().runFor(player, () -> {
            if (!player.isOnline()) return;
            if (failure == null && Boolean.TRUE.equals(done)) {
                sendRtp(player, "back.returned");
                playSound(player, "feedback.sounds.success");
            } else {
                // A cancelled or failed teleport keeps the point for another try.
                returns.putIfAbsent(uuid, point);
                lastBack.remove(uuid);
                sendRtp(player, "back.failed");
            }
        }));
        return BackResult.STARTED;
    }

    /** Seconds until /rtp back may be used again; 0 when ready. */
    public long backCooldown(Player player) {
        int seconds = Math.max(0, plugin.getConfig().getInt("back.cooldown-seconds", 0));
        Long last = lastBack.get(player.getUniqueId());
        if (seconds == 0 || last == null || player.hasPermission("dyrtp.bypass.cooldown")) return 0L;
        long remaining = last + seconds * 1000L - System.currentTimeMillis();
        return Math.max(0L, (remaining + 999L) / 1000L);
    }

    /** True while the player has a place to return to with /rtp back. */
    public boolean hasReturnPoint(Player player) {
        ReturnPoint point = returns.get(player.getUniqueId());
        return point != null && point.expiresAt() >= System.currentTimeMillis() && worldOf(point.location()) != null;
    }

    /** Drops per-player memory that only matters while the player is online. */
    public void forgetPlayer(Player player) {
        Scheduler.Task reminder = readyReminders.remove(player.getUniqueId());
        if (reminder != null) reminder.cancel();
        landing.end(player.getUniqueId());
        returns.remove(player.getUniqueId());
        lastBack.remove(player.getUniqueId());
        confirmationPresets.remove(player.getUniqueId());
    }

    /** One search in a world for /dyrtp admin test; it teleports nobody and uses no ready spot. */
    public CompletableFuture<LocationFinder.SearchResult> testSearch(World world) {
        return locationFinder.find(world, null);
    }

    /** With DyHomes installed, offers a click that prepares /sethome after a successful RTP. */
    private void sethomeHint(Player player) {
        if (!plugin.getConfig().getBoolean("integrations.dyhomes.sethome-hint", true)) return;
        org.bukkit.plugin.Plugin dyHomes = Bukkit.getPluginManager().getPlugin("DyHomes");
        if (dyHomes == null || !dyHomes.isEnabled() || !player.hasPermission("dyhomes.sethome")) return;
        TextComponent hint = new TextComponent(TextComponent.fromLegacyText(messages.get(player, "rtp.sethome-hint")));
        hint.setClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, messages.get(player, "rtp.sethome-command") + " "));
        try {
            player.spigot().sendMessage(hint);
        } catch (UnsupportedOperationException noChatComponents) {
            // CraftBukkit without Spigot: the hint is optional.
        }
    }

    /** Checks the final destination supplied by other teleport listeners. */
    public boolean validateTeleport(Player player, Location target) {
        Request request = teleporting.get(player.getUniqueId());
        if (request == null) return true;
        // Folia: the destination was checked on its own region just before; it cannot be read from this thread.
        if (Scheduler.FOLIA) return current(request) && eligible(request) && target != null;
        return current(request) && eligible(request) && target != null && locationFinder.isSafeNow(target, request.origin);
    }

    /** Seconds until the player may use /rtp again in the world they would be sent to; 0 when ready. */
    public long cooldownRemaining(Player player) {
        World world = resolveWorld(player.getWorld());
        return world == null ? 0L : cooldownService.remainingSeconds(player, world);
    }

    /** What /rtp would cost this player right now; 0 when it is free for them. */
    public double price(Player player) {
        World world = destinationWorld(player);
        return costApplies(player, RtpCause.COMMAND, world) ? economy.cost(player, world) : 0D;
    }

    public String formatCooldown(Player player, long seconds) {
        return formatTime(player, seconds);
    }

    /** The world /rtp would search in from the player's current world, or null when RTP is not allowed there. */
    public World destinationWorld(Player player) {
        World world = resolveWorld(player.getWorld());
        return world == null || dev.dyrtp.util.ConfigCache.stringSet(plugin.getConfig(), "rtp.disabled-worlds").contains(world.getName()) ? null : world;
    }

    /** True only while the teleport itself runs. */
    public boolean isTeleporting(Player player) {
        return teleporting.containsKey(player.getUniqueId());
    }

    /** True from the start of the search until the teleport is over, warmup included. */
    public boolean isRunning(Player player) {
        return active.containsKey(player.getUniqueId()) || teleporting.containsKey(player.getUniqueId());
    }

    private boolean current(Request request) {
        return plugin.isEnabled() && active.get(request.player.getUniqueId()) == request;
    }

    private boolean eligible(Request request) {
        Player player = request.player;
        return player.isOnline() && !player.isDead() && player.getWorld().equals(request.origin.getWorld())
                && (request.cause != RtpCause.COMMAND || player.hasPermission("dyrtp.use"));
    }

    private void fail(Request request, int attempts) {
        if (!current(request)) return;
        cancelSilently(request.player);
        Bukkit.getPluginManager().callEvent(new DyRtpFailEvent(request.player, request.cause, attempts));
        if (request.biome != null) sendRtp(request.player, "rtp.biome-not-found", Map.of("{biome}", request.biome, "{attempts}", String.valueOf(attempts)));
        else sendRtp(request.player, "rtp.failed-safe", Map.of("{attempts}", String.valueOf(attempts)));
        playSound(request.player, "feedback.sounds.failed");
    }

    private void refund(Request request) {
        EconomyService.Withdrawal withdrawal = request.withdrawal;
        request.withdrawal = null;
        if (withdrawal != null && request.refundOnFailure && !withdrawal.refund() && request.player.isOnline())
            sendRtp(request.player, "rtp.refund-failed");
    }

    private void releaseDestination(Request request) {
        DestinationChunk chunk = request.destinationChunk;
        request.destinationChunk = null;
        if (chunk == null) return;
        Integer references = warmupChunks.get(chunk);
        if (references != null && references > 1) warmupChunks.put(chunk, references - 1);
        else {
            warmupChunks.remove(chunk);
            chunk.world().removePluginChunkTicket(chunk.x(), chunk.z(), plugin);
        }
    }

    private void clearBlindness(Request request) {
        PotionEffect own = request.blindness;
        request.blindness = null;
        if (own != null) clearBlindness(request.player, own, request.blindnessAppliedAt);
    }

    private static void clearBlindness(Player player, PotionEffect own, int appliedAt) {
        PotionEffect current = player.getPotionEffect(PotionEffectType.BLINDNESS);
        int expected = own.getDuration() - (player.getTicksLived() - appliedAt);
        if (current != null && current.getAmplifier() == own.getAmplifier() && current.isAmbient() == own.isAmbient()
                && current.hasParticles() == own.hasParticles() && current.hasIcon() == own.hasIcon()
                && Math.abs(current.getDuration() - expected) <= 1)
            player.removePotionEffect(PotionEffectType.BLINDNESS);
    }

    /**
     * cancelSilently runs on any thread: a reload or an admin setting change cancels every player's warmup from the
     * thread of whoever typed the command. On Folia another player's effects may only be touched on that player's own
     * thread, so the blindness is removed there.
     */
    private void clearBlindnessSafely(Request request) {
        if (!Scheduler.FOLIA) {
            clearBlindness(request);
            return;
        }
        PotionEffect own = request.blindness;
        request.blindness = null;
        if (own == null || !plugin.isEnabled()) return;
        Player player = request.player;
        int appliedAt = request.blindnessAppliedAt;
        try {
            plugin.scheduler().runFor(player, () -> clearBlindness(player, own, appliedAt));
        } catch (RuntimeException schedulerUnavailable) {
            // The effect runs out by itself a moment later.
        }
    }

    private static void stopDisplay(Request request) {
        WarmupDisplay display = request.display;
        request.display = null;
        if (display != null) display.stop();
    }

    /** First-join and death RTP can send players to a configured world, for example the survival world. */
    private World targetWorld(Player player, RtpCause cause) {
        String section = cause == RtpCause.FIRST_JOIN ? "first-join-rtp" : cause == RtpCause.DEATH ? "death-rtp" : null;
        String name = section == null ? "" : plugin.getConfig().getString(section + ".world", "");
        if (name == null || name.isBlank()) return resolveWorld(player.getWorld());
        World configured = Bukkit.getWorld(name);
        if (configured == null) {
            plugin.getLogger().warning(section + ".world '" + name + "' is not loaded; using the player's current world.");
            return resolveWorld(player.getWorld());
        }
        return configured;
    }

    private World resolveWorld(World current) {
        String override = plugin.getConfig().getString("rtp.world-overrides." + current.getName());
        if (override == null || override.isBlank()) {
            return current;
        }
        return Bukkit.getWorld(override);
    }

    private void sendRtp(Player player, String path) {
        sendRtp(player, path, Map.of());
    }

    private void sendRtp(Player player, String path, Map<String, String> placeholders) {
        if (plugin.getConfig().getBoolean("feedback.chat.enabled", true)) {
            messages.send(player, path, placeholders);
        }
    }

    private void sendActionbar(Player player, String message) {
        if (!plugin.getConfig().getBoolean("feedback.actionbar.enabled", false)) {
            return;
        }
        player.spigot().sendMessage(ChatMessageType.ACTION_BAR, TextComponent.fromLegacyText(message));
    }

    private boolean costApplies(Player player, RtpCause cause, World world) {
        return !cause.ignoreEconomy(plugin)
                && economy.enabled()
                && economy.available()
                && economy.cost(player, world) > 0.0D
                && !player.hasPermission("dyrtp.bypass.economy");
    }

    private void askConfirmation(Player player, RtpCause cause, World world, double cost, String biome, boolean chosenWorld) {
        int timeout = Math.max(5, plugin.getConfig().getInt("economy.confirmation.timeout-seconds", 30));
        String token = UUID.randomUUID().toString();
        confirmations.put(player.getUniqueId(), new PendingConfirmation(cause, System.currentTimeMillis() + timeout * 1000L,
                world.getUID(), player.getWorld().getUID(), cost, token, biome, chosenWorld));
        Map<String, String> placeholders = Map.of("{cost}", economy.format(cost));
        sendRtp(player, "rtp.confirm-price", placeholders);

        boolean turkish = messages.language(player) == Language.TR;
        TextComponent approve = new TextComponent(messages.get(player, "rtp.confirm-button"));
        approve.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, (turkish ? "/dyrtp:dyrtp onayla " : "/dyrtp:dyrtp confirm ") + token));
        TextComponent space = new TextComponent(" ");
        TextComponent reject = new TextComponent(messages.get(player, "rtp.cancel-button"));
        reject.setClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, (turkish ? "/dyrtp:dyrtp reddet " : "/dyrtp:dyrtp cancel ") + token));
        player.spigot().sendMessage(approve, space, reject);
    }

    private void showTitle(Player player, String titlePath, String subtitlePath, Map<String, String> placeholders) {
        if (!plugin.getConfig().getBoolean("feedback.titles.enabled", false)) {
            return;
        }
        int fadeIn = plugin.getConfig().getInt("feedback.titles.fade-in", 10);
        int stay = plugin.getConfig().getInt("feedback.titles.stay", 40);
        int fadeOut = plugin.getConfig().getInt("feedback.titles.fade-out", 10);
        player.sendTitle(
                messages.get(player, titlePath, placeholders),
                messages.get(player, subtitlePath, placeholders),
                fadeIn,
                stay,
                fadeOut
        );
    }

    private void playSound(Player player, String path) {
        if (!plugin.getConfig().getBoolean("feedback.sounds.enabled", false)) {
            return;
        }
        dev.dyrtp.util.Sounds.play(player, plugin.getConfig().getString(path, ""),
                (float) plugin.getConfig().getDouble("feedback.sounds.volume", 1.0D),
                (float) plugin.getConfig().getDouble("feedback.sounds.pitch", 1.0D));
    }

    private Map<String, String> coordinatePlaceholders(Location location, int attempts) {
        Map<String, String> placeholders = new HashMap<>();
        placeholders.put("{x}", String.valueOf(location.getBlockX()));
        placeholders.put("{y}", String.valueOf(location.getBlockY()));
        placeholders.put("{z}", String.valueOf(location.getBlockZ()));
        placeholders.put("{world}", location.getWorld() != null ? location.getWorld().getName() : "world");
        placeholders.put("{attempts}", String.valueOf(attempts));
        return placeholders;
    }

    private String formatTime(Player player, long seconds) {
        if (messages.language(player) == Language.TR) {
            if (seconds < 60L) {
                return seconds + " sn";
            }
            if (seconds < 3600L) {
                long minutes = seconds / 60L;
                long rest = seconds % 60L;
                return rest > 0L ? minutes + " dk " + rest + " sn" : minutes + " dk";
            }
            long hours = seconds / 3600L;
            long minutes = (seconds % 3600L) / 60L;
            return minutes > 0L ? hours + " sa " + minutes + " dk" : hours + " sa";
        }
        if (seconds < 60L) {
            return seconds + "s";
        }
        if (seconds >= 3600L) {
            long hours = seconds / 3600L;
            long minutes = (seconds % 3600L) / 60L;
            return minutes > 0L ? hours + "h " + minutes + "m" : hours + "h";
        }
        long minutes = seconds / 60L;
        long rest = seconds % 60L;
        return rest > 0L ? minutes + "m " + rest + "s" : minutes + "m";
    }

    private record PendingTeleport(Scheduler.Task task, Location start) {
    }

    private static final class Request {
        private volatile DestinationChunk destinationChunk;
        private final Player player;
        private final RtpCause cause;
        private final double cost;
        private final boolean refundOnFailure;
        private final Location origin;
        // Set and read on different threads on Folia (player, global, region): volatile for visibility.
        private volatile CompletableFuture<LocationFinder.SearchResult> search;
        private volatile EconomyService.Withdrawal withdrawal;
        private volatile String biome;
        private volatile DistancePreset preset;
        private volatile boolean fromQueue;
        /** The player already waited out a warmup for this request. */
        private volatile boolean waited;
        private volatile PotionEffect blindness;
        private volatile int blindnessAppliedAt;
        private volatile WarmupDisplay display;

        private Request(Player player, RtpCause cause, double cost, boolean refundOnFailure) {
            this.player = player;
            this.cause = cause;
            this.cost = cost;
            this.refundOnFailure = refundOnFailure;
            this.origin = player.getLocation().clone();
        }
    }

    private record DestinationChunk(World world, int x, int z) { }

    private record ReturnPoint(Location location, long expiresAt) { }

    private record PendingConfirmation(RtpCause cause, long expiresAt, UUID world, UUID sourceWorld, double cost, String token, String biome,
                                       boolean chosenWorld) {

        private boolean expired() {
            return System.currentTimeMillis() > expiresAt;
        }
    }
}
