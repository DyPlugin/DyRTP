package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import dev.dyrtp.platform.Scheduler;
import dev.dyrtp.protection.ProtectionSnapshot;
import dev.dyrtp.protection.ProtectionService;
import dev.dyrtp.util.ConfigCache;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

public class LocationFinder {

    private static final double[] NO_PLAYERS = new double[0];

    private final DyRTP plugin;
    private final ProtectionService protection;
    private final ChunkLoader chunkLoader;
    private final SafeLocationChecker safeLocationChecker;
    private final Set<CompletableFuture<SearchResult>> searches = ConcurrentHashMap.newKeySet();
    /** Searches for ready spots. They never use up a player's place under max-concurrent-searches. */
    private final Set<CompletableFuture<SearchResult>> backgroundSearches = ConcurrentHashMap.newKeySet();
    private final UnsafeChunkMemory memory = new UnsafeChunkMemory();
    private final RecentDestinations recent;

    public LocationFinder(DyRTP plugin, ProtectionService protection) {
        this.plugin = plugin;
        this.protection = protection;
        this.chunkLoader = new ChunkLoader(plugin);
        this.safeLocationChecker = new SafeLocationChecker();
        this.recent = new RecentDestinations(plugin);
    }

    public CompletableFuture<SearchResult> find(World world, Location origin) {
        return find(world, origin, null);
    }

    /** A search nobody waits for (ready spots): normal chunk priority, and its own place next to the players' searches. */
    public CompletableFuture<SearchResult> findInBackground(World world) {
        return start(world, null, null, profile -> profile, true);
    }

    /** Remembers where a player was sent, for rtp.safety.avoid-recent-radius. */
    public void remember(Location destination) {
        recent.add(destination);
    }

    /** True when a place is too close to one of the last destinations; always false while avoid-recent-radius is 0. */
    public boolean nearRecent(Location place) {
        int radius = recent.radius();
        return radius > 0 && place.getWorld() != null
                && nearPlayer(recent.positions(place.getWorld().getUID()), place.getX(), place.getZ(), radius);
    }

    /** Forgets what was learned about a world: it was unloaded and may come back with other terrain. */
    public void forget(World world) {
        memory.forget(world.getUID());
        recent.forget(world.getUID());
    }

    /** Chunks remembered as unsafe terrain across searches. */
    public UnsafeChunkMemory memory() {
        return memory;
    }

    /** Settings may have changed: remembered terrain no longer applies. */
    public void clearMemory() {
        memory.clear();
    }

    /** Searches for a safe spot; with a biome, only that biome qualifies and the biome attempt limit applies. */
    public CompletableFuture<SearchResult> find(World world, Location origin, String biome) {
        return find(world, origin, biome, 0);
    }

    /** maxRadius above 0 replaces the world's farthest distance for this search (dyrtp.radius.<blocks>). */
    public CompletableFuture<SearchResult> find(World world, Location origin, String biome, int maxRadius) {
        return start(world, origin, biome, profile -> profile.withMaxRadius(maxRadius), false);
    }

    /** Searches between two distances from the world's center, for /rtp near and /rtp far. */
    public CompletableFuture<SearchResult> findBetween(World world, Location origin, int minRadius, int maxRadius) {
        return start(world, origin, null, profile -> profile.withRadii(minRadius, maxRadius), false);
    }

