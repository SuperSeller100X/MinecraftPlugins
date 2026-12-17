package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.command.EcoCommand;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.storage.YamlDataStore;
import dev.superseller.veltryx.countdown.CountdownService;
import dev.superseller.veltryx.teleport.TpaCommand;
import dev.superseller.veltryx.teleport.TpaService;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Money;
import dev.superseller.veltryx.vote.VoteService;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Independent Folia region queues, not a live Folia server. */
public final class FoliaFeaturesTest {
    private static final long SECOND = 1_000_000_000L;
    private static final ThreadLocal<UUID> OWNER = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> GLOBAL = ThreadLocal.withInitial(() -> false);
    private static int passed;
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("folia-features-");
        try { exercise(dir); }
        finally {
            Bukkit.testPlayers = List.of(); Bukkit.testOwnership = null; Bukkit.testGlobal = null;
            Bukkit.testConsole = null; Bukkit.testCommand = null;
            try (var paths = Files.walk(dir)) { paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (Exception ignored) { }
            }); }
        }
        System.out.println("Folia vote, teleport and completion scheduler doubles: " + passed + " passed.");
    }
    private static void exercise(Path dir) throws Exception {
        Global global = new Global(); Bukkit.testGlobal = global; Bukkit.testFallback = null;
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, (p,m,a) -> empty(m.getReturnType()));
        Viewer alice = new Viewer("Alice", world, 10), bob = new Viewer("Bob", world, 30);
        Bukkit.testPlayers = List.of(alice.player, bob.player);
        Bukkit.testOwnership = entity -> Objects.equals(OWNER.get(), entity.getUniqueId());
        PluginDouble plugin = new PluginDouble(dir); PlatformScheduler.init(plugin);
        Messages messages = new Messages(plugin); messages.reload();
        AtomicLong clock = new AtomicLong(10 * SECOND);
        VoteService votes = new VoteService(messages, clock::get); votes.start();
        alice.region.drain(); bob.region.drain();
        eq("Folia vote starts", votes.create("Event?", List.of("Yes", "No"), 1).status(), VoteService.CreateStatus.CREATED);
        check("creation queues independent viewer tasks", alice.bars.isEmpty() && bob.bars.isEmpty());
        alice.region.drain(); bob.region.drain();
        check("both regions receive separate bars", alice.bars.size() == 1 && bob.bars.size() == 1 && alice.bars.get(0) != bob.bars.get(0));
        votes.tick();
        eq("one redraw was accepted for the viewer", alice.region.queue.size(), 1);
        alice.region.retireNext(); bob.region.drain();
        votes.tick();
        eq("retiring an accepted task releases the redraw guard", alice.region.queue.size(), 1);
        alice.region.drain(); bob.region.drain();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < 80; i++) {
                final int index = i;
                jobs.add(pool.submit(() -> votes.cast(UUID.randomUUID(), "1", index % 2 == 0 ? "Yes" : "No")));
            }
            for (var job : jobs) job.get();
            eq("parallel ballots are all retained", votes.get("1").total(), 80);
            eq("parallel yes count", votes.get("1").options().get(0).count(), 40);
            eq("parallel no count", votes.get("1").options().get(1).count(), 40);
            var one = pool.submit(alice.region::drain); var two = pool.submit(bob.region::drain);
            one.get(); two.get();
        } finally { pool.shutdownNow(); }

        List<String> dispatched = new ArrayList<>();
        ConsoleCommandSender console = new Console(); Bukkit.testConsole = console;
        Bukkit.testCommand = (sender, line) -> { check("completion dispatch stays on the global scheduler", GLOBAL.get());
            check("completion uses console", sender == console); dispatched.add(line); return true; };
        CountdownService countdown = new CountdownService(clock::get); countdown.start();
        countdown.create(1, "Ready", BossBar.Color.BLUE, "/say ready");
        alice.region.drain(); bob.region.drain();
        clock.addAndGet(SECOND); global.fire();
        check("completion command is queued on global scheduler", dispatched.isEmpty());
        global.drain(); alice.region.drain(); bob.region.drain();
        eq("completion dispatched once", dispatched, List.of("say ready"));
        check("expired vote and countdown bars removed on both regions", alice.bars.isEmpty() && bob.bars.isEmpty());
        check("vote results sent on each player region", alice.messages > 0 && bob.messages > 0);
        global.fire(); global.drain(); alice.region.drain(); bob.region.drain();
        eq("subsequent global ticks cannot repeat command", dispatched.size(), 1);

        YamlConfiguration yaml = new YamlConfiguration(); yaml.set("tpa.cooldown-seconds", "0");
        VeltryxConfig config = new VeltryxConfig(yaml);
        YamlDataStore store = new YamlDataStore(dir.toFile(), plugin.getLogger()); store.load();
        EconomyService economy = new EconomyService(store, config);
        economy.setBalanceExact(alice.id, "Alice", Money.parseExact("100"));
        economy.setBalanceExact(bob.id, "Bob", Money.parseExact("2"));
        EcoCommand eco = new EcoCommand(economy, messages, config);
        int bobBefore = bob.messages;
        withOwner(alice.id, () -> eco.onCommand(alice.player, command("pay"), "pay", new String[]{"Bob", "1.25"}));
        eq("cross-region payment debits exact cents", economy.getBalanceExact(alice.id), Money.parseExact("98.75"));
        eq("cross-region payment credits exact cents", economy.getBalanceExact(bob.id), Money.parseExact("3.25"));
        eq("payment does not message the other region directly", bob.messages, bobBefore);
        bob.region.drain();
        eq("payment notification runs on the recipient region", bob.messages, bobBefore + 1);
        store.close();
        TpaService requests = new TpaService(); TpaCommand tpa = new TpaCommand(requests, messages, config);
        withOwner(alice.id, () -> tpa.onCommand(alice.player, command("tpa"), "tpa", new String[]{"Bob"}));
        bob.region.drain();
        withOwner(bob.id, () -> tpa.onCommand(bob.player, command("tpaccept"), "tpaccept", new String[0]));
        bob.region.drain(); alice.region.drain(); bob.region.drain();
        eq("/tpa snapshots destination on Bob's region and moves Alice on hers", alice.destination.getX(), bob.location.getX());
        bob.destination = null;
        withOwner(alice.id, () -> tpa.onCommand(alice.player, command("tphere"), "tphere", new String[]{"Bob"}));
        bob.region.drain();
        withOwner(bob.id, () -> tpa.onCommand(bob.player, command("tpaccept"), "tpaccept", new String[0]));
        alice.region.drain(); bob.region.drain(); alice.region.drain(); bob.region.drain();
        eq("/tphere snapshots Alice on her region and moves Bob on his", bob.destination.getX(), alice.location.getX());
        alice.staff = true; alice.destination = null;
        withOwner(alice.id, () -> tpa.onCommand(alice.player, command("tp"), "tp", new String[]{"Bob"}));
        check("staff /tp waits for the target region snapshot", alice.destination == null);
        bob.region.drain(); alice.region.drain();
        eq("staff /tp reads the target on their region", alice.destination.getX(), bob.location.getX());
        check("no bossbar, message, location or teleport used a different player's region", alice.wrongOwner == 0 && bob.wrongOwner == 0);
        votes.shutdown(); countdown.shutdown();
        check("both timers cancelled", global.timers.stream().allMatch(task -> task.cancelled));
    }
    private static Command command(String name) { return new Command() { @Override public String getName() { return name; } }; }
    private static void withOwner(UUID id, Runnable runnable) {
        UUID before = OWNER.get(); OWNER.set(id);
        try { runnable.run(); } finally { if (before == null) OWNER.remove(); else OWNER.set(before); }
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
    private static final class PluginDouble extends JavaPlugin {
        final Path dir; final Logger logger = Logger.getLogger("folia-features");
        PluginDouble(Path dir) { this.dir = dir; logger.setLevel(Level.OFF); }
        @Override public Logger getLogger() { return logger; }
        @Override public java.io.File getDataFolder() { return dir.toFile(); }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); } catch (Exception ex) { return null; }
        }
    }
    private static final class Console implements ConsoleCommandSender {
        public boolean isOp() { return true; } public boolean hasPermission(String permission) { return true; }
        public String getName() { return "Console"; } public void sendMessage(Component message) { }
    }
    private static final class Task implements ScheduledTask {
        final Consumer<ScheduledTask> action; final Runnable retired; volatile boolean cancelled;
        Task(Consumer<ScheduledTask> action) { this(action, null); }
        Task(Consumer<ScheduledTask> action, Runnable retired) { this.action = action; this.retired = retired; }
        public CancelledState cancel() { cancelled = true; return CancelledState.CANCELLED_BY_CALLER; }
        void fire() { if (!cancelled) action.accept(this); }
        void retire() { if (!cancelled && retired != null) retired.run(); }
    }
    private static final class Global implements GlobalRegionScheduler {
        final List<Task> timers = new CopyOnWriteArrayList<>(); final Queue<Task> queue = new ConcurrentLinkedQueue<>();
        public ScheduledTask run(Plugin p, Consumer<ScheduledTask> task) { Task result = new Task(task); queue.add(result); return result; }
        public ScheduledTask runDelayed(Plugin p, Consumer<ScheduledTask> task, long delay) { return run(p, task); }
        public ScheduledTask runAtFixedRate(Plugin p, Consumer<ScheduledTask> task, long delay, long period) { Task result = new Task(task); timers.add(result); return result; }
        void fire() { GLOBAL.set(true); try { for (Task task : timers) task.fire(); } finally { GLOBAL.set(false); } }
        void drain() { GLOBAL.set(true); try { Task task; while ((task = queue.poll()) != null) task.fire(); } finally { GLOBAL.set(false); } }
    }
    private static final class Region implements EntityScheduler {
        final UUID id; final Queue<Task> queue = new ConcurrentLinkedQueue<>();
        Region(UUID id) { this.id = id; }
        public ScheduledTask run(Plugin p, Consumer<ScheduledTask> action, Runnable retired) { Task task = new Task(action, retired); queue.add(task); return task; }
        void retireNext() { Task task = queue.poll(); if (task == null) throw new AssertionError("no task to retire"); task.retire(); }
        void drain() { withOwner(id, () -> { Task task; int budget = 10_000; while ((task = queue.poll()) != null && --budget > 0) task.fire(); if (budget == 0) throw new AssertionError("scheduler loop"); }); }
    }
    private static final class Viewer implements InvocationHandler {
        final String name; final UUID id = UUID.randomUUID(); final Region region = new Region(id);
        final List<BossBar> bars = new ArrayList<>(); final Location location; final Player player;
        volatile int wrongOwner, messages; boolean staff; Location destination;
        Viewer(String name, World world, int x) {
            this.name = name; location = new Location(world, x, 64, 0);
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        void owner() { if (!id.equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong player region: " + name); } }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id; case "getName" -> name; case "isOnline", "hasPlayedBefore" -> true;
                case "getScheduler" -> region; case "isOp" -> false; case "hasPermission" -> staff || !args[0].equals("veltryx.tp");
                case "sendMessage" -> { owner(); messages++; yield null; }
                case "getLocation" -> { owner(); yield location; }
                case "teleportAsync" -> { owner(); destination = (Location) args[0]; yield CompletableFuture.completedFuture(true); }
                case "activeBossBars" -> { owner(); yield List.copyOf(bars); }
                case "showBossBar" -> { owner(); bars.add((BossBar) args[0]); yield null; }
                case "hideBossBar" -> { owner(); bars.remove(args[0]); yield null; }
                case "equals" -> proxy == args[0]; case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
}
