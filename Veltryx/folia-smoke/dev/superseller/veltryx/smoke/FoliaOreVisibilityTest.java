package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.anticheat.xray.OreObfuscator;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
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
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Independent location/entity queues, not a live Folia server or client. */
public final class FoliaOreVisibilityTest {
    private static final ThreadLocal<Integer> REGION = new ThreadLocal<>();
    private static final ThreadLocal<UUID> ENTITY = new ThreadLocal<>();
    private static boolean merged = true;
    private static int passed;

    public static void main(String[] args) {
        Global global = new Global(); Locations locations = new Locations();
        Bukkit.testGlobal = global; Bukkit.testRegion = locations; Bukkit.testFallback = null;
        Bukkit.testChunkOwnership = (x, z) -> merged || Objects.equals(REGION.get(), x);
        Bukkit.testOwnership = entity -> Objects.equals(ENTITY.get(), entity.getUniqueId());
        try {
            PlatformScheduler.init(new FakePlugin());
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.set("anticheat.xray.obfuscation", true);
            yaml.set("anticheat.xray.scan-y-min", 0); yaml.set("anticheat.xray.scan-y-max", 0);
            OreObfuscator obfuscator = new OreObfuscator(new VeltryxConfig(yaml));
            WorldState world = new WorldState();
            Pos ore = new Pos(16, 0, 5), changed = new Pos(15, 0, 5);
            world.blocks.put(ore, Material.DIAMOND_ORE);
            Viewer viewer = new Viewer(world.world), bystander = new Viewer(world.world);
            Bukkit.testPlayers = List.of(viewer.player, bystander.player);
            onEntity(viewer, () -> obfuscator.chunkSent(viewer.player, world.world, 1, 0));
            check("merged region can fake a fully enclosed boundary ore", viewer.changes.size() == 1
                    && viewer.changes.get(0).pos.equals(ore) && viewer.last(ore) == null);
            global.drain(); viewer.drain();
            check("the initial fake and delayed resend were delivered", viewer.changes.size() == 2);

            // A region can split after the original chunk was sent. Never read
            // its neighbour from the wrong owner, either for stats or reveal.
            merged = false;
            onRegion(1, () -> check("an unowned neighbour is conservatively considered exposed",
                    OreObfuscator.exposedFaces(world.block(ore)) > 0));
            onRegion(0, () -> obfuscator.blockChanged(world.block(changed)));
            check("foreign neighbour is scheduled on its own region", locations.queues.get(1).size() == 1);
            world.blocks.put(changed, Material.AIR);
            locations.drain(1);
            check("only a viewer with a fake gets an entity task", viewer.queue.size() == 1 && bystander.queue.isEmpty());
            viewer.drain();
            check("newly exposed ore is restored across the region boundary", viewer.last(ore) instanceof Data data
                    && data.material == Material.DIAMOND_ORE);
            check("bystander received no unnecessary block update", bystander.changes.isEmpty());
            merged = true;
            onRegion(1, () -> obfuscator.chunkSent(bystander.player, world.world, 1, 0));
            check("a chunk event off the player region defers its player work", bystander.changes.isEmpty() && bystander.queue.size() == 1);
            obfuscator.chunkUnsent(bystander.player, world.world, 1, 0);
            bystander.drain(); global.drain(); bystander.drain();
            check("unload cancels both deferred initial work and resend", bystander.changes.isEmpty());
            onRegion(1, () -> obfuscator.chunkSent(bystander.player, world.world, 1, 0));
            bystander.drain();
            check("deferred work runs on the player region", bystander.last(ore) instanceof Data);
            eq("no block or chunk state was read from a foreign region", world.wrongOwner, 0);

            WorldState stale = new WorldState(); stale.blocks.put(ore, Material.DIAMOND_ORE);
            Viewer watcher = new Viewer(stale.world); Bukkit.testPlayers = List.of(watcher.player);
            onEntity(watcher, () -> obfuscator.chunkSent(watcher.player, stale.world, 1, 0));
            global.drain(); watcher.drain();
            merged = false;
            onRegion(0, () -> obfuscator.blockChanged(stale.block(changed)));
            stale.blocks.put(changed, Material.AIR); locations.drain(1);
            check("a cross-region restore is queued", watcher.queue.size() == 1);
            onRegion(1, () -> obfuscator.blockChanged(stale.block(ore)));
            stale.blocks.put(ore, Material.AIR);
            int beforeStale = watcher.changes.size(); watcher.drain(); locations.drain(0);
            eq("a later block change invalidates the old ore snapshot", watcher.changes.size(), beforeStale);

            // A fresh chunk packet supersedes an older queued restoration even
            // when the coordinates and fake bit are the same.
            merged = true; stale.blocks.put(ore, Material.DIAMOND_ORE); stale.blocks.put(changed, Material.STONE);
            onEntity(watcher, () -> obfuscator.chunkSent(watcher.player, stale.world, 1, 0));
            global.drain(); watcher.drain(); merged = false;
            onRegion(0, () -> obfuscator.blockChanged(stale.block(changed)));
            stale.blocks.put(changed, Material.AIR); locations.drain(1);
            check("a restoration was queued before the new chunk generation", watcher.queue.size() == 1);
            merged = true; stale.blocks.put(changed, Material.STONE);
            onEntity(watcher, () -> obfuscator.chunkSent(watcher.player, stale.world, 1, 0));
            int beforeOldGeneration = watcher.changes.size(); watcher.drain();
            eq("an old restore cannot overwrite a newer chunk generation", watcher.changes.size(), beforeOldGeneration);
            eq("snapshot races did not read foreign block or chunk state", stale.wrongOwner, 0);
            System.out.println("Folia cross-region exposed ore doubles: " + passed + " passed.");
        } finally {
            Bukkit.testPlayers = List.of(); Bukkit.testGlobal = null; Bukkit.testRegion = null;
            Bukkit.testChunkOwnership = null; Bukkit.testOwnership = null; REGION.remove(); ENTITY.remove();
        }
    }
    private static void onRegion(int region, Runnable task) {
        Integer old = REGION.get(); REGION.set(region);
        try { task.run(); } finally { if (old == null) REGION.remove(); else REGION.set(old); }
    }
    private static void onEntity(Viewer viewer, Runnable task) {
        UUID old = ENTITY.get(); ENTITY.set(viewer.id);
        try { onRegion(0, task); } finally { if (old == null) ENTITY.remove(); else ENTITY.set(old); }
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
        int wrongOwner;
        WorldState() { world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, this); }
        void owner(Pos pos) {
            if (!Bukkit.isOwnedByCurrentRegion(world, pos.x >> 4, pos.z >> 4)) {
                wrongOwner++; throw new IllegalStateException("foreign block read at " + pos);
            }
        }
        Block block(Pos pos) {
            return (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class}, (p,m,a) -> switch (m.getName()) {
                case "getX" -> pos.x; case "getY" -> pos.y; case "getZ" -> pos.z; case "getWorld" -> world;
                case "getLocation" -> new Location(world, pos.x, pos.y, pos.z);
                case "getType" -> { owner(pos); yield blocks.getOrDefault(pos, Material.STONE); }
                case "getBlockData" -> { owner(pos); yield new Data(blocks.getOrDefault(pos, Material.STONE)); }
                case "getRelative" -> { BlockFace face = (BlockFace) a[0];
                    yield block(new Pos(pos.x + face.getModX(), pos.y + face.getModY(), pos.z + face.getModZ())); }
                default -> empty(m.getReturnType());
            });
        }
        public Object invoke(Object p, Method m, Object[] a) {
            return switch (m.getName()) {
                case "getUID" -> id; case "getMinHeight" -> -1; case "getMaxHeight" -> 2;
                case "getBlockAt" -> { Pos pos = new Pos((int) a[0], (int) a[1], (int) a[2]); owner(pos); yield block(pos); }
                case "isChunkLoaded" -> {
                    if (!Bukkit.isOwnedByCurrentRegion(world, (int) a[0], (int) a[1])) {
                        wrongOwner++; throw new IllegalStateException("foreign chunk state read");
                    }
                    yield ((int) a[0] == 0 || (int) a[0] == 1) && (int) a[1] == 0;
                }
                case "equals" -> p == a[0]; case "hashCode" -> System.identityHashCode(p);
                default -> empty(m.getReturnType());
            };
        }
    }
    private static final class Viewer implements InvocationHandler, EntityScheduler {
        final UUID id = UUID.randomUUID(); final World world; final Player player;
        final Deque<Task> queue = new ArrayDeque<>(); final List<Change> changes = new ArrayList<>();
        Viewer(World world) { this.world = world; player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this); }
        public ScheduledTask run(Plugin p, Consumer<ScheduledTask> action, Runnable retired) { Task t = new Task(action); queue.add(t); return t; }
        void drain() { onEntity(this, () -> { while (!queue.isEmpty()) queue.removeFirst().fire(); }); }
        BlockData last(Pos pos) {
            for (int i = changes.size() - 1; i >= 0; i--) if (changes.get(i).pos.equals(pos)) return changes.get(i).data;
            return null;
        }
        public Object invoke(Object p, Method m, Object[] a) {
            return switch (m.getName()) {
                case "getUniqueId" -> id; case "isOnline" -> true; case "getScheduler" -> this;
                case "getLocation" -> { if (!id.equals(ENTITY.get())) throw new IllegalStateException("foreign viewer"); yield new Location(world, 5, 0, 5); }
                case "sendBlockChange" -> {
                    if (!id.equals(ENTITY.get())) throw new IllegalStateException("foreign viewer");
                    Location at = (Location) a[0]; changes.add(new Change(new Pos(at.getBlockX(), at.getBlockY(), at.getBlockZ()), (BlockData) a[1])); yield null;
                }
                case "equals" -> p == a[0]; case "hashCode" -> System.identityHashCode(p);
                default -> empty(m.getReturnType());
            };
        }
    }
    private static final class Task implements ScheduledTask {
        final Consumer<ScheduledTask> action;
        Task(Consumer<ScheduledTask> action) { this.action = action; }
        public CancelledState cancel() { return CancelledState.CANCELLED_BY_CALLER; }
        void fire() { action.accept(this); }
    }
    private static final class Locations implements RegionScheduler {
        final Map<Integer, Deque<Task>> queues = new HashMap<>();
        public ScheduledTask run(Plugin p, Location at, Consumer<ScheduledTask> action) {
            Task task = new Task(action); queues.computeIfAbsent(at.getBlockX() >> 4, key -> new ArrayDeque<>()).add(task); return task;
        }
        void drain(int region) { onRegion(region, () -> { var queue = queues.get(region); while (queue != null && !queue.isEmpty()) queue.removeFirst().fire(); }); }
    }
    private static final class Global implements GlobalRegionScheduler {
        final Deque<Task> queue = new ArrayDeque<>();
        public ScheduledTask run(Plugin p, Consumer<ScheduledTask> action) { Task t = new Task(action); queue.add(t); return t; }
        public ScheduledTask runDelayed(Plugin p, Consumer<ScheduledTask> action, long delay) { return run(p, action); }
        public ScheduledTask runAtFixedRate(Plugin p, Consumer<ScheduledTask> action, long delay, long period) { return new Task(action); }
        void drain() { while (!queue.isEmpty()) queue.removeFirst().fire(); }
    }
    private static final class FakePlugin extends JavaPlugin { @Override public Logger getLogger() { return Logger.getLogger("folia-ore-test"); } }
}
