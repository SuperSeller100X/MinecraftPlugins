package dev.superseller.veltryx.rtp;

import java.util.random.RandomGenerator;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;

/**
 * Inspects a single already-loaded column. Every call must run on the region
 * that owns that column. No neighbouring chunks or synchronous loads are used.
 */
final class RtpColumnSearch {
    enum Mode { SURFACE, NETHER, CAVES }

    // A cave needs a natural ceiling and must be below the visible terrain.
    private static final int CAVE_MIN_DEPTH = 4;
    private static final int CAVE_MAX_CEILING_DISTANCE = 64;
    // The Nether has a natural roof, so sky exposure is not meaningful there.
    // Require an open space, not a two-block-high pocket, below that roof.
    private static final int NETHER_AIR_HEIGHT = 8;
    private static final int NETHER_MAX_FEET_Y = 110;

    // Several columns per already-loaded chunk greatly improve the odds near
    // water, void and broken cave terrain without generating more chunks.
    private static final int COLUMNS_PER_CHUNK = 16;

    private RtpColumnSearch() { }

    static Location findInChunk(World world, int x, int z, Mode mode, RandomGenerator random, RtpSearchArea area) {
        int chunkX = x & ~15, chunkZ = z & ~15;
        int first = ((x & 15) << 4) | (z & 15);
        int stride = random.nextInt(128) * 2 + 1; // odd: no repeats over 256 positions
        int inspected = 0;
        for (int i = 0; i < 256 && inspected < COLUMNS_PER_CHUNK; i++) {
            int index = (first + i * stride) & 255;
            int candidateX = chunkX + (index >> 4), candidateZ = chunkZ + (index & 15);
            if (!area.contains(candidateX, candidateZ)) continue;
            inspected++;
            Location found = find(world, candidateX, candidateZ, mode, random);
            if (found != null) return found;
        }
        return null;
    }

    static Location find(World world, int x, int z, Mode mode, RandomGenerator random) {
        int min = world.getMinHeight();
        int max = world.getMaxHeight(); // exclusive
        if (max - (long) min < 4) return null;
        if (mode == Mode.NETHER) {
            int start = Math.min(NETHER_MAX_FEET_Y, max - NETHER_AIR_HEIGHT);
            for (int y = start; y > min; y--) {
                if (netherSpot(world, x, y, z, min, max)) return at(world, x, y, z);
            }
            return null;
        }

        int top = world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE);
        if (top < min || top >= max) return null;
        if (mode == Mode.SURFACE) {
            // Only consider the actual top block. Never descend to a hidden
            // pocket when the surface is water, lava, a plant or unsafe.
            int y = top + 1;
            return safeBody(world, x, y, z, min, max) ? at(world, x, y, z) : null;
        }

        int start = Math.min(top - CAVE_MIN_DEPTH, max - 2);
        int matches = 0;
        Location chosen = null;
        for (int y = start; y > min; y--) {
            if (caveSpot(world, x, y, z, top, min, max) && random.nextInt(++matches) == 0) {
                // Reservoir sampling avoids always selecting the shallowest cave.
                chosen = at(world, x, y, z);
            }
        }
        return chosen;
    }

    /** Recheck the exact chosen spot just before teleporting. */
    static boolean stillValid(Location location, Mode mode) {
        World world = location.getWorld();
        if (world == null) return false;
        int x = location.getBlockX(), y = location.getBlockY(), z = location.getBlockZ();
        int min = world.getMinHeight(), max = world.getMaxHeight();
        if (mode == Mode.NETHER) return netherSpot(world, x, y, z, min, max);
        int top = world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE);
        if (top < min || top >= max) return false;
        if (mode == Mode.SURFACE) {
            return y == top + 1 && safeBody(world, x, y, z, min, max);
        }
        return caveSpot(world, x, y, z, top, min, max);
    }

    private static boolean caveSpot(World world, int x, int y, int z, int top, int min, int max) {
        if (y > top - CAVE_MIN_DEPTH || !safeBody(world, x, y, z, min, max)) return false;
        int last = Math.min(top, Math.min(max - 1, y + CAVE_MAX_CEILING_DISTANCE));
        for (int roof = y + 2; roof <= last; roof++) {
            Material type = world.getBlockAt(x, roof, z).getType();
            if (!RtpSafety.isAir(type.name())) {
                // The first obstruction must be natural rock/terrain, not
                // water, lava, leaves, a roof, or pointed dripstone.
                return type.isSolid() && RtpSafety.isNaturalCaveRoof(type.name());
            }
        }
        return false;
    }

    private static boolean netherSpot(World world, int x, int y, int z, int min, int max) {
        if (y > NETHER_MAX_FEET_Y || y + NETHER_AIR_HEIGHT > max
                || !safeBody(world, x, y, z, min, max)) return false;
        for (int above = y + 2; above < y + NETHER_AIR_HEIGHT; above++) {
            if (!RtpSafety.isAir(world.getBlockAt(x, above, z).getType().name())) return false;
        }
        return true;
    }

    private static boolean safeBody(World world, int x, int y, int z, int min, int max) {
        if (y <= min || y + 1 >= max) return false;
        Material ground = world.getBlockAt(x, y - 1, z).getType();
        Material feet = world.getBlockAt(x, y, z).getType();
        Material head = world.getBlockAt(x, y + 1, z).getType();
        return RtpSafety.isSafe(ground.name(), ground.isSolid(), feet.name(), head.name());
    }

    private static Location at(World world, int x, int y, int z) {
        return new Location(world, x + 0.5, y, z + 0.5);
    }
}
