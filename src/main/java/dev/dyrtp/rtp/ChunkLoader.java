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
 * per chunk); with rtp.search.urgent-chunks a player's search asks the server for priority loading. Spigot falls back to
 * a synchronous load on the next tick.
 */
public class ChunkLoader {

    /** Paper's getChunkAtAsync(x, z, generate, urgent), found once at startup. */
    static final boolean PAPER_ASYNC = hasPaperAsync();

    private final DyRTP plugin;

    public ChunkLoader(DyRTP plugin) {
        this.plugin = plugin;
    }

    public CompletableFuture<Chunk> load(World world, int chunkX, int chunkZ) {
        boolean generate = plugin.getConfig().getBoolean("rtp.search.load-chunks", true);
        if (Scheduler.FOLIA) return loadOnFolia(world, chunkX, chunkZ, generate);
        if (world.isChunkLoaded(chunkX, chunkZ)) {
            return CompletableFuture.completedFuture(world.getChunkAt(chunkX, chunkZ));
        }
        if (!generate) {
            return CompletableFuture.failedFuture(new IllegalStateException("Candidate chunk is not loaded and chunk loading is disabled"));
        }
        if (PAPER_ASYNC && plugin.getConfig().getBoolean("rtp.search.prefer-async-chunks", true)) {
            CompletableFuture<Chunk> future = paperLoad(world, chunkX, chunkZ, true);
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
    private CompletableFuture<Chunk> loadOnFolia(World world, int chunkX, int chunkZ, boolean generate) {
        CompletableFuture<Chunk> future = PAPER_ASYNC ? paperLoad(world, chunkX, chunkZ, generate) : null;
        if (future == null) return CompletableFuture.failedFuture(new IllegalStateException("Asynchronous chunk loading is unavailable"));
        return future.thenCompose(chunk -> chunk == null
                ? CompletableFuture.failedFuture(new IllegalStateException("Candidate chunk does not exist"))
                : CompletableFuture.completedFuture(chunk));
    }

    /** Null when the server returned nothing, so the caller can fall back. */
    private CompletableFuture<Chunk> paperLoad(World world, int chunkX, int chunkZ, boolean generate) {
        boolean urgent = plugin.getConfig().getBoolean("rtp.search.urgent-chunks", true);
        try {
            return PaperChunks.load(world, chunkX, chunkZ, generate, urgent);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    public CompletableFuture<Void> preload(World world, int centerChunkX, int centerChunkZ) {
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
                    futures.add(load(world, chunkX, chunkZ));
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
