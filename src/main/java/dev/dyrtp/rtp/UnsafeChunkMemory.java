package dev.dyrtp.rtp;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Chunks whose sampled columns were all unsafe terrain (ocean, lava, leaves, water...), remembered for a while across
 * searches so the next search does not load them again. Only plain terrain rejections are remembered, never claims,
 * distances or players, and never the result of a biome search. Bounded by rtp.search.remember-unsafe-chunks entries;
 * a reload forgets everything. Thread-safe: on Folia searches check chunks from several region threads.
 */
public final class UnsafeChunkMemory {
    /** How long a chunk stays remembered; terrain rarely changes faster than this. */
    static final long LIFETIME_MILLIS = 10L * 60L * 1000L;

    private final Map<UUID, Map<Long, Long>> worlds = new ConcurrentHashMap<>();

    public boolean isUnsafe(UUID world, int chunkX, int chunkZ) {
        Map<Long, Long> chunks = worlds.get(world);
        if (chunks == null) return false;
        long key = key(chunkX, chunkZ);
        Long expires = chunks.get(key);
        if (expires == null) return false;
        if (expires < System.currentTimeMillis()) {
            chunks.remove(key, expires);
            return false;
        }
        return true;
    }

    public void remember(UUID world, int chunkX, int chunkZ, int limit) {
        if (limit <= 0) return;
        Map<Long, Long> chunks = worlds.computeIfAbsent(world, id -> new ConcurrentHashMap<>());
        if (chunks.size() >= limit) {
            long now = System.currentTimeMillis();
            chunks.values().removeIf(expires -> expires < now);
            if (chunks.size() >= limit) chunks.clear();
        }
        chunks.put(key(chunkX, chunkZ), System.currentTimeMillis() + LIFETIME_MILLIS);
    }

    public int size() {
        int total = 0;
        for (Map<Long, Long> chunks : worlds.values()) total += chunks.size();
        return total;
    }

    /** Drops one world's chunks, for example when it is unloaded and may come back with new terrain. */
    public void forget(UUID world) {
        worlds.remove(world);
    }

    public void clear() {
        worlds.clear();
    }

    private static long key(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) ^ (chunkZ & 0xffffffffL);
    }
}
