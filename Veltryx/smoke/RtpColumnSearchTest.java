package dev.superseller.veltryx.rtp;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;

/** Exercises actual column scanning, not just the material-name predicate. */
public final class RtpColumnSearchTest {
    private static int passed;

    public static void main(String[] args) {
        Column normal = solid(-64, 320, 64, Material.STONE).carve(21, 29, Material.CAVE_AIR);
        Location surface = find(normal, RtpColumnSearch.Mode.SURFACE);
        Location cave = find(normal, RtpColumnSearch.Mode.CAVES);
        eq("surface is the top block, not the cave", y(surface), 65);
        eq("caves search below a natural ceiling", y(cave), 21);
        check("both placements initially validate", RtpColumnSearch.stillValid(surface, RtpColumnSearch.Mode.SURFACE)
                && RtpColumnSearch.stillValid(cave, RtpColumnSearch.Mode.CAVES));
        check("cave is not a valid ordinary destination", !RtpColumnSearch.stillValid(cave, RtpColumnSearch.Mode.SURFACE));
        check("surface is not a valid cave destination", !RtpColumnSearch.stillValid(surface, RtpColumnSearch.Mode.CAVES));
        normal.set(21, Material.WATER);
        check("changed cave is rejected before teleport", !RtpColumnSearch.stillValid(cave, RtpColumnSearch.Mode.CAVES));
        normal.set(21, Material.CAVE_AIR).set(66, Material.STONE);
        check("surface covered during countdown is rejected", !RtpColumnSearch.stillValid(surface, RtpColumnSearch.Mode.SURFACE));

        for (Material unsafe : new Material[]{Material.WATER, Material.LAVA, Material.MAGMA_BLOCK,
                Material.CACTUS, Material.CAMPFIRE, Material.POWDER_SNOW}) {
            Column world = solid(-64, 320, 64, Material.STONE).carve(21, 29, Material.CAVE_AIR).set(64, unsafe);
            check("unsafe surface never falls back into a cave: " + unsafe,
                    find(world, RtpColumnSearch.Mode.SURFACE) == null);
        }
        for (Material unsafe : new Material[]{Material.WATER, Material.LAVA, Material.MAGMA_BLOCK, Material.BEDROCK}) {
            Column world = solid(-64, 320, 64, Material.STONE).carve(21, 29, Material.CAVE_AIR).set(20, unsafe);
            check("unsafe cave floor rejected: " + unsafe, find(world, RtpColumnSearch.Mode.CAVES) == null);
        }
        Column wetFeet = solid(-64, 320, 64, Material.STONE).carve(21, 29, Material.CAVE_AIR).set(21, Material.WATER);
        check("water at feet rejected", find(wetFeet, RtpColumnSearch.Mode.CAVES) == null);
        Column blockedHead = solid(-64, 320, 64, Material.STONE).set(21, Material.CAVE_AIR);
        // The body cannot fit in a one-block-high hole.
        check("blocked head rejected", find(blockedHead, RtpColumnSearch.Mode.CAVES) == null);
        for (Material ceiling : new Material[]{Material.WATER, Material.LAVA, Material.OAK_LEAVES, Material.OAK_PLANKS}) {
            Column world = solid(-64, 320, 64, Material.STONE).carve(21, 29, Material.CAVE_AIR).set(30, ceiling);
            check("non-natural cave ceiling rejected: " + ceiling, find(world, RtpColumnSearch.Mode.CAVES) == null);
        }
        Column tooShallow = solid(-64, 320, 64, Material.STONE).carve(62, 63, Material.AIR);
        check("surface crack is not deep enough", find(tooShallow, RtpColumnSearch.Mode.CAVES) == null);
        Column exposed = new Column(-64, 320).set(20, Material.STONE);
        check("open-air terrain is not a cave", find(exposed, RtpColumnSearch.Mode.CAVES) == null);
        Column canopy = new Column(-64, 320).set(20, Material.STONE).set(32, Material.OAK_LEAVES);
        check("tree canopy is not a cave roof", find(canopy, RtpColumnSearch.Mode.CAVES) == null);
        Column tall = new Column(-64, 320).set(20, Material.STONE).set(90, Material.STONE);
        check("cave roof search is bounded", find(tall, RtpColumnSearch.Mode.CAVES) == null);
        Column empty = new Column(-64, 320);
        check("void has no surface", find(empty, RtpColumnSearch.Mode.SURFACE) == null);
        check("void has no cave", find(empty, RtpColumnSearch.Mode.CAVES) == null);

        Column twoCaves = solid(-64, 320, 64, Material.STONE)
                .carve(-39, -35, Material.CAVE_AIR).carve(21, 29, Material.CAVE_AIR);
        boolean low = false, high = false;
        Random random = new Random(42);
        for (int i = 0; i < 100; i++) {
            int y = y(RtpColumnSearch.find(twoCaves.world, 0, 0, RtpColumnSearch.Mode.CAVES, random));
            low |= y == -39;
            high |= y == 21;
        }
        check("random selection can choose different cave depths", low && high);

        Column nether = solid(0, 128, 127, Material.NETHERRACK).set(127, Material.BEDROCK)
                .carve(101, 103, Material.AIR).carve(51, 65, Material.AIR);
        Location netherSpot = find(nether, RtpColumnSearch.Mode.NETHER);
        eq("Nether skips cramped pockets and stays under its roof", y(netherSpot), 51);
        check("open Nether position revalidates", RtpColumnSearch.stillValid(netherSpot, RtpColumnSearch.Mode.NETHER));
        nether.set(57, Material.NETHERRACK);
        check("new Nether obstruction invalidates the position", !RtpColumnSearch.stillValid(netherSpot, RtpColumnSearch.Mode.NETHER));
        check("Nether with no safe air has no result", find(solid(0, 128, 127, Material.NETHERRACK), RtpColumnSearch.Mode.NETHER) == null);

        RtpSearchArea strip = RtpSearchArea.create(10_000_000, 500, 0, 0, 1000);
        GroundWorld broken = new GroundWorld(-500, 0, false);
        Location nearby = RtpColumnSearch.findInChunk(broken.world, -500, 0, RtpColumnSearch.Mode.SURFACE, new Random(3), strip);
        check("search finds another eligible column in the same chunk when the first is water", nearby != null
                && nearby.getBlockX() == -500 && nearby.getBlockZ() != 0 && broken.columns >= 2
                && broken.columns <= 16 && RtpColumnSearch.stillValid(nearby, RtpColumnSearch.Mode.SURFACE));
        check("nearby search never reads a neighboring chunk", !broken.neighborRead);
        GroundWorld allWater = new GroundWorld(-500, 0, true);
        check("nearby search never falls back to unsafe footing", RtpColumnSearch.findInChunk(allWater.world, -500, 0,
                RtpColumnSearch.Mode.SURFACE, new Random(3), strip) == null && allWater.columns == 16 && !allWater.neighborRead);
        System.out.println("RTP column search: " + passed + " passed.");
    }

