package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.anticheat.listener.AntiCheatListener;
import dev.superseller.veltryx.anticheat.xray.OreObfuscator;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** Chunk/region and client block-change doubles; not a live Minecraft client. */
public final class OreVisibilityTest {
    private static int passed;
    public static void main(String[] args) {
        Scheduler scheduler = new Scheduler(); Bukkit.testScheduler = scheduler;
        PlatformScheduler.init(new FakePlugin());
        try {
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("anticheat.xray.obfuscation", true);
            yaml.set("anticheat.xray.hide-exposed", true); // old installations retained this value
            yaml.set("anticheat.xray.scan-y-min", 0); yaml.set("anticheat.xray.scan-y-max", 0);
            VeltryxConfig config = new VeltryxConfig(yaml);
            check("legacy true cannot hide exposed ores", !config.xrayHideExposed());
            OreObfuscator obfuscator = new OreObfuscator(config);
            WorldState world = new WorldState();
            Pos buried = new Pos(5, 0, 5), exposed = new Pos(9, 0, 9), throughGlass = new Pos(12, 0, 3), underwater = new Pos(3, 0, 12);
            Pos delayed = new Pos(2, 0, 7), blast = new Pos(13, 0, 10), blockBlast = new Pos(7, 0, 11);
            Pos piston = new Pos(11, 0, 6), head = new Pos(3, 0, 2);
            Pos falling = new Pos(13, 0, 14), fading = new Pos(8, 0, 3), burning = new Pos(6, 0, 14);
            for (Pos pos : List.of(buried, exposed, throughGlass, underwater, delayed, blast, blockBlast, piston, head,
                    falling, fading, burning))
                world.blocks.put(pos, Material.DIAMOND_ORE);
            world.blocks.put(new Pos(9, 1, 9), Material.AIR);
            world.blocks.put(new Pos(12, 1, 3), Material.GLASS);
            world.blocks.put(new Pos(3, 1, 12), Material.WATER);
            eq("stone surrounds buried ore", OreObfuscator.exposedFaces(world.block(buried)), 0);
            check("air exposes a face", OreObfuscator.exposedFaces(world.block(exposed)) > 0);
            check("glass exposes a face", OreObfuscator.exposedFaces(world.block(throughGlass)) > 0);
            Viewer alice = new Viewer(world.world), bob = new Viewer(world.world);
            Bukkit.testOnlinePlayers = List.of(alice.player, bob.player);
            obfuscator.chunkSent(alice.player, world.world, 0, 0);
            obfuscator.chunkSent(bob.player, world.world, 0, 0);
            check("fully buried ore is still obfuscated", alice.last(buried) != null && alice.last(buried).data == null);
            for (Pos pos : List.of(exposed, throughGlass, underwater)) {
                check("visible ore is sent real even with legacy hide-exposed=true: " + pos,
                        alice.last(pos) != null && alice.last(pos).data instanceof Data data && data.material == Material.DIAMOND_ORE);
            }
            // A queued chunk resend must re-evaluate exposure even without an event.
            world.blocks.put(new Pos(2, 0, 6), Material.AIR);
            scheduler.drain();
            for (Viewer viewer : List.of(alice, bob)) {
                check("delayed resend restores ore exposed since the first send",
                        viewer.last(delayed).data instanceof Data data && data.material == Material.DIAMOND_ORE);
                check("other buried ore remains faked after resend", viewer.last(buried).data == null);
            }
            // Now no delayed resend is pending: only the break notification can
            // restore this fake for two stationary viewers.
            Pos changed = new Pos(4, 0, 5);
            obfuscator.blockChanged(world.block(changed));
            world.blocks.put(changed, Material.AIR);
            scheduler.drain();
            for (Viewer viewer : List.of(alice, bob)) {
                check("break restores newly exposed ore for a stationary viewer",
                        viewer.last(buried).data instanceof Data data && data.material == Material.DIAMOND_ORE);
            }
            AntiCheatListener listener = new AntiCheatListener(null, config, obfuscator);
            Pos blastWest = new Pos(12, 0, 10), blastNorth = new Pos(13, 0, 9);
            listener.onEntityExplosionExposure(new EntityExplodeEvent() {
                @Override public List<Block> blockList() { return List.of(world.block(blastWest), world.block(blastNorth)); }
            });
            eq("explosion deduplicates adjacent ore rechecks", scheduler.tasks.size(), 1);
            world.blocks.put(blastWest, Material.AIR); world.blocks.put(blastNorth, Material.AIR);
            scheduler.drain();
            for (Viewer viewer : List.of(alice, bob)) {
                check("entity explosion restores the exposed ore", viewer.last(blast).data instanceof Data);
            }
            Pos blockBlastChange = new Pos(7, 0, 10);
            listener.onBlockExplosionExposure(new BlockExplodeEvent() {
                @Override public List<Block> blockList() { return List.of(world.block(blockBlastChange)); }
            });
            world.blocks.put(blockBlastChange, Material.AIR); scheduler.drain();
            check("block explosion restores the exposed ore", alice.last(blockBlast).data instanceof Data);
            Pos pushed = new Pos(10, 0, 6);
            listener.onPistonExtendExposure(new BlockPistonExtendEvent() {
                @Override public List<Block> getBlocks() { return List.of(world.block(pushed)); }
            });
            world.blocks.put(pushed, Material.AIR); scheduler.drain();
            check("piston movement restores the exposed ore", alice.last(piston).data instanceof Data);
            Pos base = new Pos(1, 0, 2), headBlock = new Pos(2, 0, 2);
            listener.onPistonRetractExposure(new BlockPistonRetractEvent() {
                @Override public Block getBlock() { return world.block(base); }
                @Override public BlockFace getDirection() { return BlockFace.EAST; }
            });
            world.blocks.put(headBlock, Material.AIR); scheduler.drain();
            check("retracting an empty piston restores ore next to its head", alice.last(head).data instanceof Data);
            Pos fallingSource = new Pos(12, 0, 14), faded = new Pos(8, 0, 2), burned = new Pos(6, 0, 13);
            listener.onEntityBlockChangeExposure(new EntityChangeBlockEvent() {
                @Override public Block getBlock() { return world.block(fallingSource); }
            });
            listener.onBlockFadeExposure(new BlockFadeEvent() {
                @Override public Block getBlock() { return world.block(faded); }
            });
            listener.onBlockBurnExposure(new BlockBurnEvent() {
                @Override public Block getBlock() { return world.block(burned); }
            });
            for (Pos pos : List.of(fallingSource, faded, burned)) world.blocks.put(pos, Material.AIR);
            scheduler.drain();
            check("falling-block changes restore neighbouring ore", alice.last(falling).data instanceof Data);
            check("fading blocks restore neighbouring ore", alice.last(fading).data instanceof Data);
            check("burning blocks restore neighbouring ore", alice.last(burning).data instanceof Data);
            int prior = alice.changes.size(); obfuscator.scanNow(alice.player);
            check("a later sweep never re-fakes exposed ore", alice.changes.subList(prior, alice.changes.size()).stream()
                    .noneMatch(c -> c.pos.equals(buried) && c.data == null));
            // Same coordinates in a different world must not inherit a reveal.
            WorldState another = new WorldState(); another.blocks.put(buried, Material.DIAMOND_ORE);
            alice.world = another.world; prior = alice.changes.size();
            obfuscator.chunkSent(alice.player, another.world, 0, 0);
            check("reveal state is world-specific", alice.changes.size() > prior && alice.last(buried).data == null);
            scheduler.drain();
            WorldState unloaded = new WorldState(); unloaded.blocks.put(buried, Material.DIAMOND_ORE);
            alice.world = unloaded.world;
            obfuscator.chunkSent(alice.player, unloaded.world, 0, 0);
            Chunk clientChunk = new Chunk() {
                public int getX() { return 0; } public int getZ() { return 0; } public World getWorld() { return unloaded.world; }
            };
            prior = alice.changes.size();
            listener.onPlayerChunkUnload(new io.papermc.paper.event.packet.PlayerChunkUnloadEvent(clientChunk, alice.player));
            scheduler.drain();
            eq("chunk unload invalidates the pending resend", alice.changes.size(), prior);
            obfuscator.blockChanged(unloaded.block(changed)); unloaded.blocks.put(changed, Material.AIR); scheduler.drain();
            eq("unloaded chunk discards its fake tracking", alice.changes.size(), prior);
            unloaded.blocks.put(changed, Material.STONE);
            obfuscator.chunkSent(alice.player, unloaded.world, 0, 0);
            obfuscator.chunkUnsent(alice.player, unloaded.world, 0, 0);
            obfuscator.chunkSent(alice.player, unloaded.world, 0, 0);
            prior = alice.changes.size(); scheduler.drain();
            eq("only the newest chunk generation is resent", alice.changes.size(), prior + 1);
            WorldState reconnectWorld = new WorldState(); reconnectWorld.blocks.put(buried, Material.DIAMOND_ORE);
            UUID sessionId = UUID.randomUUID();
            Viewer oldConnection = new Viewer(reconnectWorld.world, sessionId), reconnected = new Viewer(reconnectWorld.world, sessionId);
            Bukkit.testOnlinePlayers = List.of(reconnected.player);
            obfuscator.chunkSent(oldConnection.player, reconnectWorld.world, 0, 0);
            obfuscator.chunkSent(reconnected.player, reconnectWorld.world, 0, 0);
            obfuscator.chunkUnsent(oldConnection.player, reconnectWorld.world, 0, 0);
            obfuscator.forget(oldConnection.player); scheduler.drain();
            eq("old connection cleanup cannot cancel the new connection's resend", reconnected.changes.size(), 2);
            obfuscator.blockChanged(reconnectWorld.block(changed)); reconnectWorld.blocks.put(changed, Material.AIR); scheduler.drain();
            check("new connection retains its fake tracking after an old quit", reconnected.last(buried).data instanceof Data);
            YamlConfiguration negativeConfig = new YamlConfiguration();
            negativeConfig.set("anticheat.xray.obfuscation", true);
            negativeConfig.set("anticheat.xray.scan-y-min", -63); negativeConfig.set("anticheat.xray.scan-y-max", -47);
            OreObfuscator belowZero = new OreObfuscator(new VeltryxConfig(negativeConfig));
            WorldState negative = new WorldState(-64, 10, (x, z) -> x == -1 && z == 0);
            Pos deep = new Pos(-5, -63, 5), higher = new Pos(-5, -47, 5), deepChanged = new Pos(-4, -63, 5);
            negative.blocks.put(deep, Material.DIAMOND_ORE); negative.blocks.put(higher, Material.DIAMOND_ORE);
            Viewer diver = new Viewer(negative.world); Bukkit.testOnlinePlayers = List.of(diver.player);
            belowZero.chunkSent(diver.player, negative.world, -1, 0); scheduler.drain();
            check("negative chunk and height fake distinct ores", diver.last(deep).data == null && diver.last(higher).data == null);
            belowZero.blockChanged(negative.block(deepChanged)); negative.blocks.put(deepChanged, Material.AIR); scheduler.drain();
            check("negative-height exposure restores the correct bit only", diver.last(deep).data instanceof Data && diver.last(higher).data == null);
            WorldState placed = new WorldState(); Viewer builder = new Viewer(placed.world);
            Bukkit.testOnlinePlayers = List.of(builder.player);
            obfuscator.chunkSent(builder.player, placed.world, 0, 0); scheduler.drain(); // cache an empty chunk
            placed.blocks.put(buried, Material.DIAMOND_ORE);
            listener.onPlaceExposure(new BlockPlaceEvent() { @Override public Block getBlockPlaced() { return placed.block(buried); } });
            scheduler.drain(); obfuscator.chunkSent(builder.player, placed.world, 0, 0); scheduler.drain();
            check("a placed ore invalidates the cached ore index", builder.last(buried) != null && builder.last(buried).data == null);
            listener.onPlaceExposure(new BlockPlaceEvent() { @Override public Block getBlockPlaced() { return placed.block(changed); } });
            placed.blocks.put(changed, Material.GLASS); scheduler.drain();
            check("placing a non-occluding neighbour restores a fake", builder.last(buried).data instanceof Data);
            int beforeCachedResend = placed.blockReads;
            obfuscator.chunkSent(builder.player, placed.world, 0, 0); scheduler.drain();
            check("ordinary neighbour changes do not rescan an entire cached chunk", placed.blockReads - beforeCachedResend < 128);
            Bukkit.testOnlinePlayers = List.of(alice.player, bob.player);
            prior = alice.changes.size(); Bukkit.testRegionOwnership = (x, z) -> false;
            WorldState foreign = new WorldState(); foreign.blocks.put(buried, Material.DIAMOND_ORE);
            alice.world = foreign.world; obfuscator.chunkSent(alice.player, foreign.world, 0, 0); scheduler.drain();
            eq("unowned chunks are not accessed or patched", alice.changes.size(), prior);
            Bukkit.testRegionOwnership = null;
            yaml.set("anticheat.xray.obfuscation", false);
            prior = alice.changes.size(); obfuscator.chunkSent(alice.player, foreign.world, 0, 0); scheduler.drain();
            eq("disabled obfuscation sends no changes", alice.changes.size(), prior);
            System.out.println("Exposed ore visibility/client doubles: " + passed + " passed.");
        } finally {
            Bukkit.testScheduler = null; Bukkit.testOnlinePlayers = List.of(); Bukkit.testRegionOwnership = null;
        }
    }
    private static void check(String name, boolean value) { if (!value) throw new AssertionError(name); passed++; }
    private static void eq(String name, Object actual, Object expected) { check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected)); }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false; if (type == long.class) return 0L;
        if (type == double.class) return 0d; if (type == float.class) return 0f;
        if (type == short.class) return (short) 0; if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0'; return 0;
    }
    private record Pos(int x, int y, int z) { }
    private record Data(Material material) implements BlockData { public BlockData clone() { return this; } }
    private record Change(Pos pos, BlockData data) { }
    private static final class WorldState implements InvocationHandler {
        final UUID id = UUID.randomUUID(); final Map<Pos, Material> blocks = new HashMap<>(); final World world;
        final int minY, maxY; final java.util.function.BiPredicate<Integer, Integer> loaded;
        int blockReads;
        WorldState() { this(-1, 2, (x, z) -> x == 0 && z == 0); }
        WorldState(int minY, int maxY, java.util.function.BiPredicate<Integer, Integer> loaded) {
            this.minY = minY; this.maxY = maxY; this.loaded = loaded;
            world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, this);
        }
        Block block(Pos pos) {
            return (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getX" -> pos.x; case "getY" -> pos.y; case "getZ" -> pos.z; case "getWorld" -> world;
                case "getLocation" -> new Location(world, pos.x, pos.y, pos.z);
                case "getType" -> blocks.getOrDefault(pos, Material.STONE);
                case "getBlockData" -> new Data(blocks.getOrDefault(pos, Material.STONE));
                case "getRelative" -> {
                    BlockFace face = (BlockFace) args[0];
                    yield block(new Pos(pos.x + face.getModX(), pos.y + face.getModY(), pos.z + face.getModZ()));
                }
                default -> empty(method.getReturnType());
            });
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUID" -> id; case "getMinHeight" -> minY; case "getMaxHeight" -> maxY;
                case "getBlockAt" -> { blockReads++; yield block(new Pos((int) args[0], (int) args[1], (int) args[2])); }
                case "isChunkLoaded" -> loaded.test((int) args[0], (int) args[1]);
                case "equals" -> proxy == args[0]; case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
    private static final class Viewer implements InvocationHandler {
        final UUID id; World world; final Player player; final List<Change> changes = new ArrayList<>();
        Viewer(World world) { this(world, UUID.randomUUID()); }
        Viewer(World world, UUID id) {
            this.world = world; this.id = id;
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        Change last(Pos pos) {
            for (int i = changes.size() - 1; i >= 0; i--) if (changes.get(i).pos.equals(pos)) return changes.get(i);
            return null;
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id; case "isOnline" -> true;
                case "getLocation" -> new Location(world, 0, 0, 0);
                case "sendBlockChange" -> {
                    Location loc = (Location) args[0]; changes.add(new Change(new Pos(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()), (BlockData) args[1])); yield null;
                }
                case "equals" -> proxy == args[0]; case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
    private static final class FakePlugin extends JavaPlugin { @Override public Logger getLogger() { return Logger.getLogger("ore-test"); } }
    private static final class Scheduler implements BukkitScheduler {
        final Deque<Runnable> tasks = new ArrayDeque<>();
        BukkitTask add(Runnable task) { tasks.add(task); return () -> { }; }
        public BukkitTask runTask(Plugin p, Runnable r) { return add(r); }
        public BukkitTask runTaskLater(Plugin p, Runnable r, long ticks) { return add(r); }
        public BukkitTask runTaskAsynchronously(Plugin p, Runnable r) { return add(r); }
        public BukkitTask runTaskTimer(Plugin p, Runnable r, long delay, long period) { return () -> { }; }
        void drain() { int budget = 10_000; while (!tasks.isEmpty() && --budget > 0) tasks.removeFirst().run(); if (budget == 0) throw new AssertionError("scheduler loop"); }
    }
}
