package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import dev.dyrtp.TestPlugins;
import dev.dyrtp.protection.ProtectionService;
import dev.dyrtp.protection.ProtectionSnapshot;
import org.bukkit.*;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** DyRTP 1.6.0: chunk priority, waiting between chunks, the Nether scan, remembered chunks and hazards. */
class SearchSpeedTest {
    private final DyRTP plugin = TestPlugins.plugin();
    private final YamlConfiguration config = new YamlConfiguration();
    private final World world = mock(World.class);
    private final BukkitScheduler scheduler = mock(BukkitScheduler.class);
    private final ProtectionService protection = mock(ProtectionService.class);
    private final Logger logger = Logger.getAnonymousLogger();
    private MockedStatic<Bukkit> bukkit;
    /** Every column's surface: 400 is above max-y, so the column fails; 63 is a safe stone surface. */
    private volatile int surface = 400;

    @BeforeEach void open() {
        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        logger.setUseParentHandlers(false);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.isEnabled()).thenReturn(true);
        when(plugin.getLogger()).thenReturn(logger);
        Server server = mock(Server.class);
        when(plugin.getServer()).thenReturn(server);
        when(server.getScheduler()).thenReturn(scheduler);
        when(world.getName()).thenReturn("world");
        when(world.getUID()).thenReturn(UUID.randomUUID());
        when(world.getEnvironment()).thenReturn(World.Environment.NORMAL);
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        WorldBorder border = mock(WorldBorder.class);
        when(world.getWorldBorder()).thenReturn(border);
        when(border.isInside(any())).thenReturn(true);
        when(world.getHighestBlockYAt(anyInt(), anyInt(), any(HeightMap.class))).thenAnswer(call -> surface);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenAnswer(call ->
                block(call.getArgument(0), call.getArgument(1), call.getArgument(2), (int) call.getArgument(1) == 63 ? Material.STONE : Material.AIR));
        when(protection.snapshot()).thenReturn(mock(ProtectionSnapshot.class));
        config.set("rtp.safety.min-distance-from-current", 0);
    }

    @AfterEach void close() {
        bukkit.close();
    }

    private Block block(int x, int y, int z, Material material) {
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getY()).thenReturn(y);
        when(block.getZ()).thenReturn(z);
        when(block.getType()).thenReturn(material);
        when(block.isPassable()).thenReturn(material.isAir());
        when(block.getBiome()).thenReturn(Biome.PLAINS);
        return block;
    }

    @Test void onlyAWaitingPlayersChunkLoadsWithPriority() {
        when(world.getChunkAtAsync(anyInt(), anyInt(), anyBoolean(), anyBoolean())).thenReturn(new CompletableFuture<>());
        ChunkLoader loader = new ChunkLoader(plugin);
        loader.load(world, 1, 1);
        verify(world).getChunkAtAsync(1, 1, true, true);
        loader.loadInBackground(world, 2, 2);
        verify(world).getChunkAtAsync(2, 2, true, false);
        config.set("rtp.search.preload-radius", 1);
        loader.preload(world, 10, 10, false);
        verify(world, times(8)).getChunkAtAsync(intThat(x -> x >= 9), anyInt(), eq(true), eq(false));
        verify(world, times(1)).getChunkAtAsync(anyInt(), anyInt(), anyBoolean(), eq(true));
        loader.preload(world, 30, 30, true);
        verify(world, times(8)).getChunkAtAsync(intThat(x -> x >= 29), anyInt(), eq(true), eq(true));
    }

    @Test void theSearchForReadySpotsLoadsInTheBackgroundAndLeavesThePlayersSlotFree() {
        try (MockedConstruction<ChunkLoader> loaders = pendingLoaders(new ArrayList<>())) {
            config.set("rtp.search.max-concurrent-searches", 1);
            LocationFinder finder = new LocationFinder(plugin, protection);
            var background = finder.findInBackground(world);
            ChunkLoader loader = loaders.constructed().get(0);
            verify(loader).loadInBackground(any(), anyInt(), anyInt());
            verify(loader, never()).load(any(), anyInt(), anyInt());
            var player = finder.find(world, null);
            assertFalse(player.isDone(), "1.5.0 answered busy here: the ready-spot search held the only place");
            verify(loader).load(any(), anyInt(), anyInt());
            background.cancel(false);
            player.cancel(false);
        }
    }

    @Test void aFailedChunkThatLoadedAsynchronouslyIsFollowedByTheNextOneWithoutWaitingForATick() {
        List<CompletableFuture<Chunk>> loads = new ArrayList<>();
        try (MockedConstruction<ChunkLoader> loaders = pendingLoaders(loads)) {
            config.set("rtp.search.max-attempts", 3);
            var result = new LocationFinder(plugin, protection).find(world, null);
            assertEquals(1, loads.size());
            loads.get(0).complete(mock(Chunk.class));
            assertEquals(2, loads.size(), "the next chunk is requested in the same step");
            verify(scheduler, never()).runTask(eq(plugin), any(Runnable.class));
            loads.get(1).complete(mock(Chunk.class));
            surface = 63;
            loads.get(2).complete(mock(Chunk.class));
            assertNotNull(result.join().location());
            assertEquals(3, result.join().attempts());
            assertEquals(3, result.join().timing().chunkLoads());
        }
    }

    @Test void chunksThatAreReadyInlineStillWaitForTheNextTickSoTheStackStaysShort() {
        try (MockedConstruction<ChunkLoader> loaders = mockConstruction(ChunkLoader.class, (mock, context) ->
                when(mock.load(any(), anyInt(), anyInt())).thenAnswer(call -> CompletableFuture.completedFuture(mock(Chunk.class))))) {
            var result = new LocationFinder(plugin, protection).find(world, null);
            assertFalse(result.isDone());
            verify(scheduler, times(1)).runTask(eq(plugin), any(Runnable.class));
            result.cancel(false);
        }
    }

    @Test void theNetherScanEndsAtTheRoofUnlessMinYLiesAboveIt() {
        when(world.getEnvironment()).thenReturn(World.Environment.NETHER);
        when(world.getMinHeight()).thenReturn(0);
        when(world.getMaxHeight()).thenReturn(256);
        when(world.getLogicalHeight()).thenReturn(128);
        doAnswer(call -> block(call.getArgument(0), call.getArgument(1), call.getArgument(2), Material.LAVA))
                .when(world).getBlockAt(anyInt(), anyInt(), anyInt());
        SafetyRules rules = new SafetyRules(true, true, 0, 0, 8, true, Set.of(), Set.of(), Set.of());
        SafeLocationChecker checker = new SafeLocationChecker();
        assertNull(checker.findSafe(new WorldProfile(world, false, 0, 0, 0, 100, "square", 0, 255, List.of()), rules, 3, 3));
        verify(world, atMost(130)).getBlockAt(anyInt(), anyInt(), anyInt());
        verify(world, never()).getBlockAt(anyInt(), intThat(y -> y > 128), anyInt());
        checker.findSafe(new WorldProfile(world, false, 0, 0, 0, 100, "square", 130, 255, List.of()), rules, 3, 3);
        verify(world).getBlockAt(3, 200, 3);
    }

    @Test void theNetherHasItsOwnNumberOfColumnsPerChunk() {
        when(world.getEnvironment()).thenReturn(World.Environment.NETHER);
        when(world.getMinHeight()).thenReturn(0);
        when(world.getMaxHeight()).thenReturn(2); // One height to scan, so columns can be counted.
        doAnswer(call -> block(call.getArgument(0), call.getArgument(1), call.getArgument(2), Material.LAVA))
                .when(world).getBlockAt(anyInt(), anyInt(), anyInt());
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        config.set("rtp.search.max-attempts", 1);
        config.set("rtp.default-world.min-radius", 0);
        config.set("rtp.default-world.max-radius", 16_000_000); // A chunk at the edge of the area has fewer columns.
        config.set("rtp.search.columns-per-chunk", 1);
        config.set("rtp.search.nether-columns-per-chunk", 5);
        config.set("rtp.default-world.min-y", 0);
        config.set("rtp.default-world.max-y", 1);
        assertNull(new LocationFinder(plugin, protection).find(world, null).join().location());
        int perChunk = org.mockito.Mockito.mockingDetails(world).getInvocations().stream()
                .filter(call -> call.getMethod().getName().equals("getLogicalHeight")).toList().size();
        assertEquals(5, perChunk);
    }

    @Test void aChunkOnlyPartlyInsideTheSearchAreaIsNotRemembered() {
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        config.set("rtp.search.max-attempts", 1);
        config.set("rtp.default-world.center-x", 8);
        config.set("rtp.default-world.center-z", 8);
        config.set("rtp.default-world.min-radius", 0);
        config.set("rtp.default-world.max-radius", 1);
        config.set("rtp.search.columns-per-chunk", 16);
        LocationFinder finder = new LocationFinder(plugin, protection);
        for (int i = 0; i < 20; i++) assertNull(finder.find(world, null).join().location());
        assertEquals(0, finder.memory().size(), "9 of 256 columns say nothing about the chunk");
    }

    @Test void aSlowSearchIsLoggedOnlyWithTheSwitch() {
        List<String> lines = new ArrayList<>();
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { lines.add(record.getMessage()); }
            @Override public void flush() { }
            @Override public void close() { }
        });
        List<CompletableFuture<Chunk>> loads = new ArrayList<>();
        try (MockedConstruction<ChunkLoader> loaders = pendingLoaders(loads)) {
            surface = 63;
            LocationFinder finder = new LocationFinder(plugin, protection);
            for (int limit : new int[]{0, 1, 300000}) {
                config.set("rtp.search.slow-log-ms", limit);
                var result = finder.find(world, null);
                assertDoesNotThrow(() -> Thread.sleep(5));
                loads.get(loads.size() - 1).complete(mock(Chunk.class));
                assertNotNull(result.join().location());
            }
        }
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).matches("RTP search in world: \\d+ ms, 1 attempts, 1 chunk loads \\(\\d+ ms waiting\\), \\d+ ms checking blocks, found\\."), lines.get(0));
    }

    @Test void newDestinationsKeepAwayFromRecentOnesAndASmallAreaStillFindsASpot() {
        surface = 63;
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        config.set("rtp.default-world.min-radius", 0);
        config.set("rtp.default-world.max-radius", 200);
        LocationFinder finder = new LocationFinder(plugin, protection);
        Location earlier = new Location(world, 0.5, 64, 0.5);
        finder.remember(earlier);
        assertFalse(finder.nearRecent(earlier), "off by default");
        config.set("rtp.safety.avoid-recent-radius", 100);
        finder.remember(earlier);
        assertTrue(finder.nearRecent(new Location(world, 90, 64, 0)));
        assertFalse(finder.nearRecent(new Location(world, 101, 64, 0)));
        for (int i = 0; i < 50; i++) {
            Location found = finder.find(world, null).join().location();
            assertTrue(Math.hypot(found.getX() - 0.5, found.getZ() - 0.5) >= 100, found.toString());
        }
        config.set("rtp.default-world.max-radius", 20);
        config.set("rtp.search.batch-size", 64);
        config.set("rtp.search.max-attempts", 10);
        assertNotNull(finder.find(world, null).join().location(), "the second half of the attempts ignores recent places");
        config.set("rtp.safety.avoid-recent-count", 1);
        finder.remember(new Location(world, 5000, 64, 0));
        assertFalse(finder.nearRecent(earlier), "only the newest place is kept");
        finder.forget(world);
        assertFalse(finder.nearRecent(new Location(world, 5000, 64, 0)));
    }

    @Test void hazardsOfNewerVersionsAreSkippedByNameAndFireflyBushesAreNoFire() {
        assertTrue(SafeLocationChecker.fire("FIRE"));
        assertTrue(SafeLocationChecker.fire("SOUL_FIRE"));
        assertTrue(SafeLocationChecker.fire("SOUL_CAMPFIRE"));
        assertFalse(SafeLocationChecker.fire("FIREFLY_BUSH"));
        SafeLocationChecker checker = new SafeLocationChecker(); // Loads although 1.20.4 has no BRITTLE_ICE or ICICLE.
        WorldProfile profile = new WorldProfile(world, false, 0, 0, 0, 100, "square", -64, 319, List.of());
        surface = 63;
        for (boolean builtIn : new boolean[]{true, false}) {
            SafetyRules rules = new SafetyRules(true, true, 0, 0, 8, true, Set.of(), Set.of(), Set.of(), builtIn);
            doAnswer(call -> block(call.getArgument(0), call.getArgument(1), call.getArgument(2),
                    (int) call.getArgument(1) == 63 ? Material.POINTED_DRIPSTONE : Material.AIR)).when(world).getBlockAt(anyInt(), anyInt(), anyInt());
            assertEquals(builtIn, checker.findSafe(profile, rules, 1, 1) == null, "pointed dripstone ground");
            doAnswer(call -> {
                int y = call.getArgument(1);
                Block block = block(call.getArgument(0), y, call.getArgument(2), y == 63 ? Material.STONE : y == 64 ? Material.WITHER_ROSE : Material.AIR);
                when(block.isPassable()).thenReturn(y != 63);
                return block;
            }).when(world).getBlockAt(anyInt(), anyInt(), anyInt());
            assertEquals(builtIn, checker.findSafe(profile, rules, 1, 1) == null, "wither rose at the feet");
        }
    }

    @Test void biomeNamesComeFromTheirKeysSoDatapackBiomesCanBeListed() {
        assertEquals("PLAINS", SafetyRules.biomeName(Biome.PLAINS));
        assertEquals("ICE_CAVES", SafetyRules.keyName(NamespacedKey.minecraft("ice_caves")));
        assertEquals("TERRALITH:YELLOWSTONE", SafetyRules.keyName(new NamespacedKey("terralith", "yellowstone")));
        Block ground = block(0, 63, 0, Material.STONE);
        assertFalse(new SafetyRules(true, true, 0, 0, 8, true, Set.of(), Set.of("PLAINS"), Set.of()).biomeAllowed(ground));
        assertTrue(new SafetyRules(true, true, 0, 0, 8, true, Set.of(), Set.of("OCEAN"), Set.of()).biomeAllowed(ground));
        clearInvocations(ground);
        assertTrue(new SafetyRules(true, true, 0, 0, 8, true, Set.of(), Set.of(), Set.of()).biomeAllowed(ground));
        verify(ground, never()).getBiome();
    }

    /** Chunk loads that stay open until the test completes them. */
    private MockedConstruction<ChunkLoader> pendingLoaders(List<CompletableFuture<Chunk>> loads) {
        return mockConstruction(ChunkLoader.class, (mock, context) -> {
            when(mock.load(any(), anyInt(), anyInt())).thenAnswer(call -> next(loads));
            when(mock.loadInBackground(any(), anyInt(), anyInt())).thenAnswer(call -> next(loads));
        });
    }

    private static CompletableFuture<Chunk> next(List<CompletableFuture<Chunk>> loads) {
        CompletableFuture<Chunk> future = new CompletableFuture<>();
        loads.add(future);
        return future;
    }

    /** Folia 26.x releases a loaded chunk before the next tick; the final check must bring it back instead of refusing it. */
    @Test void finalCheckHoldsTheChunkFoliaReleased() {
        World folia = mock(World.class);
        LocationFinder.holdLoaded(folia, 12, -7);
        verify(folia).getChunkAt(12, -7);
        World loaded = mock(World.class);
        when(loaded.isChunkLoaded(12, -7)).thenReturn(true);
        LocationFinder.holdLoaded(loaded, 12, -7);
        verify(loaded, never()).getChunkAt(anyInt(), anyInt());
    }
}
