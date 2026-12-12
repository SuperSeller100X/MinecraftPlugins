package dev.superseller.veltryx.rtp;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Separate player/target queues exercise the actual RTP flow; not a live Folia server. */
public final class FoliaRtpTest {
    private static final ThreadLocal<String> OWNER = new ThreadLocal<>();
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("folia-rtp-");
        try {
            PluginDouble plugin = new PluginDouble(dir);
            Global global = new Global();
            Regions regions = new Regions();
            Bukkit.testGlobal = global;
            Bukkit.testRegion = regions;
            Bukkit.testFallback = null;
            PlatformScheduler.init(plugin);
            Messages messages = new Messages(plugin);
            messages.reload();
            check("Folia marker is detected", PlatformScheduler.isFolia());
            successfulCave(messages, regions);
            changedCave(messages, regions);
            exhaustedAttempts(messages, regions);
            failedChunkRetries(messages, regions);
            borderAndSchedulerFailure(messages, regions);
            failedTeleport(messages, regions);
            retiredAndQuit(messages, regions);
            check("RTP never used the global region for player or block work", global.calls == 0);
            check("no target-region tasks remain", regions.queue.isEmpty());
        } finally {
            Bukkit.testGlobal = null;
            Bukkit.testRegion = null;
            Bukkit.testWorlds = List.of();
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("Folia RTP scheduling and search doubles: " + passed + " passed.");
    }

    private static void successfulCave(Messages messages, Regions regions) {
        WorldDouble world = WorldDouble.cave();
        Viewer player = new Viewer();
        RtpService service = service(messages, world, 2, 60);
        on("player", () -> service.start(player.player, "caves"));
        eq("one asynchronous chunk requested", world.loads.size(), 1);
        check("no block access from the player thread", world.blockReads == 0);
        on("player", () -> service.start(player.player, "caves"));
        check("concurrent RTP is refused", player.hasMessage("already in progress") && world.loads.size() == 1);
        world.complete(0);
        check("chunk completion only queues target region", regions.queue.size() == 1 && world.blockReads == 0);
        regions.runNext();
        check("scan happened on the destination owner", world.blockReads > 0 && world.wrongOwner == 0);
        eq("countdown waits for the player owner", player.tasks.queue.size(), 1);
        player.tasks.runNext();
        check("one second action bar is on the player owner", player.actions == 1 && player.teleports == 0);
        player.tasks.runDelayed();
        eq("after countdown the destination chunk is asynchronously requested again", world.loads.size(), 2);
        world.complete(1);
        regions.runNext();
        check("revalidation does not teleport from the region thread", player.teleports == 0);
        player.tasks.runNext();
        check("teleport begins on the player owner", player.teleports == 1 && player.destination.getBlockY() == 21);
        check("success is not announced before teleport completion", !player.hasMessage("Teleported to"));
        player.teleportResult.complete(true);
        check("completion callback does not message the player directly", !player.hasMessage("Teleported to"));
        player.tasks.runNext();
        check("successful result is announced on the player owner", player.hasMessage("Teleported to"));
        check("cooldown remains after success", service.cooldownLeft(player.player) > 0);
        check("all player operations were on the player owner", player.wrongOwner == 0);
        service.shutdown();
    }

    private static void changedCave(Messages messages, Regions regions) {
        WorldDouble world = WorldDouble.cave();
        Viewer player = new Viewer();
        RtpService service = service(messages, world, 1, 60);
        on("player", () -> service.start(player.player, "caves"));
        world.complete(0); regions.runNext(); player.tasks.runNext(); player.tasks.runDelayed();
        world.set(21, Material.WATER); // unsafe after the countdown started
        world.complete(1); regions.runNext();
        check("changed cave terrain is never teleported to", player.teleports == 0);
        player.tasks.runNext();
        check("invalidated destination reports failure", player.hasMessage("Could not find"));
        eq("failed teleport refunds the cooldown", service.cooldownLeft(player.player), 0L);
        on("player", () -> service.start(player.player, "caves"));
        eq("a new search can start after failure", world.loads.size(), 3);
        service.shutdown();
        world.complete(2);
        check("shutdown ignores late chunk completions", regions.queue.isEmpty());
    }

