package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import org.bukkit.Location;
import org.bukkit.World;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The last places DyRTP sent players to, per world, so the next search can keep away from them and players spread out.
 * Off while rtp.safety.avoid-recent-radius is 0. Kept in memory for rtp.safety.avoid-recent-count places per world.
 */
final class RecentDestinations {
    private static final double[] NONE = new double[0];

    private final DyRTP plugin;
    private final Map<UUID, Deque<double[]>> worlds = new ConcurrentHashMap<>();

    RecentDestinations(DyRTP plugin) {
        this.plugin = plugin;
    }

    int radius() {
        return Math.max(0, Math.min(10_000, plugin.getConfig().getInt("rtp.safety.avoid-recent-radius", 0)));
    }

    private int count() {
        return Math.max(1, Math.min(1000, plugin.getConfig().getInt("rtp.safety.avoid-recent-count", 50)));
    }

    void add(Location at) {
        World world = at.getWorld();
        if (radius() == 0 || world == null || world.getUID() == null) return;
        Deque<double[]> places = worlds.computeIfAbsent(world.getUID(), id -> new ArrayDeque<>());
        int limit = count();
        synchronized (places) {
            places.addLast(new double[]{at.getX(), at.getZ()});
            while (places.size() > limit) places.removeFirst();
        }
    }

    /** The remembered places of a world as x, z pairs. */
    double[] positions(UUID world) {
        Deque<double[]> places = world == null ? null : worlds.get(world);
        if (places == null) return NONE;
        synchronized (places) {
            double[] out = new double[places.size() * 2];
            int size = 0;
            for (double[] place : places) {
                out[size++] = place[0];
                out[size++] = place[1];
            }
            return out;
        }
    }

    void forget(UUID world) {
        worlds.remove(world);
    }
}