    private CompletableFuture<SearchResult> start(World world, Location origin, String biome, UnaryOperator<WorldProfile> shape,
                                                  boolean background) {
        CompletableFuture<SearchResult> future = new CompletableFuture<>();
        runMain(() -> {
            try {
                FileConfiguration config = plugin.getConfig();
                int maximum = Math.max(1, Math.min(64, config.getInt("rtp.search.max-concurrent-searches", 16)));
                Set<CompletableFuture<SearchResult>> running = background ? backgroundSearches : searches;
                if (running.size() >= maximum || !plugin.isEnabled()) {
                    // Not a failed search: the server is already running as many searches as allowed.
                    future.complete(new SearchResult(null, 0, true));
                    return;
                }
                running.add(future);
                future.whenComplete((result, error) -> running.remove(future));
                WorldProfile profile = shape.apply(WorldProfile.load(plugin, world));
                SearchState state = new SearchState(profile, SafetyRules.load(plugin, profile).withBiome(biome), protection.snapshot(), origin, future);
                state.maxAttempts = biome == null
                        ? Math.max(1, config.getInt("rtp.search.max-attempts", 160))
                        : Math.max(1, Math.min(10000, config.getInt("biome-selection.max-attempts", 1000)));
                // Read once per search instead of once per batch.
                state.batchSize = Math.max(1, Math.min(64, config.getInt("rtp.search.batch-size", 24)));
                state.preferLoadedChunks = config.getBoolean("rtp.search.prefer-loaded-chunks", true);
                state.waitForPreload = config.getBoolean("rtp.search.wait-for-preload", false);
                state.avoidPlayersRadius = avoidPlayersRadius();
                state.background = background;
                // A Nether column fails far more often than a surface column, and loading another chunk costs the most.
                state.columnsPerChunk = Math.max(1, Math.min(16, world.getEnvironment() == World.Environment.NETHER
                        ? config.getInt("rtp.search.nether-columns-per-chunk", 8)
                        : config.getInt("rtp.search.columns-per-chunk", 4)));
                state.recentRadius = recent.radius();
                if (state.recentRadius > 0) state.recent = recent.positions(state.worldId);
                // A biome search rejects good terrain of other biomes; it must not teach plain searches anything.
                state.memoryLimit = biome == null ? Math.max(0, Math.min(100_000, config.getInt("rtp.search.remember-unsafe-chunks", 4096))) : 0;
                if (state.worldId == null) state.memoryLimit = 0;
                if (state.avoidPlayersRadius > 0) state.players = playerPositions(world, origin);
                long timeout = Math.max(1, Math.min(300, biome == null
                        ? config.getLong("rtp.search.timeout-seconds", 30)
                        : config.getLong("biome-selection.timeout-seconds", 60)));
                future.orTimeout(timeout, TimeUnit.SECONDS);
                logSlowSearch(state, config.getInt("rtp.search.slow-log-ms", 0));
                attemptSafely(state);
            } catch (RuntimeException error) {
                future.completeExceptionally(error);
            }
        });
        return future;
    }

    /** A queued spot: its chunk is loaded first, then it is handed out like a search result with zero attempts. */
    public CompletableFuture<SearchResult> ready(Location spot) {
        return chunkLoader.load(spot.getWorld(), spot.getBlockX() >> 4, spot.getBlockZ() >> 4)
                .thenApply(chunk -> new SearchResult(spot, 0));
    }

    /**
     * Folia's final check after a warmup: no chunk ticket is kept there during the warmup, so the destination chunk may
     * have unloaded. It is loaded again first and then checked on its own region thread.
     */
    public CompletableFuture<Boolean> checkLoaded(Location target, Location origin) {
        return chunkLoader.load(target.getWorld(), target.getBlockX() >> 4, target.getBlockZ() >> 4)
                .thenCompose(chunk -> plugin.scheduler().supplyAt(target, () -> {
                    holdLoaded(target.getWorld(), target.getBlockX() >> 4, target.getBlockZ() >> 4);
                    return isSafeNow(target, origin);
                }));
    }

    /**
     * Folia 26.x releases an asynchronously loaded chunk before the next tick of its region, so the final check saw an
     * unloaded chunk and refused every place. The thread that owns the region may load it again at once, from memory.
     */
    static void holdLoaded(World world, int chunkX, int chunkZ) {
        if (!world.isChunkLoaded(chunkX, chunkZ)) world.getChunkAt(chunkX, chunkZ);
    }

    /** Fresh checks on the server thread; never trusts the search's claim cache. */
    public boolean isSafeNow(Location target, Location origin) {
        if (!Bukkit.isPrimaryThread() || target == null || target.getWorld() == null) {
            return false;
        }
        try {
            World world = target.getWorld();
            if (ConfigCache.stringSet(plugin.getConfig(), "rtp.disabled-worlds").contains(world.getName())) return false;
            if (!world.isChunkLoaded(target.getBlockX() >> 4, target.getBlockZ() >> 4)) {
                return false;
            }
            WorldProfile profile = WorldProfile.load(plugin, world);
            SafetyRules rules = SafetyRules.load(plugin, profile);
            if (!safeLocationChecker.isSafeAt(profile, rules, target) || protection.isLocationProtected(target)) {
                return false;
            }
            if (origin != null && world.equals(origin.getWorld())) {
                double dx = target.getX() - origin.getX();
                double dz = target.getZ() - origin.getZ();
                if (dx * dx + dz * dz < (double) rules.minDistanceFromCurrent() * rules.minDistanceFromCurrent()) {
                    return false;
                }
            }
            int avoid = avoidPlayersRadius();
            return avoid <= 0 || !nearPlayer(playerPositions(world, origin), target.getX(), target.getZ(), avoid);
        } catch (RuntimeException error) {
            return false;
        }
    }