    private static void exhaustedAttempts(Messages messages, Regions regions) {
        WorldDouble world = WorldDouble.solid();
        Viewer player = new Viewer();
        RtpService service = service(messages, world, 2, 60);
        on("player", () -> service.start(player.player, "caves"));
        world.complete(0); regions.runNext(); player.tasks.runNext();
        eq("unsafe column causes exactly one retry", world.loads.size(), 2);
        world.complete(1); regions.runNext(); player.tasks.runNext();
        player.tasks.runNext(); // failure message
        check("bounded search reports no valid caves", player.hasMessage("Could not find") && player.teleports == 0);
        eq("no-location failure refunds cooldown", service.cooldownLeft(player.player), 0L);
        check("all reads remained region-owned", world.wrongOwner == 0 && player.wrongOwner == 0);
        service.shutdown();
    }

    private static void failedChunkRetries(Messages messages, Regions regions) {
        WorldDouble world = WorldDouble.cave();
        Viewer player = new Viewer();
        RtpService service = service(messages, world, 2, 0);
        on("player", () -> service.start(player.player, "caves"));
        world.loads.get(0).completeExceptionally(new IllegalStateException("simulated load failure"));
        check("failed async chunk does not touch blocks or player directly",
                world.blockReads == 0 && regions.queue.isEmpty() && player.tasks.queue.size() == 1);
        player.tasks.runNext();
        eq("failed chunk is retried from the player owner", world.loads.size(), 2);
        world.complete(1); regions.runNext(); player.tasks.runNext();
        check("a later safe chunk still starts the countdown", player.actions == 1 && player.wrongOwner == 0);
        service.shutdown();
        player.tasks.runDelayed();
        check("shutdown cancels the effect of a pending countdown", world.loads.size() == 2 && player.teleports == 0);
    }

    private static void borderAndSchedulerFailure(Messages messages, Regions regions) {
        WorldDouble border = WorldDouble.cave(); border.inside = false;
        Viewer player = new Viewer();
        RtpService service = service(messages, border, 1, 0);
        on("player", () -> service.start(player.player, "overworld"));
        border.complete(0); regions.runNext(); player.tasks.runNext(); player.tasks.runNext();
        check("world-border rejection never scans blocks", border.blockReads == 0 && player.hasMessage("Could not find"));
        service.shutdown();

        WorldDouble target = WorldDouble.cave();
        Viewer other = new Viewer();
        RtpService second = service(messages, target, 1, 0);
        on("player", () -> second.start(other.player, "caves"));
        regions.rejectNext = true;
        target.complete(0);
        check("rejected region task never reads blocks", target.blockReads == 0);
        other.tasks.runNext();
        check("rejected region task reports failure on player", other.hasMessage("Could not find") && other.wrongOwner == 0);
        second.shutdown();

        WorldDouble delay = WorldDouble.cave();
        Viewer third = new Viewer(); third.tasks.rejectDelayed = true;
        RtpService thirdService = service(messages, delay, 1, 0);
        on("player", () -> thirdService.start(third.player, "caves"));
        delay.complete(0); regions.runNext(); third.tasks.runNext(); third.tasks.runNext();
        check("rejected delayed task fails safely", third.teleports == 0 && third.hasMessage("Could not find"));
        thirdService.shutdown();
    }

    private static void failedTeleport(Messages messages, Regions regions) {
        WorldDouble world = WorldDouble.cave();
        Viewer player = new Viewer();
        RtpService service = service(messages, world, 1, 60);
        on("player", () -> service.start(player.player, "caves"));
        world.complete(0); regions.runNext(); player.tasks.runNext(); player.tasks.runDelayed();
        world.complete(1); regions.runNext(); player.tasks.runNext();
        player.teleportResult.complete(false); player.tasks.runNext();
        check("failed async teleport has no false success message", player.hasMessage("Could not find") && !player.hasMessage("Teleported to"));
        eq("failed async teleport refunds cooldown", service.cooldownLeft(player.player), 0L);
        service.shutdown();
    }

