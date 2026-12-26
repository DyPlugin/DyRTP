package dev.dyrtp;

import dev.dyrtp.command.DyRtpCommand;
import dev.dyrtp.economy.EconomyService;
import dev.dyrtp.lang.Language;
import dev.dyrtp.lang.MessageService;
import dev.dyrtp.listener.PlayerEventListener;
import dev.dyrtp.protection.ProtectionService;
import dev.dyrtp.protection.ProtectionSnapshot;
import dev.dyrtp.rtp.ChunkLoader;
import dev.dyrtp.rtp.DailyLimit;
import dev.dyrtp.rtp.LandingProtection;
import dev.dyrtp.rtp.LocationFinder;
import dev.dyrtp.rtp.RtpCause;
import dev.dyrtp.rtp.RtpService;
import dev.dyrtp.rtp.UnsafeChunkMemory;
import dev.dyrtp.storage.PlayerDataStore;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class Release150Test {
    @TempDir Path temp;

    // ---- Speed: chunk loading ----

    @Test void paperLoadsUnloadedCandidateChunksAsynchronouslyWithPriority() {
        DyRTP plugin = TestPlugins.plugin();
        YamlConfiguration config = new YamlConfiguration();
        when(plugin.getConfig()).thenReturn(config);
        World world = mock(World.class);
        CompletableFuture<Chunk> urgent = new CompletableFuture<>();
        CompletableFuture<Chunk> normal = new CompletableFuture<>();
        when(world.getChunkAtAsync(4, -2, true, true)).thenReturn(urgent);
        when(world.getChunkAtAsync(4, -2, true, false)).thenReturn(normal);
        assertSame(urgent, new ChunkLoader(plugin).load(world, 4, -2));
        config.set("rtp.search.urgent-chunks", false);
        assertSame(normal, new ChunkLoader(plugin).load(world, 4, -2));
        verify(world, never()).getChunkAt(anyInt(), anyInt());
    }

    @Test void loadedCandidateChunkNeedsNoAsyncLoad() {
        DyRTP plugin = TestPlugins.plugin();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        World world = mock(World.class);
        Chunk chunk = mock(Chunk.class);
        when(world.isChunkLoaded(1, 1)).thenReturn(true);
        when(world.getChunkAt(1, 1)).thenReturn(chunk);
        assertSame(chunk, new ChunkLoader(plugin).load(world, 1, 1).join());
        verify(world, never()).getChunkAtAsync(anyInt(), anyInt(), anyBoolean(), anyBoolean());
    }

    // ---- Speed: several columns per loaded chunk and remembered unsafe chunks ----

    @Test void aFailedColumnTriesMoreColumnsOfTheSameLoadedChunkBeforeLoadingAnother() {
        for (int columns : new int[]{4, 1}) try (Terrain t = new Terrain()) {
            t.config.set("rtp.search.columns-per-chunk", columns);
            t.config.set("rtp.default-world.max-radius", 7); // Every column of chunk 0, 0 lies inside the search area.
            AtomicInteger calls = new AtomicInteger();
            // The first column checked is unsafe (above max-y), every other one is fine.
            when(t.world.getHighestBlockYAt(anyInt(), anyInt(), any(HeightMap.class)))
                    .thenAnswer(call -> calls.getAndIncrement() == 0 ? 400 : 63);
            var result = t.finder().find(t.world, null);
            if (columns > 1) {
                assertNotNull(result.join().location());
                verify(t.world, times(1)).getChunkAt(anyInt(), anyInt());
            } else {
                assertFalse(result.isDone(), "one column per chunk waits for the next tick and another chunk");
                result.cancel(false);
            }
        }
    }

    @Test void chunksOfUnsafeTerrainAreRememberedAndSkippedByTheNextSearch() {
        try (Terrain t = new Terrain()) {
            t.config.set("rtp.search.max-attempts", 1);
            t.config.set("rtp.default-world.max-radius", 30); // Chunk 0, 0 and its neighbours lie inside.
            when(t.world.getHighestBlockYAt(anyInt(), anyInt(), any(HeightMap.class))).thenReturn(400);
            LocationFinder finder = t.finder();
            for (int i = 0; i < 2000 && !finder.memory().isUnsafe(t.world.getUID(), 0, 0); i++) {
                assertNull(finder.find(t.world, null).join().location());
            }
            assertTrue(finder.memory().isUnsafe(t.world.getUID(), 0, 0));
            clearInvocations(t.world);
            for (int i = 0; i < 200; i++) assertNull(finder.find(t.world, null).join().location());
            verify(t.world, never()).getChunkAt(0, 0);
            finder.clearMemory();
            assertEquals(0, finder.memory().size());
        }
    }

    @Test void biomeSearchesAndSwitchedOffMemoryRememberNothing() {
        try (Terrain t = new Terrain()) {
            t.config.set("rtp.search.max-attempts", 1);
            when(t.world.getHighestBlockYAt(anyInt(), anyInt(), any(HeightMap.class))).thenReturn(400);
            LocationFinder finder = t.finder();
            t.config.set("biome-selection.max-attempts", 1);
            finder.find(t.world, null, "desert").join();
            assertEquals(0, finder.memory().size(), "a biome search rejects good terrain of other biomes");
            t.config.set("rtp.search.remember-unsafe-chunks", 0);
            finder.find(t.world, null).join();
            assertEquals(0, finder.memory().size());
        }
    }

    @Test void unsafeChunkMemoryIsBoundedAndExpires() {
        UnsafeChunkMemory memory = new UnsafeChunkMemory();
        UUID world = UUID.randomUUID();
        for (int i = 0; i < 10; i++) memory.remember(world, i, -i, 4);
        assertTrue(memory.size() <= 4);
        assertTrue(memory.isUnsafe(world, 9, -9));
        assertFalse(memory.isUnsafe(UUID.randomUUID(), 9, -9));
        memory.remember(world, 0, 0, 0);
        assertFalse(memory.isUnsafe(world, 0, 0), "limit 0 remembers nothing");
    }

    // ---- Speed: lighter safety checks ----

    @Test void blockDataIsOnlyReadForKindsThatCanHoldWater() {
        World world = mock(World.class);
        Block fence = mock(Block.class);
        when(fence.getType()).thenReturn(Material.WARPED_FENCE);
        when(fence.getBlockData()).thenReturn(mock(BlockData.class));
        Block air = mock(Block.class);
        when(air.getType()).thenReturn(Material.AIR);
        for (int i = 0; i < 3; i++) {
            assertFalse(waterlogged(fence, Material.WARPED_FENCE));
        }
        verify(fence, times(1)).getBlockData();
        assertNotNull(world);
        Block stairs = mock(Block.class);
        org.bukkit.block.data.type.Stairs data = mock(org.bukkit.block.data.type.Stairs.class);
        when(data.isWaterlogged()).thenReturn(true, false);
        when(stairs.getBlockData()).thenReturn(data);
        assertTrue(waterlogged(stairs, Material.WARPED_STAIRS));
        assertFalse(waterlogged(stairs, Material.WARPED_STAIRS));
        verify(stairs, times(2)).getBlockData();
    }

    @Test void netherColumnsReadEachBlockOnce() {
        World world = mock(World.class);
        WorldBorder border = mock(WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any())).thenReturn(true);
        when(world.getEnvironment()).thenReturn(World.Environment.NETHER);
        when(world.getMinHeight()).thenReturn(0);
        when(world.getMaxHeight()).thenReturn(256);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(call -> {
            int y = call.getArgument(1);
            Block block = mock(Block.class);
            Material material = y == 30 ? Material.NETHERRACK : y < 30 ? Material.LAVA : Material.AIR;
            when(block.getWorld()).thenReturn(world);
            when(block.getX()).thenReturn(call.getArgument(0)); when(block.getY()).thenReturn(y); when(block.getZ()).thenReturn(call.getArgument(2));
            when(block.getType()).thenReturn(material);
            when(block.isPassable()).thenReturn(material.isAir());
            when(block.getBiome()).thenReturn(Biome.PLAINS);
            return block;
        });
        var profile = new dev.dyrtp.rtp.WorldProfile(world, false, 0, 0, 0, 100, "square", 0, 120, List.of());
        var rules = new dev.dyrtp.rtp.SafetyRules(true, true, 0, 0, 8, true, Set.of(), Set.of(), Set.of());
        Location safe = new dev.dyrtp.rtp.SafeLocationChecker().findSafe(profile, rules, 3, 3);
        assertNotNull(safe);
        assertEquals(31, safe.getBlockY());
        // Scan from y 0 up to the landing at 31: about one fetch per height, plus the final landing check.
        verify(world, atMost(40)).getBlockAt(anyInt(), anyInt(), anyInt());
    }

    // ---- Bugs ----

    @Test void aBusyServerSaysSoInsteadOfNoSafePlaceAfterZeroAttempts() {
        try (Service f = new Service()) {
            f.result = CompletableFuture.completedFuture(new LocationFinder.SearchResult(null, 0, true));
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.messages).send(eq(f.player), eq("rtp.busy"), anyMap());
            verify(f.messages, never()).send(eq(f.player), eq("rtp.failed-safe"), anyMap());
            assertFalse(new LocationFinder.SearchResult(null, 3).busy());
        }
    }

    @Test void searchesBeyondTheConcurrencyLimitReportBusy() {
        try (Terrain t = new Terrain()) {
            t.config.set("rtp.search.max-concurrent-searches", 1);
            when(t.world.isChunkLoaded(anyInt(), anyInt())).thenReturn(false);
            LocationFinder finder = t.finder();
            var first = finder.find(t.world, null);
            assertTrue(finder.find(t.world, null).join().busy());
            first.cancel(false);
        }
    }

    @Test void protectionHooksAreReplacedNotChangedInPlaceOnReload() throws Exception {
        DyRTP plugin = TestPlugins.plugin();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getPluginManager()).thenReturn(mock(PluginManager.class));
        ProtectionService protection = new ProtectionService(plugin);
        var field = ProtectionService.class.getDeclaredField("hooks");
        field.setAccessible(true);
        assertTrue(java.lang.reflect.Modifier.isVolatile(field.getModifiers()));
        Object before = field.get(protection);
        protection.reload();
        Object after = field.get(protection);
        assertNotSame(before, after);
        assertEquals(((List<?>) before).size(), ((List<?>) after).size());
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) after).clear(), "searches see a list nobody changes");
    }

    @Test void groupLeaderHearsHowManyMembersReallyArrived() {
        try (Service f = new Service()) {
            f.config.set("group.member-cooldown", false);
            Player near = f.member(new Location(f.world, 3, 64, 3));
            Player far = f.member(new Location(f.world, 900, 64, 900));
            UUID offline = UUID.randomUUID();
            var groups = f.service.groups();
            for (Player member : List.of(near, far)) {
                groups.invite(f.player, member, "t");
                groups.accept(member, "t");
            }
            groups.invite(f.player, f.offline(offline), "t");
            groups.accept(f.offline(offline), "t");
            f.bukkit.when(() -> Bukkit.getPlayer(offline)).thenReturn(null);
            f.teleportSucceeds();
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.messages).send(f.player, "rtp.group-brought", Map.of("{count}", "1"));
            verify(f.messages).send(eq(far), eq("rtp.group-too-far"), anyMap());
        }
    }

    @Test void expiredCooldownsAreForgotten() throws Exception {
        DyRTP plugin = TestPlugins.plugin();
        YamlConfiguration config = new YamlConfiguration();
        config.set("cooldown.enabled", true);
        config.set("cooldown.seconds", 0);
        when(plugin.getConfig()).thenReturn(config);
        var service = new dev.dyrtp.cooldown.CooldownService(plugin);
        World world = mock(World.class);
        for (int i = 0; i < 600; i++) {
            Player player = mock(Player.class);
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            service.start(player, world);
        }
        var field = dev.dyrtp.cooldown.CooldownService.class.getDeclaredField("cooldowns");
        field.setAccessible(true);
        assertTrue(((Map<?, ?>) field.get(service)).size() < 600);
    }

    // ---- Feature: daily limit ----

    @Test void dailyLimitCountsUsesResetsAtMidnightAndFollowsPermissions() {
        DyRTP plugin = TestPlugins.plugin();
        YamlConfiguration config = new YamlConfiguration();
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(temp.toFile());
        when(plugin.getLogger()).thenReturn(java.util.logging.Logger.getAnonymousLogger());
        PlayerDataStore store = new PlayerDataStore(plugin);
        when(plugin.getPlayerDataStore()).thenReturn(store);
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getEffectivePermissions()).thenReturn(Set.of());
        Clock evening = Clock.fixed(Instant.parse("2026-12-05T23:59:00Z"), ZoneId.of("UTC"));
        DailyLimit limit = daily(plugin, evening);
        assertFalse(limit.applies(player), "off by default");
        config.set("daily-limit.enabled", true);
        config.set("daily-limit.uses", 2);
        assertEquals(2, limit.remaining(player));
        limit.count(player);
        limit.count(player);
        assertEquals(0, limit.remaining(player));
        assertEquals(60, limit.secondsUntilReset());
        assertEquals(2, daily(plugin, Clock.offset(evening, java.time.Duration.ofMinutes(2))).remaining(player), "a new day");
        when(player.hasPermission("dyrtp.bypass.limit")).thenReturn(true);
        assertEquals(Integer.MAX_VALUE, limit.remaining(player));
        assertTrue(DailyLimit.counts(RtpCause.PORTAL));
        assertFalse(DailyLimit.counts(RtpCause.FORCE));
        assertFalse(DailyLimit.counts(RtpCause.DEATH));
    }

    @Test void rankPermissionRaisesTheDailyLimit() {
        DyRTP plugin = TestPlugins.plugin();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        Player player = mock(Player.class);
        var info = mock(org.bukkit.permissions.PermissionAttachmentInfo.class);
        when(info.getValue()).thenReturn(true);
        when(info.getPermission()).thenReturn("dyrtp.limit.25");
        when(player.getEffectivePermissions()).thenReturn(Set.of(info));
        assertEquals(25, new dev.dyrtp.rank.RankRules(plugin).dailyLimit(player, 10));
    }

    @Test void usedUpDailyLimitStopsTheRequestAndForcedRtpIgnoresIt() {
        try (Service f = new Service()) {
            f.config.set("daily-limit.enabled", true);
            f.config.set("daily-limit.uses", 1);
            when(f.store.dailyUses(eq(f.player.getUniqueId()), anyString())).thenReturn(0, 1, 1);
            f.teleportSucceeds();
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.store).addDailyUse(eq(f.player.getUniqueId()), anyString());
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.messages).send(eq(f.player), eq("rtp.daily-limit"), argThat(map -> "1".equals(map.get("{limit}"))));
            f.service.request(f.player, RtpCause.FORCE);
            verify(f.player, times(2)).teleport(any(Location.class));
            verify(f.store, times(1)).addDailyUse(any(), anyString());
        }
    }

    // ---- Feature: landing protection ----

    @Test void landingProtectionBlocksDamageUntilThePlayerAttacks() {
        try (Service f = new Service()) {
            f.config.set("landing-protection.enabled", true);
            f.config.set("landing-protection.seconds", 4);
            f.teleportSucceeds();
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.messages).send(f.player, "rtp.landing-protected", Map.of("{seconds}", "4"));
            LandingProtection landing = f.service.landing();
            assertTrue(landing.isProtected(f.player.getUniqueId()));
            when(f.plugin.getMessages()).thenReturn(f.messages);
            PlayerEventListener listener = new PlayerEventListener(f.plugin, f.service);
            EntityDamageEvent fall = damage(f.player);
            listener.onLandingDamage(fall);
            verify(fall).setCancelled(true);
            EntityDamageByEntityEvent attack = mock(EntityDamageByEntityEvent.class);
            when(attack.getDamager()).thenReturn(f.player);
            when(attack.getEntity()).thenReturn(mock(Zombie.class));
            listener.onLandingAttack(attack);
            verify(f.messages).send(f.player, "rtp.landing-protection-lost");
            EntityDamageEvent later = damage(f.player);
            listener.onLandingDamage(later);
            verify(later, never()).setCancelled(anyBoolean());
        }
    }

    @Test void landingProtectionIsOffByDefaultAndCostsNothingThen() {
        try (Service f = new Service()) {
            f.teleportSucceeds();
            f.service.request(f.player, RtpCause.COMMAND);
            assertTrue(f.service.landing().isEmpty());
            EntityDamageEvent fall = damage(f.player);
            new PlayerEventListener(f.plugin, f.service).onLandingDamage(fall);
            verify(fall, never()).setCancelled(anyBoolean());
        }
    }

    // ---- Feature: arrival effects ----

    @Test void arrivalEffectLinesAreParsedAndValidated() throws Exception {
        var parse = Class.forName("dev.dyrtp.rtp.ArrivalEffects").getDeclaredMethod("parse", List.class);
        parse.setAccessible(true);
        List<?> potions = (List<?>) parse.invoke(null, List.of("SLOW_FALLING:6", "speed:10:1", "bad:x", " ", "NIGHT_VISION:99999:42"));
        assertEquals(3, potions.size());
        assertTrue(potions.get(2).toString().contains("3600"), "seconds are capped");
        assertTrue(dev.dyrtp.rtp.ArrivalEffects.valid("SPEED:10:1"));
        assertFalse(dev.dyrtp.rtp.ArrivalEffects.valid("SPEED:0"));
        assertFalse(dev.dyrtp.rtp.ArrivalEffects.valid("SPEED:ten"));
        assertFalse(dev.dyrtp.rtp.ArrivalEffects.valid("A:1:2:3"));
    }

    @Test void arrivalEffectsDoNothingWhileOff() {
        DyRTP plugin = TestPlugins.plugin();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        Player player = mock(Player.class);
        dev.dyrtp.rtp.ArrivalEffects.apply(plugin, player);
        verifyNoInteractions(player);
    }

    // ---- Feature: cooldown reminder ----

    @Test void cooldownReminderTellsThePlayerWhenTheyCanTeleportAgain() {
        try (Service f = new Service()) {
            f.config.set("cooldown.enabled", true);
            f.config.set("cooldown.seconds", 30);
            f.config.set("cooldown.notify-when-ready", true);
            f.teleportSucceeds();
            ArgumentCaptor<Runnable> reminder = ArgumentCaptor.forClass(Runnable.class);
            when(f.scheduler.runTaskLater(eq(f.plugin), reminder.capture(), anyLong())).thenReturn(mock(BukkitTask.class));
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.scheduler).runTaskLater(eq(f.plugin), any(Runnable.class), eq(602L));
            when(f.player.hasPermission("dyrtp.bypass.cooldown")).thenReturn(true); // The cooldown is over.
            reminder.getValue().run();
            verify(f.messages).send(eq(f.player), eq("rtp.cooldown-ready"), anyMap());
        }
    }

    @Test void noReminderByDefault() {
        try (Service f = new Service()) {
            f.config.set("cooldown.enabled", true);
            f.config.set("cooldown.seconds", 30);
            f.teleportSucceeds();
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.scheduler, never()).runTaskLater(any(), any(Runnable.class), anyLong());
        }
    }

    // ---- Feature: warmup countdown ----

    @Test void warmupCountdownShowsTitleActionBarAndBossBarAndRemovesTheBarOnCancel() {
        try (Service f = new Service()) {
            f.config.set("warmup.enabled", true);
            f.config.set("warmup.seconds", 3);
            f.config.set("warmup.countdown.enabled", true);
            f.config.set("feedback.titles.enabled", true);
            BossBar bar = mock(BossBar.class);
            f.bukkit.when(() -> Bukkit.createBossBar(anyString(), any(BarColor.class), any(BarStyle.class))).thenReturn(bar);
            when(f.scheduler.runTaskLater(eq(f.plugin), any(Runnable.class), anyLong())).thenReturn(mock(BukkitTask.class));
            when(f.player.getTicksLived()).thenReturn(10);
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.messages).get(f.player, "rtp.countdown-title", Map.of("{seconds}", "3"));
            verify(f.messages).get(f.player, "rtp.countdown-actionbar", Map.of("{seconds}", "3"));
            verify(bar).addPlayer(f.player);
            verify(bar).setProgress(1.0D);
            verify(f.messages, never()).get(f.player, "rtp.warmup-title-v2", Map.of());
            f.service.cancelForMove(f.player);
            verify(bar).removeAll();
        }
    }

    @Test void warmupWithoutCountdownKeepsTheOldSingleTitle() {
        try (Service f = new Service()) {
            f.config.set("warmup.enabled", true);
            f.config.set("warmup.seconds", 3);
            f.config.set("feedback.titles.enabled", true);
            when(f.scheduler.runTaskLater(eq(f.plugin), any(Runnable.class), anyLong())).thenReturn(mock(BukkitTask.class));
            f.service.request(f.player, RtpCause.COMMAND);
            verify(f.messages).get(f.player, "rtp.warmup-title-v2", Map.of());
            verify(f.messages, never()).get(eq(f.player), eq("rtp.countdown-title"), anyMap());
            f.bukkit.verify(() -> Bukkit.createBossBar(anyString(), any(BarColor.class), any(BarStyle.class)), never());
        }
    }

    // ---- Feature: /rtp info and /dyrtp admin status ----

    @Test void infoShowsWorldDistancePriceCooldownAndUsesLeft() {
        DyRTP plugin = TestPlugins.plugin();
        YamlConfiguration config = new YamlConfiguration();
        when(plugin.getConfig()).thenReturn(config);
        MessageService messages = mock(MessageService.class);
        RtpService rtp = mock(RtpService.class);
        World world = mock(World.class);
        when(world.getName()).thenReturn("survival");
        Player player = player("dyrtp.use");
        when(rtp.destinationWorld(player)).thenReturn(world);
        when(rtp.distanceRange(player)).thenReturn(new int[]{500, 5000});
        when(rtp.cooldownRemaining(player)).thenReturn(0L);
        DailyLimit daily = mock(DailyLimit.class);
        when(daily.applies(player)).thenReturn(true);
        when(daily.remaining(player)).thenReturn(3);
        when(daily.limit(player)).thenReturn(5);
        when(rtp.daily()).thenReturn(daily);
        DyRtpCommand command = new DyRtpCommand(plugin, messages, null, rtp, null);
        command.onCommand(player, command("dyrtp"), "rtp", new String[]{"bilgi"});
        verify(messages).send(player, "info.header");
        verify(messages).send(player, "info.world", Map.of("{world}", "survival"));
        verify(messages).send(player, "info.distance", Map.of("{min}", "500", "{max}", "5000"));
        verify(messages).send(player, "info.free");
        verify(messages).send(player, "info.ready");
        verify(messages).send(player, "info.daily", Map.of("{left}", "3", "{limit}", "5"));
        config.set("info.enabled", false);
        command.onCommand(player, command("dyrtp"), "rtp", new String[]{"info"});
        verify(messages).send(player, "info.disabled");
    }

    @Test void adminStatusListsQueueMemoryAndHooks() {
        DyRTP plugin = TestPlugins.plugin();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        MessageService messages = mock(MessageService.class);
        when(messages.get(any(), anyString())).thenReturn("on");
        RtpService rtp = mock(RtpService.class);
        dev.dyrtp.rtp.LocationQueue queue = mock(dev.dyrtp.rtp.LocationQueue.class);
        when(rtp.queue()).thenReturn(queue);
        when(queue.size()).thenReturn(3);
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(queue.ready(world)).thenReturn(2);
        UnsafeChunkMemory memory = new UnsafeChunkMemory();
        memory.remember(UUID.randomUUID(), 1, 1, 10);
        when(rtp.searchMemory()).thenReturn(memory);
        ProtectionService protection = mock(ProtectionService.class);
        when(protection.statuses()).thenReturn(List.of(new dev.dyrtp.protection.HookStatus("WorldGuard", true, true),
                new dev.dyrtp.protection.HookStatus("Towny", true, false)));
        CommandSender admin = mock(CommandSender.class);
        when(admin.hasPermission("dyrtp.admin")).thenReturn(true);
        DyRtpCommand command = new DyRtpCommand(plugin, messages, protection, rtp, null);
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of(world));
            command.onCommand(admin, command("dyra"), "dyra", new String[]{"durum"});
        }
        verify(messages).send(admin, "status.header");
        verify(messages).send(admin, "status.queue", Map.of("{world}", "world", "{ready}", "2", "{size}", "3"));
        verify(messages).send(admin, "status.memory", Map.of("{chunks}", "1"));
        verify(messages).send(eq(admin), eq("status.hook"), argThat(map -> "WorldGuard".equals(map.get("{id}"))));
        verify(messages, never()).send(eq(admin), eq("status.hook"), argThat(map -> "Towny".equals(map.get("{id}"))));
    }

    @Test void helpUsesTheNewHeaderFooterAndInfoLine() {
        DyRTP plugin = TestPlugins.plugin();
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        MessageService messages = mock(MessageService.class);
        RtpService rtp = mock(RtpService.class);
        when(rtp.groups()).thenReturn(mock(dev.dyrtp.rtp.GroupService.class));
        Player player = player("dyrtp.use");
        try (MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getWorlds).thenReturn(List.of());
            new DyRtpCommand(plugin, messages, null, rtp, null).onCommand(player, command("dyrtp"), "rtp", new String[]{"help"});
        }
        verify(messages).send(player, "general.help-header-v2");
        verify(messages).send(player, "general.help-info");
        verify(messages).send(player, "general.help-footer");
    }

    // ---- Messages, settings and defaults ----

    @Test void everyNewMessageExistsInEveryLanguageAndAdminHelpGainsStatus() throws Exception {
        List<String> keys = List.of("general.help-header-v2", "general.help-info", "general.help-footer", "rtp.busy",
                "rtp.countdown-title", "rtp.countdown-subtitle", "rtp.countdown-actionbar", "rtp.countdown-bossbar",
                "rtp.landing-protected", "rtp.landing-protection-lost", "rtp.cooldown-ready", "rtp.daily-limit",
                "info.disabled", "info.header", "info.world", "info.world-none", "info.distance", "info.price", "info.free",
                "info.cooldown", "info.ready", "info.daily", "info.back", "info.footer",
                "status.version", "status.queue", "status.memory", "status.footer");
        for (Language language : Language.values()) {
            YamlConfiguration messages = new YamlConfiguration();
            try (var input = getClass().getClassLoader().getResourceAsStream(language.fileName())) {
                messages.load(new java.io.InputStreamReader(input, java.nio.charset.StandardCharsets.UTF_8));
            }
            for (String key : keys) assertTrue(messages.isString(key), language.code() + " " + key);
            List<String> v6 = messages.getStringList("admin.help-v6");
            List<String> v7 = messages.getStringList("admin.help-v7");
            assertEquals(v6.size() + 1, v7.size(), language.code());
            assertTrue(v7.get(v7.size() - 2).contains("/dyrtp admin "), language.code());
            assertEquals(v6.get(v6.size() - 1), v7.get(v7.size() - 1));
        }
    }

    @Test void newSettingsAreValidated() {
        for (Map.Entry<String, ?> bad : List.<Map.Entry<String, ?>>of(
                Map.entry("rtp.search.columns-per-chunk", 0),
                Map.entry("rtp.search.remember-unsafe-chunks", -1),
                Map.entry("rtp.search.urgent-chunks", "yes"),
                Map.entry("daily-limit.uses", 0),
                Map.entry("landing-protection.seconds", 301),
                Map.entry("landing-protection.end-on-attack", "no"),
                Map.entry("arrival-effects.particles.count", 501),
                Map.entry("arrival-effects.potions", List.of("SPEED:fast")),
                Map.entry("warmup.countdown.bossbar-color", "ORANGE"),
                Map.entry("warmup.countdown.bossbar-style", "DOTTED"),
                Map.entry("warmup.countdown.title", "on"),
                Map.entry("cooldown.notify-when-ready", 1),
                Map.entry("info.enabled", "true"))) {
            YamlConfiguration config = new YamlConfiguration();
            config.set(bad.getKey(), bad.getValue());
            assertThrows(IllegalArgumentException.class, () -> ConfigValidator.validate(config), bad.getKey());
        }
    }

    @Test void bundledDefaultsKeepNewBehaviourOffAndPassValidation() throws Exception {
        YamlConfiguration config = new YamlConfiguration();
        config.load("src/main/resources/config.yml");
        assertDoesNotThrow(() -> ConfigValidator.validate(config));
        for (String path : List.of("daily-limit.enabled", "landing-protection.enabled", "arrival-effects.enabled",
                "warmup.countdown.enabled", "cooldown.notify-when-ready")) {
            assertTrue(config.contains(path), path);
            assertFalse(config.getBoolean(path), path);
        }
        assertTrue(config.getBoolean("info.enabled"));
        assertEquals(4, config.getInt("rtp.search.columns-per-chunk"));
        assertEquals(4096, config.getInt("rtp.search.remember-unsafe-chunks"));
        YamlConfiguration descriptor = new YamlConfiguration();
        descriptor.load("src/main/resources/plugin.yml");
        assertEquals("op", descriptor.getString("permissions.dyrtp.bypass.limit.default"));
    }

    // ---- Helpers ----

    private static EntityDamageEvent damage(Player victim) {
        EntityDamageEvent event = mock(EntityDamageEvent.class);
        when(event.getEntity()).thenReturn(victim);
        return event;
    }

    private static DailyLimit daily(DyRTP plugin, Clock clock) {
        try {
            var constructor = DailyLimit.class.getDeclaredConstructor(DyRTP.class, dev.dyrtp.rank.RankRules.class, Clock.class);
            constructor.setAccessible(true);
            return constructor.newInstance(plugin, new dev.dyrtp.rank.RankRules(plugin), clock);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private static boolean waterlogged(Block block, Material material) {
        try {
            var method = dev.dyrtp.rtp.SafeLocationChecker.class.getDeclaredMethod("waterlogged", Block.class, Material.class);
            method.setAccessible(true);
            return (boolean) method.invoke(null, block, material);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private static Player player(String... permissions) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        Set<String> granted = Set.of(permissions);
        when(player.hasPermission(anyString())).thenAnswer(call -> granted.contains(call.<String>getArgument(0)));
        return player;
    }

    private static Command command(String name) {
        Command command = mock(Command.class);
        when(command.getName()).thenReturn(name);
        return command;
    }

    /** A real search over a mocked, fully loaded flat world: stone at y 63, air above. */
    static final class Terrain implements AutoCloseable {
        final DyRTP plugin = TestPlugins.plugin();
        final YamlConfiguration config = new YamlConfiguration();
        final World world = mock(World.class);
        final ProtectionService protection = mock(ProtectionService.class);
        final MockedStatic<Bukkit> bukkit = mockStatic(Bukkit.class);

        Terrain() {
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            Server server = mock(Server.class);
            when(plugin.getServer()).thenReturn(server);
            when(server.getScheduler()).thenReturn(mock(BukkitScheduler.class));
            when(plugin.isEnabled()).thenReturn(true);
            when(plugin.getConfig()).thenReturn(config);
            config.set("rtp.search.prefer-loaded-chunks", false);
            config.set("rtp.safety.min-distance-from-current", 0);
            config.set("rtp.default-world.center-x", 8);
            config.set("rtp.default-world.center-z", 8);
            config.set("rtp.default-world.min-radius", 0);
            config.set("rtp.default-world.max-radius", 1);
            WorldBorder border = mock(WorldBorder.class);
            when(world.getWorldBorder()).thenReturn(border);
            when(border.isInside(any())).thenReturn(true);
            when(world.getName()).thenReturn("world");
            when(world.getUID()).thenReturn(UUID.randomUUID());
            when(world.getEnvironment()).thenReturn(World.Environment.NORMAL);
            when(world.getMinHeight()).thenReturn(-64);
            when(world.getMaxHeight()).thenReturn(320);
            when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
            when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(invocation -> {
                Block block = mock(Block.class);
                int y = invocation.getArgument(1);
                when(block.getWorld()).thenReturn(world);
                when(block.getX()).thenReturn(invocation.getArgument(0)); when(block.getY()).thenReturn(y); when(block.getZ()).thenReturn(invocation.getArgument(2));
                when(block.getType()).thenReturn(y == 63 ? Material.STONE : Material.AIR);
                when(block.getBiome()).thenReturn(Biome.PLAINS);
                return block;
            });
            when(protection.snapshot()).thenReturn(mock(ProtectionSnapshot.class));
        }

        LocationFinder finder() {
            return new LocationFinder(plugin, protection);
        }

        @Override
        public void close() {
            bukkit.close();
        }
    }

    /** RtpService with a mocked search that finds a spot that stays safe. */
    static final class Service implements AutoCloseable {
        final DyRTP plugin = TestPlugins.plugin();
        final YamlConfiguration config = new YamlConfiguration();
        final Player player = mock(Player.class);
        final World world = mock(World.class);
        final MessageService messages = mock(MessageService.class);
        final PlayerDataStore store = mock(PlayerDataStore.class);
        final BukkitScheduler scheduler = mock(BukkitScheduler.class);
        final MockedStatic<Bukkit> bukkit;
        final MockedConstruction<LocationFinder> finder;
        final RtpService service;
        CompletableFuture<LocationFinder.SearchResult> result;

        Service() {
            when(plugin.getConfig()).thenReturn(config);
            when(plugin.isEnabled()).thenReturn(true);
            when(plugin.getPlayerDataStore()).thenReturn(store);
            config.set("rtp.queue.size", 0);
            Server server = mock(Server.class);
            when(plugin.getServer()).thenReturn(server);
            when(server.getScheduler()).thenReturn(scheduler);
            when(world.getName()).thenReturn("world");
            when(world.getUID()).thenReturn(UUID.randomUUID());
            when(player.getUniqueId()).thenReturn(UUID.randomUUID());
            when(player.getName()).thenReturn("Alex");
            when(player.getWorld()).thenReturn(world);
            when(player.getLocation()).thenAnswer(call -> new Location(world, 0, 64, 0));
            when(player.isOnline()).thenReturn(true);
            when(player.hasPermission("dyrtp.use")).thenReturn(true);
            when(player.spigot()).thenReturn(mock(Player.Spigot.class));
            when(messages.get(any(), anyString())).thenReturn("text");
            when(messages.get(any(), anyString(), anyMap())).thenReturn("text");
            bukkit = mockStatic(Bukkit.class);
            bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
            bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
            bukkit.when(Bukkit::getConsoleSender).thenReturn(mock(ConsoleCommandSender.class));
            Location spot = new Location(world, 900.5, 64, 900.5);
            result = CompletableFuture.completedFuture(new LocationFinder.SearchResult(spot, 1));
            finder = mockConstruction(LocationFinder.class, (mock, context) -> {
                when(mock.find(any(), any())).thenAnswer(call -> result);
                when(mock.findInBackground(any())).thenAnswer(call -> result);
                when(mock.find(any(), any(), any())).thenAnswer(call -> result);
                when(mock.find(any(), any(), any(), anyInt())).thenAnswer(call -> result);
                when(mock.isSafeNow(any(), any())).thenReturn(true);
            });
            service = new RtpService(plugin, messages, mock(EconomyService.class), mock(ProtectionService.class));
        }

        void teleportSucceeds() {
            when(player.teleport(any(Location.class))).thenReturn(true);
        }

        Player member(Location at) {
            Player member = mock(Player.class);
            UUID id = UUID.randomUUID();
            when(member.getUniqueId()).thenReturn(id);
            when(member.getName()).thenReturn("M" + id.toString().substring(0, 4));
            when(member.isOnline()).thenReturn(true);
            when(member.getLocation()).thenAnswer(call -> at.clone());
            when(member.teleportAsync(any(Location.class), any())).thenReturn(CompletableFuture.completedFuture(true));
            when(member.teleport(any(Location.class), any(org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.class))).thenReturn(true);
            bukkit.when(() -> Bukkit.getPlayer(id)).thenReturn(member);
            return member;
        }

        Player offline(UUID id) {
            Player gone = mock(Player.class);
            when(gone.getUniqueId()).thenReturn(id);
            when(gone.getName()).thenReturn("Gone");
            return gone;
        }

        @Override
        public void close() {
            finder.close();
            bukkit.close();
        }
    }
}