    private void attemptSafely(SearchState state) {
        try {
            attemptBatch(state);
        } catch (RuntimeException error) {
            state.future.completeExceptionally(error);
        }
    }

    private void attemptBatch(SearchState state) {
        if (state.future.isDone() || state.completing || state.inFlight > 0 || !plugin.isEnabled()) {
            return;
        }

        int maxAttempts = state.maxAttempts;
        int batchSize = state.batchSize;
        World world = state.profile.world();
        WorldBorder border = world.getWorldBorder();
        Area area = area(state.profile, border);
        state.area = area;
        UUID worldId = state.worldId;
        // One reusable point for the border check instead of a new Location per candidate.
        Location probe = state.probe;
        int launched = 0;

        while (launched < batchSize && state.attempts < maxAttempts && !state.future.isDone() && !state.completing) {
            Candidate candidate = candidate(area);
            state.attempts++;
            launched++;
            int chunkX = candidate.x >> 4;
            int chunkZ = candidate.z >> 4;

            probe.setX(candidate.x + 0.5D);
            probe.setZ(candidate.z + 0.5D);
            if (!border.isInside(probe)) {
                continue;
            }

            // Too close to another player: rejected before any chunk is loaded or protection is asked.
            if (state.avoidPlayersRadius > 0
                    && nearPlayer(state.players, candidate.x + 0.5D, candidate.z + 0.5D, state.avoidPlayersRadius)) {
                continue;
            }

            // Keeping away from recent destinations is a preference: the second half of the attempts ignores it.
            if (state.recentRadius > 0 && state.attempts <= Math.max(1, maxAttempts / 2)
                    && nearPlayer(state.recent, candidate.x + 0.5D, candidate.z + 0.5D, state.recentRadius)) {
                continue;
            }

            // Terrain seen as unsafe by an earlier search: skipped without loading the chunk again.
            if (state.memoryLimit > 0 && memory.isUnsafe(worldId, chunkX, chunkZ)) {
                continue;
            }

            if (chunkProtected(state, chunkX, chunkZ)) {
                continue;
            }

            // Folia: a chunk of another region may not be inspected here, so every candidate takes the loader path.
            if (!Scheduler.FOLIA && state.preferLoadedChunks && world.isChunkLoaded(chunkX, chunkZ)) {
                Location safe = checkCandidate(state, candidate);
                if (safe != null) {
                    completeFound(state, safe);
                    return;
                }
                continue;
            }

            state.inFlight++;
            Location owner = new Location(world, candidate.x + 0.5D, 64, candidate.z + 0.5D);
            state.chunkLoads++;
            long asked = System.nanoTime();
            // True while load(...) is still on the stack: a chunk that was ready at once completes inline.
            boolean[] inline = {true};
            (state.background ? chunkLoader.loadInBackground(world, chunkX, chunkZ) : chunkLoader.load(world, chunkX, chunkZ)).whenComplete((chunk, throwable) ->
                    // The candidate is checked on the thread that owns it; the search continues on the main or global thread.
                    plugin.scheduler().runAt(owner, () -> {
                        state.inFlight--;
                        state.waitNanos += System.nanoTime() - asked;
                        if (state.future.isDone() || state.completing || !plugin.isEnabled()) {
                            return;
                        }
                        if (throwable != null) {
                            continueSearch(state, maxAttempts);
                            return;
                        }
                        try {
                            Location safe = checkCandidate(state, candidate);
                            if (safe != null) {
                                completeFound(state, safe);
                            } else if (!inline[0] && !Scheduler.FOLIA && state.withoutTick < 16 && state.attempts < maxAttempts) {
                                // The chunk came in between two ticks: ask for the next one now instead of up to 50 ms later.
                                state.withoutTick++;
                                attemptSafely(state);
                            } else {
                                continueSearch(state, maxAttempts);
                            }
                        } catch (RuntimeException error) {
                            state.future.completeExceptionally(error);
                        }
                    }));
            inline[0] = false;
            // Check this candidate before generating another chunk. The batch budget
            // still bounds cheap checks of loaded or rejected candidates per tick.
            return;
        }

        if (state.inFlight == 0) {
            continueSearch(state, maxAttempts);
        }
    }