    private static Location find(Column world, RtpColumnSearch.Mode mode) {
        return RtpColumnSearch.find(world.world, 0, 0, mode, new Random(1));
    }
    private static int y(Location location) { return location == null ? Integer.MIN_VALUE : location.getBlockY(); }
    private static Column solid(int min, int max, int top, Material type) {
        Column result = new Column(min, max);
        for (int y = min; y <= top; y++) result.set(y, type);
        return result;
    }
    private static void eq(String name, int actual, int expected) { check(name + ": " + actual + " != " + expected, actual == expected); }
    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        passed++;
    }
    /** Surface ground differs by x/z to exercise multiple columns per chunk. */
    private static final class GroundWorld {
        final int firstX, firstZ;
        final boolean allWater;
        int columns;
        boolean neighborRead;
        final World world;
        GroundWorld(int firstX, int firstZ, boolean allWater) {
            this.firstX = firstX; this.firstZ = firstZ; this.allWater = allWater;
            world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, (proxy, method, args) -> {
                return switch (method.getName()) {
                    case "getMinHeight" -> -64;
                    case "getMaxHeight" -> 320;
                    case "getHighestBlockYAt" -> {
                        int x = (int) args[0], z = (int) args[1];
                        neighborRead |= (x >> 4) != (firstX >> 4) || (z >> 4) != (firstZ >> 4);
                        columns++;
                        yield 64;
                    }
                    case "getBlockAt" -> {
                        int x = (int) args[0], y = (int) args[1], z = (int) args[2];
                        neighborRead |= (x >> 4) != (firstX >> 4) || (z >> 4) != (firstZ >> 4);
                        Material material = y == 64 ? (allWater || (x == firstX && z == firstZ) ? Material.WATER : Material.STONE) : Material.AIR;
                        yield Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class},
                                (p, m, a) -> m.getName().equals("getType") ? material : null);
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> null;
                };
            });
        }
    }

    private static final class Column {
        final int min, max;
        final Map<Integer, Material> blocks = new HashMap<>();
        final World world;
        Column(int min, int max) {
            this.min = min;
            this.max = max;
            world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, (proxy, method, args) -> {
                return switch (method.getName()) {
                    case "getMinHeight" -> min;
                    case "getMaxHeight" -> max;
                    case "getHighestBlockYAt" -> {
                        if (args.length == 3 && args[2] != HeightMap.WORLD_SURFACE) throw new AssertionError("wrong heightmap");
                        yield blocks.entrySet().stream().filter(e -> !e.getValue().isAir()).mapToInt(Map.Entry::getKey).max().orElse(min - 1);
                    }
                    case "getBlockAt" -> block((int) args[1]);
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> null;
                };
            });
        }
        Column set(int y, Material material) { blocks.put(y, material); return this; }
        Column carve(int from, int through, Material material) {
            for (int y = from; y <= through; y++) set(y, material);
            return this;
        }
        Block block(int y) {
            if (y < min || y >= max) throw new AssertionError("out-of-height read: " + y);
            return (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class},
                    (proxy, method, args) -> method.getName().equals("getType") ? blocks.getOrDefault(y, Material.AIR) : null);
        }
    }
}
