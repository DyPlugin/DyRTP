package dev.dyrtp.rtp;

import dev.dyrtp.DyRTP;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;

import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

public record SafetyRules(
        boolean surfaceOnly,
        boolean requireNaturalSkyAccess,
        int minDistanceFromCurrent,
        int nearbySurfaceRadius,
        int maxNearbySurfaceDrop,
        boolean requireHeadRoom,
        Set<String> blacklistedBlocks,
        Set<String> blacklistedBiomes,
        Set<String> allowedBiomes,
        boolean builtInHazards
) {
    /** Biome names in the configuration's spelling. Bukkit's Biome is an enum up to 1.21.2 and an interface after it. */
    private static final Map<Object, String> BIOME_NAMES = new ConcurrentHashMap<>();

    public SafetyRules(boolean surfaceOnly, boolean requireNaturalSkyAccess, int minDistanceFromCurrent, int nearbySurfaceRadius,
                       int maxNearbySurfaceDrop, boolean requireHeadRoom, Set<String> blacklistedBlocks,
                       Set<String> blacklistedBiomes, Set<String> allowedBiomes) {
        this(surfaceOnly, requireNaturalSkyAccess, minDistanceFromCurrent, nearbySurfaceRadius, maxNearbySurfaceDrop,
                requireHeadRoom, blacklistedBlocks, blacklistedBiomes, allowedBiomes, true);
    }

    public static SafetyRules load(DyRTP plugin, WorldProfile profile) {
        return new SafetyRules(
                plugin.getConfig().getBoolean("rtp.safety.surface-only", true),
                plugin.getConfig().getBoolean("rtp.safety.require-natural-sky-access", true),
                Math.max(0, plugin.getConfig().getInt("rtp.safety.min-distance-from-current", 250)),
                Math.max(0, plugin.getConfig().getInt("rtp.safety.nearby-surface-radius", 0)),
                Math.max(0, plugin.getConfig().getInt("rtp.safety.max-nearby-surface-drop", 8)),
                plugin.getConfig().getBoolean("rtp.safety.require-head-room", true),
                // Cached sets: these lists are read for every search and every final check.
                dev.dyrtp.util.ConfigCache.upperSet(plugin.getConfig(), "rtp.safety.blacklisted-blocks"),
                dev.dyrtp.util.ConfigCache.upperSet(plugin.getConfig(), "rtp.safety.blacklisted-biomes"),
                profile.allowedBiomes().isEmpty() ? Set.of() : upperSet(profile.allowedBiomes()),
                plugin.getConfig().getBoolean("rtp.safety.built-in-hazards", true)
        );
    }

    public boolean blacklisted(Material material) {
        return blacklistedBlocks.contains(material.name());
    }

    /**
     * Narrows the search to one biome a player picked. A world's own allowed-biomes list still applies,
     * so a biome outside it can never be found there.
     */
    public SafetyRules withBiome(String biome) {
        if (biome == null || biome.isBlank()) return this;
        String wanted = biome.toUpperCase(Locale.ROOT);
        Set<String> only = allowedBiomes.isEmpty() || allowedBiomes.contains(wanted) ? Set.of(wanted) : Set.of("-");
        return new SafetyRules(surfaceOnly, requireNaturalSkyAccess, minDistanceFromCurrent, nearbySurfaceRadius, maxNearbySurfaceDrop,
                requireHeadRoom, blacklistedBlocks, blacklistedBiomes, only, builtInHazards);
    }

    public boolean biomeAllowed(Block block) {
        if (blacklistedBiomes.isEmpty() && allowedBiomes.isEmpty()) return true;
        String biome = biomeName(block.getBiome());
        return !blacklistedBiomes.contains(biome) && (allowedBiomes.isEmpty() || allowedBiomes.contains(biome));
    }

    /** DESERT for Minecraft's own biomes, NAMESPACE:NAME for biomes of a datapack. */
    static String biomeName(Biome biome) {
        String known = BIOME_NAMES.get(biome);
        if (known != null) return known;
        String name = keyName(((org.bukkit.Keyed) biome).getKey());
        if (BIOME_NAMES.size() > 2048) BIOME_NAMES.clear(); // Datapack reloads make new objects.
        BIOME_NAMES.put(biome, name);
        return name;
    }

    static String keyName(NamespacedKey key) {
        return (NamespacedKey.MINECRAFT.equals(key.getNamespace()) ? key.getKey() : key.toString()).toUpperCase(Locale.ROOT);
    }

    private static Set<String> upperSet(Iterable<String> values) {
        return java.util.stream.StreamSupport.stream(values.spliterator(), false)
                .filter(value -> value != null && !value.isBlank())
                .map(value -> value.toUpperCase(Locale.ROOT))
                .collect(Collectors.toUnmodifiableSet());
    }
}