    private void continueSearch(SearchState state, int maxAttempts) {
        if (state.future.isDone() || state.inFlight > 0) {
            return;
        }
        if (state.attempts >= maxAttempts) {
            state.future.complete(new SearchResult(null, state.attempts, false, state.timing()));
            return;
        }
        state.withoutTick = 0;
        if (Scheduler.FOLIA) plugin.scheduler().runGlobal(() -> attemptSafely(state));
        else plugin.getServer().getScheduler().runTask(plugin, () -> attemptSafely(state));
    }

    /**
     * Checks the candidate column and, when it fails, a few more random columns of the same chunk: the chunk is loaded
     * already, so these checks are cheap compared with loading another chunk. A chunk whose planned columns were all
     * checked and all unsafe terrain is remembered, so later searches skip it without loading it.
     */
    private Location checkCandidate(SearchState state, Candidate candidate) {
        long started = System.nanoTime();
        try {
            return checkColumns(state, candidate);
        } finally {
            state.checkNanos += System.nanoTime() - started;
        }
    }

    private Location checkColumns(SearchState state, Candidate candidate) {
        // The world border was checked when the candidate was picked.
        boolean onlyTerrain = true;
        Location safe = safeLocationChecker.findSafeInsideBorder(state.profile, state.rules, candidate.x, candidate.z);
        if (safe != null) {
            Location accepted = accept(state, safe);
            if (accepted != null) return accepted;
            onlyTerrain = false;
        }
        int chunkX = candidate.x >> 4;
        int chunkZ = candidate.z >> 4;
        int extra = state.columnsPerChunk - 1;
        Area area = state.area;
        if (extra > 0 && area != null) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            World world = state.profile.world();
            WorldBorder border = world.getWorldBorder();
            Location probe = new Location(world, 0, 64, 0);
            for (int i = 0; i < extra; i++) {
                int x = (chunkX << 4) + random.nextInt(16);
                int z = (chunkZ << 4) + random.nextInt(16);
                // A skipped column says nothing about the terrain: a chunk at the edge of /rtp near may be fine for /rtp.
                if (!area.contains(x, z)) {
                    onlyTerrain = false;
                    continue;
                }
                probe.setX(x + 0.5D);
                probe.setZ(z + 0.5D);
                if (border != null && !border.isInside(probe)
                        || state.avoidPlayersRadius > 0 && nearPlayer(state.players, x + 0.5D, z + 0.5D, state.avoidPlayersRadius)) {
                    onlyTerrain = false;
                    continue;
                }
                Location spot = safeLocationChecker.findSafeInsideBorder(state.profile, state.rules, x, z);
                if (spot == null) continue;
                Location accepted = accept(state, spot);
                if (accepted != null) return accepted;
                onlyTerrain = false;
            }
        }
        if (onlyTerrain && state.memoryLimit > 0) memory.remember(state.worldId, chunkX, chunkZ, state.memoryLimit);
        return null;
    }

    private Location accept(SearchState state, Location safe) {
        if (tooCloseToOrigin(state, safe)) return null;
        return state.protection.isLocationProtected(safe) ? null : safe;
    }

    private void completeFound(SearchState state, Location safe) {
        state.completing = true;
        if (!state.waitForPreload) {
            state.future.complete(new SearchResult(safe, state.attempts, false, state.timing()));
            chunkLoader.preload(safe.getWorld(), safe.getBlockX() >> 4, safe.getBlockZ() >> 4, false);
            return;
        }
        chunkLoader.preload(safe.getWorld(), safe.getBlockX() >> 4, safe.getBlockZ() >> 4, !state.background)
                .whenComplete((ignored, preloadError) -> runMain(() -> {
                    if (!state.future.isDone()) {
                        state.future.complete(new SearchResult(safe, state.attempts, false, state.timing()));
                    }
                }));
    }

    /** With rtp.search.slow-log-ms above 0, one console line for every search that takes at least that long. */
    private void logSlowSearch(SearchState state, int limit) {
        if (limit <= 0) return;
        state.future.whenComplete((result, error) -> {
            SearchTiming timing = state.timing();
            if (timing.totalMillis() < limit) return;
            String outcome = result != null && result.location() != null ? "found" : error == null ? "nothing found"
                    : error instanceof java.util.concurrent.TimeoutException ? "timed out" : "cancelled";
            plugin.getLogger().info("RTP search in " + state.profile.world().getName() + (state.background ? " (ready spot)" : "")
                    + ": " + timing.totalMillis() + " ms, " + state.attempts + " attempts, " + timing.chunkLoads()
                    + " chunk loads (" + timing.waitMillis() + " ms waiting), " + timing.checkMillis() + " ms checking blocks, " + outcome + ".");
        });
    }

    private boolean chunkProtected(SearchState state, int chunkX, int chunkZ) {
        long key = (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
        Boolean cached = state.chunkProtectionCache.get(key);
        if (cached != null) {
            return cached;
        }
        boolean protectedChunk = state.protection.isChunkProtected(state.profile.world(), chunkX, chunkZ);
        state.chunkProtectionCache.put(key, protectedChunk);
        return protectedChunk;
    }

    private void runMain(Runnable runnable) {
        plugin.scheduler().runMain(runnable);
    }

    /** Center and distances for one batch: the world border is read once per batch, not three times per candidate. */
    private record Area(double centerX, double centerZ, int minRadius, int maxRadius, boolean circle) {
        /** True when the column lies between the two distances of this area. */
        boolean contains(int x, int z) {
            double dx = x - centerX;
            double dz = z - centerZ;
            if (circle) {
                double distance = dx * dx + dz * dz;
                return distance >= (double) minRadius * minRadius && distance <= (double) maxRadius * maxRadius;
            }
            double edge = Math.max(Math.abs(dx), Math.abs(dz));
            return edge >= minRadius && edge <= maxRadius;
        }
    }

    private static Area area(WorldProfile profile, WorldBorder border) {
        double centerX = profile.centerX();
        double centerZ = profile.centerZ();
        int minRadius = profile.minRadius();
        int maxRadius = profile.maxRadius();
        if (profile.useWorldBorder()) {
            Location center = border.getCenter();
            centerX = center.getX();
            centerZ = center.getZ();
            int borderRadius = Math.max(1, (int) Math.floor(border.getSize() / 2.0D) - 2);
            maxRadius = Math.min(maxRadius, Math.max(minRadius + 1, borderRadius));
        }
        return new Area(centerX, centerZ, minRadius, Math.max(minRadius + 1, maxRadius), "circle".equalsIgnoreCase(profile.shape()));
    }

    private Candidate candidate(Area area) {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        double centerX = area.centerX();
        double centerZ = area.centerZ();
        int minRadius = area.minRadius();
        int maxRadius = area.maxRadius();
        int x;
        int z;

        if (area.circle()) {
            double minSquared = (double) minRadius * (double) minRadius;
            double maxSquared = (double) maxRadius * (double) maxRadius;
            double radius = Math.sqrt(random.nextDouble(minSquared, maxSquared + 1.0D));
            double angle = random.nextDouble(0, Math.PI * 2.0D);
            x = (int) Math.round(centerX + Math.cos(angle) * radius);
            z = (int) Math.round(centerZ + Math.sin(angle) * radius);
        } else {
            int dx;
            int dz;
            int tries = 0;
            do {
                dx = random.nextInt(-maxRadius, maxRadius + 1);
                dz = random.nextInt(-maxRadius, maxRadius + 1);
                tries++;
            } while (Math.max(Math.abs(dx), Math.abs(dz)) < minRadius && tries < 24);
            if (Math.max(Math.abs(dx), Math.abs(dz)) < minRadius) {
                int edge = random.nextInt(4);
                int side = random.nextBoolean() ? 1 : -1;
                int offset = random.nextInt(-maxRadius, maxRadius + 1);
                if (edge == 0) {
                    dx = side * minRadius;
                    dz = offset;
                } else if (edge == 1) {
                    dx = side * maxRadius;
                    dz = offset;
                } else if (edge == 2) {
                    dx = offset;
                    dz = side * minRadius;
                } else {
                    dx = offset;
                    dz = side * maxRadius;
                }
            }
            x = (int) Math.round(centerX + dx);
            z = (int) Math.round(centerZ + dz);
        }

        return new Candidate(x, z);
    }

    private boolean tooCloseToOrigin(SearchState state, Location location) {
        if (state.origin == null || state.origin.getWorld() == null || location.getWorld() == null) {
            return false;
        }
        if (!state.origin.getWorld().equals(location.getWorld())) {
            return false;
        }
        int minDistance = state.rules.minDistanceFromCurrent();
        if (minDistance <= 0) {
            return false;
        }
        double dx = state.origin.getX() - location.getX();
        double dz = state.origin.getZ() - location.getZ();
        return (dx * dx) + (dz * dz) < (double) minDistance * (double) minDistance;
    }

    private int avoidPlayersRadius() {
        return Math.max(0, plugin.getConfig().getInt("rtp.safety.avoid-players-radius", 0));
    }

    /**
     * Positions (x, z pairs) of the players in a world that a destination keeps away from. Spectators are left out,
     * and so is the player asking: whoever stands within two blocks of where the request started.
     */
    static double[] playerPositions(World world, Location origin) {
        try {
            List<Player> players = world.getPlayers();
            if (players == null || players.isEmpty()) return NO_PLAYERS;
            double[] out = new double[players.size() * 2];
            int size = 0;
            boolean sameWorld = origin != null && world.equals(origin.getWorld());
            for (Player player : players) {
                if (player.getGameMode() == GameMode.SPECTATOR) continue;
                Location at = player.getLocation();
                if (at == null) continue;
                if (sameWorld) {
                    double dx = at.getX() - origin.getX();
                    double dz = at.getZ() - origin.getZ();
                    if (dx * dx + dz * dz <= 4.0D) continue;
                }
                out[size++] = at.getX();
                out[size++] = at.getZ();
            }
            return size == out.length ? out : Arrays.copyOf(out, size);
        } catch (RuntimeException unavailable) {
            // Keeping away from players is a preference, never a reason to stop RTP.
            return NO_PLAYERS;
        }
    }

    /** True when (x, z) is closer than radius blocks to one of the positions. */
    static boolean nearPlayer(double[] positions, double x, double z, int radius) {
        double limit = (double) radius * radius;
        for (int i = 0; i + 1 < positions.length; i += 2) {
            double dx = positions[i] - x;
            double dz = positions[i + 1] - z;
            if (dx * dx + dz * dz < limit) return true;
        }
        return false;
    }

    private record Candidate(int x, int z) {
    }

    private static class SearchState {
        private final WorldProfile profile;
        private final SafetyRules rules;
        private final ProtectionSnapshot protection;
        private final Location origin;
        private final CompletableFuture<SearchResult> future;
        private final Map<Long, Boolean> chunkProtectionCache = new HashMap<>();
        private final Location probe;
        // On Folia the steps of one search run one after another on different region threads.
        private volatile int attempts;
        private volatile int maxAttempts = 160;
        private volatile int inFlight;
        private volatile boolean completing;
        private volatile int batchSize = 24;
        private volatile boolean preferLoadedChunks = true;
        private volatile boolean waitForPreload;
        private volatile int avoidPlayersRadius;
        private volatile double[] players = NO_PLAYERS;
        private volatile int columnsPerChunk = 1;
        private volatile int memoryLimit;
        private volatile Area area;
        private volatile boolean background;
        private volatile int recentRadius;
        private volatile double[] recent = NO_PLAYERS;
        /** Chunks asked for since the last tick without waiting for the next one. */
        private volatile int withoutTick;
        // One step of a search runs at a time, so plain additions on volatile fields lose nothing.
        private volatile int chunkLoads;
        private volatile long waitNanos;
        private volatile long checkNanos;
        private final long startedAt = System.nanoTime();
        private final UUID worldId;

        private SearchState(WorldProfile profile, SafetyRules rules, ProtectionSnapshot protection, Location origin, CompletableFuture<SearchResult> future) {
            this.profile = profile;
            this.rules = rules;
            this.protection = protection;
            this.origin = origin;
            this.future = future;
            this.probe = new Location(profile.world(), 0, 64, 0);
            this.worldId = profile.world().getUID();
        }

        private SearchTiming timing() {
            return new SearchTiming(chunkLoads, waitNanos / 1_000_000L, checkNanos / 1_000_000L, (System.nanoTime() - startedAt) / 1_000_000L);
        }
    }

    /** busy: no search ran because max-concurrent-searches were already running. timing is null when no search ran. */
    public record SearchResult(Location location, int attempts, boolean busy, SearchTiming timing) {
        public SearchResult(Location location, int attempts, boolean busy) {
            this(location, attempts, busy, null);
        }

        public SearchResult(Location location, int attempts) {
            this(location, attempts, false);
        }
    }
}
