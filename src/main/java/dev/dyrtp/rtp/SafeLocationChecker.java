package dev.dyrtp.rtp;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.Waterlogged;

public class SafeLocationChecker {

    /** Ground that is never safe by its name: leaves, water and lava kinds. Worked out once instead of per block. */
    private static final java.util.Set<Material> UNSAFE_GROUND_NAMES = materials(name -> name.endsWith("_LEAVES") || name.contains("WATER") || name.contains("LAVA"));
    /** Space that is never safe by its name: water, lava and fire kinds. */
    private static final java.util.Set<Material> UNSAFE_SPACE_NAMES = materials(name -> name.contains("WATER") || name.contains("LAVA") || fire(name));
    /**
     * Ground that hurts or drops a player and is not in the default blacklist. Names a server does not have are skipped, so
     * the same JAR loads on 1.20 and 26.4.1: brittle ice breaks underfoot, icicles and sulfur spikes hurt, potent sulfur
     * makes nauseous gas and geysers, a big dripleaf tilts.
     */
    private static final java.util.Set<Material> HAZARD_GROUND = named("BRITTLE_ICE", "ICICLE", "SULFUR_SPIKE", "POTENT_SULFUR",
            "POINTED_DRIPSTONE", "BIG_DRIPLEAF");
    /** Blocks a player must not stand in: they hurt or send the player to another world. */
    private static final java.util.Set<Material> HAZARD_SPACE = named("WITHER_ROSE", "NETHER_PORTAL", "END_PORTAL", "END_GATEWAY",
            "ICICLE", "SULFUR_SPIKE", "POTENT_SULFUR");
    /** The eight directions checked around a landing spot, scaled by the configured radius. */
    private static final int[][] DIRECTIONS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};

    /**
     * Per material: 0 not known yet, 1 its block data can never be waterlogged, 2 it can. getBlockData() copies the
     * block's state on every call, so it is only asked for kinds that can hold water (stairs, slabs, fences...).
     * Benign races: two threads may both work out the same answer.
     */
    private static final byte[] WATERLOGGABLE = new byte[Material.values().length];

    private static java.util.Set<Material> materials(java.util.function.Predicate<String> test) {
        java.util.Set<Material> out = java.util.EnumSet.noneOf(Material.class);
        for (Material material : Material.values()) if (test.test(material.name())) out.add(material);
        return out;
    }

    /** FIRE, SOUL_FIRE and campfires; FIREFLY_BUSH (1.21.5) only shares the letters. */
    static boolean fire(String name) {
        return name.equals("FIRE") || name.endsWith("_FIRE") || name.endsWith("CAMPFIRE");
    }

    private static java.util.Set<Material> named(String... names) {
        return materials(java.util.Set.of(names)::contains);
    }

    public boolean isSafeAt(WorldProfile profile, SafetyRules rules, Location target) {
        World world = profile.world();
        if (target.getWorld() == null || !world.equals(target.getWorld())
                || !Double.isFinite(target.getX()) || !Double.isFinite(target.getY()) || !Double.isFinite(target.getZ())
                || !world.getWorldBorder().isInside(target)) {
            return false;
        }
        int groundY = target.getBlockY() - 1;
        Block ground = world.getBlockAt(target.getBlockX(), groundY, target.getBlockZ());
        if (validLanding(profile, rules, ground) == null || target.getY() != groundY + 1.0D) {
            return false;
        }
        if (rules.requireHeadRoom()) {
            int minX = (int) Math.floor(target.getX() - 0.3D);
            int maxX = (int) Math.floor(target.getX() + 0.3D);
            int minZ = (int) Math.floor(target.getZ() - 0.3D);
            int maxZ = (int) Math.floor(target.getZ() + 0.3D);
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    if ((x >> 4 != target.getBlockX() >> 4 || z >> 4 != target.getBlockZ() >> 4)
                            && !world.isChunkLoaded(x >> 4, z >> 4)) {
                        return false;
                    }
                    if (!safeSpace(rules, world.getBlockAt(x, target.getBlockY(), z))
                            || !safeSpace(rules, world.getBlockAt(x, target.getBlockY() + 1, z))) {
                        return false;
                    }
                }
            }
        }
        if (world.getEnvironment() != World.Environment.NETHER
                && (rules.surfaceOnly() || rules.requireNaturalSkyAccess())
                && surfaceY(world, target.getBlockX(), target.getBlockZ()) != groundY) {
            return false;
        }
        return !rules.surfaceOnly() || world.getEnvironment() == World.Environment.NETHER
                || !tooDeepComparedToNearbySurface(profile, rules, ground);
    }

    public Location findSafe(WorldProfile profile, SafetyRules rules, int x, int z) {
        World world = profile.world();
        if (!world.getWorldBorder().isInside(new Location(world, x + 0.5D, 64.0D, z + 0.5D))) {
            return null;
        }
        return findSafeInsideBorder(profile, rules, x, z);
    }

    /** Like findSafe, for a column the caller already found inside the world border. */
    Location findSafeInsideBorder(WorldProfile profile, SafetyRules rules, int x, int z) {
        World world = profile.world();
        if (world.getEnvironment() == World.Environment.NETHER) {
            return findNether(profile, rules, x, z);
        }
        return findSurface(profile, rules, x, z);
    }

    private Location findSurface(WorldProfile profile, SafetyRules rules, int x, int z) {
        World world = profile.world();
        int surfaceY = surfaceY(world, x, z);
        if (surfaceY + 1 < profile.minY() || surfaceY + 1 > profile.maxY()) {
            return null;
        }

        Block ground = world.getBlockAt(x, surfaceY, z);
        Location safe = validLanding(profile, rules, ground);
        if (safe == null) {
            return null;
        }
        if (rules.surfaceOnly() && tooDeepComparedToNearbySurface(profile, rules, ground)) {
            return null;
        }
        return safe;
    }

    /**
     * Scans the column upwards with a sliding window: every block is fetched once instead of three times, and the full
     * landing check only runs where solid ground has two free blocks above it. The scan ends at the bedrock roof (the
     * world's logical height, 128 in the Nether): the 128 empty blocks above it hold no landing spot. A world whose min-y
     * lies above the roof is scanned to its max-y.
     */
    private Location findNether(WorldProfile profile, SafetyRules rules, int x, int z) {
        World world = profile.world();
        int first = profile.minY() + 1;
        int last = profile.maxY() - 1;
        int roof = world.getLogicalHeight();
        if (roof > first) last = Math.min(last, roof - 1);
        if (first > last) return null;
        Block ground = world.getBlockAt(x, first - 1, z);
        Block feet = world.getBlockAt(x, first, z);
        for (int y = first; y <= last; y++) {
            Block head = world.getBlockAt(x, y + 1, z);
            if (ground != null && feet != null && head != null && quickOpen(feet) && quickOpen(head)) {
                Location safe = validLanding(profile, rules, ground);
                if (safe != null) {
                    return safe;
                }
            }
            ground = feet;
            feet = head;
        }
        return null;
    }

    /** A cheap first look: air or passable. The full rules are applied by validLanding. */
    private static boolean quickOpen(Block block) {
        Material material = block.getType();
        return material == null || material.isAir() || block.isPassable();
    }

    private Location validLanding(WorldProfile profile, SafetyRules rules, Block ground) {
        int y = ground.getY() + 1;
        if (y < profile.minY() || y > profile.maxY()
                || ground.getY() < profile.world().getMinHeight() || y + 1 >= profile.world().getMaxHeight()) {
            return null;
        }
        if (unsafeGround(rules, ground)) {
            return null;
        }
        if (!rules.biomeAllowed(ground)) {
            return null;
        }
        Block feet = ground.getWorld().getBlockAt(ground.getX(), y, ground.getZ());
        Block head = ground.getWorld().getBlockAt(ground.getX(), y + 1, ground.getZ());
        if (rules.requireHeadRoom() && (!safeSpace(rules, feet) || !safeSpace(rules, head))) {
            return null;
        }
        return new Location(ground.getWorld(), ground.getX() + 0.5D, y, ground.getZ() + 0.5D);
    }

    private boolean unsafeGround(SafetyRules rules, Block block) {
        Material material = block.getType();
        if (material == null || !material.isSolid() || rules.blacklisted(material) || UNSAFE_GROUND_NAMES.contains(material)
                || rules.builtInHazards() && HAZARD_GROUND.contains(material)) {
            return true;
        }
        return waterlogged(block, material);
    }

    private boolean safeSpace(SafetyRules rules, Block block) {
        Material material = block.getType();
        if (material == null) return false;
        if (UNSAFE_SPACE_NAMES.contains(material) || rules.blacklisted(material)
                || rules.builtInHazards() && HAZARD_SPACE.contains(material)) {
            return false;
        }
        // Air holds no water and needs no block data.
        if (material.isAir()) return true;
        if (waterlogged(block, material)) {
            return false;
        }
        return block.isPassable();
    }

    static boolean waterlogged(Block block, Material material) {
        int index = material.ordinal();
        byte known = index < WATERLOGGABLE.length ? WATERLOGGABLE[index] : 0;
        if (known == 1) return false;
        Object data = block.getBlockData();
        boolean can = data instanceof Waterlogged;
        if (known == 0 && index < WATERLOGGABLE.length && data != null) WATERLOGGABLE[index] = can ? (byte) 2 : (byte) 1;
        return can && ((Waterlogged) data).isWaterlogged();
    }

    private int surfaceY(World world, int x, int z) {
        return world.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES);
    }

    private boolean tooDeepComparedToNearbySurface(WorldProfile profile, SafetyRules rules, Block ground) {
        int radius = rules.nearbySurfaceRadius();
        int maxDrop = rules.maxNearbySurfaceDrop();
        if (radius == 0 || maxDrop == 0) {
            return false;
        }
        World world = profile.world();
        int groundY = ground.getY();
        for (int[] direction : DIRECTIONS) {
            int nearbyX = ground.getX() + direction[0] * radius;
            int nearbyZ = ground.getZ() + direction[1] * radius;
            if (!world.isChunkLoaded(nearbyX >> 4, nearbyZ >> 4)) {
                return true;
            }
            int nearbyY = surfaceY(world, nearbyX, nearbyZ);
            if (nearbyY - groundY > maxDrop) {
                return true;
            }
        }
        return false;
    }
}