    private static void retiredAndQuit(Messages messages, Regions regions) {
        WorldDouble world = WorldDouble.cave();
        Viewer player = new Viewer();
        RtpService service = service(messages, world, 1, 60);
        on("player", () -> service.start(player.player, "caves"));
        world.complete(0); regions.runNext();
        player.tasks.retireNext();
        on("player", () -> service.start(player.player, "caves"));
        eq("retired player task releases the search", world.loads.size(), 2);
        on("player", () -> service.onQuit(new PlayerQuitEvent() { @Override public Player getPlayer() { return player.player; } }));
        world.complete(1);
        check("quit ignores an in-flight chunk result", regions.queue.isEmpty() && player.tasks.queue.isEmpty());
        on("player", () -> service.start(player.player, "caves"));
        eq("quit search does not leave an active guard or cooldown", world.loads.size(), 3);
        service.shutdown();
        world.complete(2);
    }

    private static RtpService service(Messages messages, WorldDouble world, int attempts, int cooldown) {
        Bukkit.testWorlds = List.of(world.world);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("rtp.radius", 1000);
        yaml.set("rtp.min-distance", 0);
        yaml.set("rtp.max-attempts", attempts);
        yaml.set("rtp.countdown-seconds", 1);
        yaml.set("rtp.cooldown-seconds", cooldown);
        return new RtpService(new VeltryxConfig(yaml), messages);
    }
    private static void on(String owner, Runnable task) {
        String old = OWNER.get(); OWNER.set(owner);
        try { task.run(); } finally { if (old == null) OWNER.remove(); else OWNER.set(old); }
    }
    private static void check(String name, boolean value) { if (!value) throw new AssertionError(name); passed++; }
    private static void eq(String name, Object value, Object expected) { check(name + " expected=" + expected + " actual=" + value, Objects.equals(value, expected)); }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == double.class) return 0d;
        if (type == float.class) return 0f;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return 0;
    }
    private static final class PluginDouble extends JavaPlugin {
        final Path dir;
        final Logger logger = Logger.getLogger("folia-rtp-test");
        PluginDouble(Path dir) { this.dir = dir; logger.setLevel(Level.OFF); }
        @Override public Logger getLogger() { return logger; }
        @Override public java.io.File getDataFolder() { return dir.toFile(); }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); } catch (Exception ignored) { return null; }
        }
    }
    private static final class Task implements ScheduledTask {
        final Consumer<ScheduledTask> action;
        final Runnable retired;
        boolean cancelled;
        Task(Consumer<ScheduledTask> action, Runnable retired) { this.action = action; this.retired = retired; }
        public CancelledState cancel() { cancelled = true; return CancelledState.CANCELLED_BY_CALLER; }
        void fire() { if (!cancelled) action.accept(this); }
        void retire() { if (retired != null) retired.run(); }
    }
    private static final class Global implements GlobalRegionScheduler {
        int calls;
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task) { calls++; return new Task(task, null); }
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delay) { calls++; return new Task(task, null); }
        public ScheduledTask runAtFixedRate(Plugin plugin, Consumer<ScheduledTask> task, long delay, long period) { calls++; return new Task(task, null); }
    }
    private static final class Regions implements RegionScheduler {
        final Deque<Task> queue = new ArrayDeque<>();
        boolean rejectNext;
        public ScheduledTask run(Plugin plugin, Location location, Consumer<ScheduledTask> action) {
            if (rejectNext) { rejectNext = false; return null; }
            Task task = new Task(action, null); queue.add(task); return task;
        }
        void runNext() { Task task = queue.removeFirst(); on("region", task::fire); }
    }
    private static final class EntityTasks implements EntityScheduler {
        final Deque<Task> queue = new ArrayDeque<>(), delayed = new ArrayDeque<>();
        boolean rejectDelayed;
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> action, Runnable retired) {
            Task task = new Task(action, retired); queue.add(task); return task;
        }
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> action, Runnable retired, long delayTicks) {
            if (rejectDelayed) return null;
            if (delayTicks != 20) throw new AssertionError("countdown must advance once per second");
            Task task = new Task(action, retired); delayed.add(task); return task;
        }
        void runNext() { Task task = queue.removeFirst(); on("player", task::fire); }
        void runDelayed() { Task task = delayed.removeFirst(); on("player", task::fire); }
        void retireNext() { queue.removeFirst().retire(); }
    }
    private static final class Viewer implements InvocationHandler {
        final UUID id = UUID.randomUUID();
        final EntityTasks tasks = new EntityTasks();
        final List<String> messages = new ArrayList<>();
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        CompletableFuture<Boolean> teleportResult;
        Location destination;
        int actions, teleports, wrongOwner;
        boolean hasMessage(String text) { return messages.stream().anyMatch(message -> message.contains(text)); }
        void requireOwner() { if (!"player".equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong player owner"); } }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "isOnline" -> true;
                case "getScheduler" -> tasks;
                case "sendMessage" -> { requireOwner(); for (Object value : args) if (value instanceof StubComponent c) messages.add(c.content); yield null; }
                case "sendActionBar" -> { requireOwner(); actions++; yield null; }
                case "teleportAsync" -> { requireOwner(); teleports++; destination = (Location) args[0]; teleportResult = new CompletableFuture<>(); yield teleportResult; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
    private static final class WorldDouble implements InvocationHandler {
        final Map<Integer, Material> blocks = new HashMap<>();
        final List<CompletableFuture<Chunk>> loads = new ArrayList<>();
        final World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, this);
        boolean inside = true;
        final WorldBorder border = (WorldBorder) Proxy.newProxyInstance(WorldBorder.class.getClassLoader(), new Class<?>[]{WorldBorder.class},
                (proxy, method, args) -> { requireRegion(); return method.getName().equals("isInside") ? inside : empty(method.getReturnType()); });
        int blockReads, wrongOwner;
        static WorldDouble solid() {
            WorldDouble result = new WorldDouble();
            for (int y = -64; y <= 64; y++) result.set(y, Material.STONE);
            return result;
        }
        static WorldDouble cave() {
            WorldDouble result = solid();
            for (int y = 21; y <= 29; y++) result.set(y, Material.CAVE_AIR);
            return result;
        }
        void set(int y, Material type) { blocks.put(y, type); }
        void requireRegion() { if (!"region".equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong destination owner"); } }
        void complete(int index) {
            Chunk chunk = (Chunk) Proxy.newProxyInstance(Chunk.class.getClassLoader(), new Class<?>[]{Chunk.class},
                    (proxy, method, args) -> empty(method.getReturnType()));
            loads.get(index).complete(chunk);
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getEnvironment" -> World.Environment.NORMAL;
                case "getName" -> "world";
                case "getChunkAtAsync" -> {
                    if (!"player".equals(OWNER.get())) throw new AssertionError("chunk request did not originate on player owner");
                    CompletableFuture<Chunk> future = new CompletableFuture<>(); loads.add(future); yield future;
                }
                case "isChunkLoaded" -> { requireRegion(); yield true; }
                case "getWorldBorder" -> { requireRegion(); yield border; }
                case "getMinHeight" -> { requireRegion(); yield -64; }
                case "getMaxHeight" -> { requireRegion(); yield 320; }
                case "getHighestBlockYAt" -> {
                    requireRegion();
                    if (args.length != 3 || args[2] != HeightMap.WORLD_SURFACE) throw new AssertionError("wrong heightmap");
                    yield blocks.entrySet().stream().filter(e -> !e.getValue().isAir()).mapToInt(Map.Entry::getKey).max().orElse(-65);
                }
                case "getBlockAt" -> {
                    requireRegion(); blockReads++;
                    int y = (int) args[1];
                    yield (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class},
                            (p, m, a) -> m.getName().equals("getType") ? blocks.getOrDefault(y, Material.AIR) : empty(m.getReturnType()));
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
}
