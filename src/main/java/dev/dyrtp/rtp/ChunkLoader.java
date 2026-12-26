package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import dev.dyrtp.platform.Scheduler;
import org.bukkit.Chunk;
import org.bukkit.World;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Loads candidate chunks. Paper, Purpur and Folia load them off the server thread through the direct API (no reflection
 * per chunk); with rtp.search.urgent-chunks a waiting player's search asks the server for priority loading. Background
 * work (ready spots, neighbour chunks after a teleport) always loads with normal priority, so it cannot delay a player.
 * Spigot falls back to a synchronous load on the next tick.
 */
public class ChunkLoader {

    /** Paper's getChunkAtAsync(x, z, generate, urgent), found once at startup. */
    static final boolean PAPER_ASYNC = hasPaperAsync();

    private final DyRTP plugin;

    public ChunkLoader(DyRTP plugin) {
        this.plugin = plugin;
    }

    /** Loads a chunk a player is waiting for: with priority when rtp.search.urgent-chunks is on. */
    public CompletableFuture<Chunk> load(World world, int chunkX, int chunkZ) {
        return load(world, chunkX, chunkZ, true);
    }

    /** Loads a chunk nobody is waiting for, with the server's normal priority. */
    public CompletableFuture<Chunk> loadInBackground(World world, int chunkX, int chunkZ) {
        return load(world, chunkX, chunkZ, false);
    }

    private CompletableFuture<Chunk> load(World world, int chunkX, int chunkZ, boolean waiting) {
        boolean generate = plugin.getConfig().getBoolean("rtp.search.load-chunks", true);
        if (Scheduler.FOLIA) return loadOnFolia(world, chunkX, chunkZ, generate, waiting);
        if (world.isChunkLoaded(chunkX, chunkZ)) {
            return CompletableFuture.completedFuture(world.getChunkAt(chunkX, chunkZ));
        }
        if (!generate) {
            return CompletableFuture.failedFuture(new IllegalStateException("Candidate chunk is not loaded and chunk loading is disabled"));
        }
        if (PAPER_ASYNC && plugin.getConfig().getBoolean("rtp.search.prefer-async-chunks", true)) {
            CompletableFuture<Chunk> future = paperLoad(world, chunkX, chunkZ, true, waiting);
            if (future != null) return future;
        }

        CompletableFuture<Chunk> future = new CompletableFuture<>();
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            try {
                future.complete(world.getChunkAt(chunkX, chunkZ));
            } catch (Throwable throwable) {
                future.completeExceptionally(throwable);
            }
        });
        return future;
    }

    /**
     * Folia: chunk state may not be read from another region, so every chunk goes through the asynchronous loader,
     * which returns at once for a loaded chunk. With load-chunks off it only accepts chunks that already exist.
     */
    private CompletableFuture<Chunk> loadOnFolia(World world, int chunkX, int chunkZ, boolean generate, boolean waiting) {
        CompletableFuture<Chunk> future = PAPER_ASYNC ? paperLoad(world, chunkX, chunkZ, generate, waiting) : null;
        if (future == null) return CompletableFuture.failedFuture(new IllegalStateException("Asynchronous chunk loading is unavailable"));
        return future.thenCompose(chunk -> chunk == null
                ? CompletableFuture.failedFuture(new IllegalStateException("Candidate chunk does not exist"))
                : CompletableFuture.completedFuture(chunk));
    }

    /** Null when the server returned nothing, so the caller can fall back. */
    private CompletableFuture<Chunk> paperLoad(World world, int chunkX, int chunkZ, boolean generate, boolean waiting) {
        boolean urgent = waiting && plugin.getConfig().getBoolean("rtp.search.urgent-chunks", true);
        try {
            return PaperChunks.load(world, chunkX, chunkZ, generate, urgent);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    /** Loads the neighbours of a destination; waiting is true only when the teleport waits for them. */
    public CompletableFuture<Void> preload(World world, int centerChunkX, int centerChunkZ, boolean waiting) {
        int radius = Math.max(0, Math.min(8, plugin.getConfig().getInt("rtp.search.preload-radius", 0)));
        if (radius <= 0) {
            return CompletableFuture.completedFuture(null);
        }
        List<CompletableFuture<Chunk>> futures = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                if (dx == 0 && dz == 0) continue; // The destination chunk itself is loaded already.
                int chunkX = centerChunkX + dx;
                int chunkZ = centerChunkZ + dz;
                if (Scheduler.FOLIA || !world.isChunkLoaded(chunkX, chunkZ)) {
                    futures.add(load(world, chunkX, chunkZ, waiting));
                }
            }
        }
        if (futures.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
    }

    private static boolean hasPaperAsync() {
        try {
            World.class.getMethod("getChunkAtAsync", int.class, int.class, boolean.class, boolean.class);
            return true;
        } catch (NoSuchMethodException | LinkageError missing) {
            return false;
        }
    }

    /** Only touched when Paper's method exists, so Spigot never links it. */
    private static final class PaperChunks {
        static CompletableFuture<Chunk> load(World world, int x, int z, boolean generate, boolean urgent) {
            return world.getChunkAtAsync(x, z, generate, urgent);
        }
    }
}
