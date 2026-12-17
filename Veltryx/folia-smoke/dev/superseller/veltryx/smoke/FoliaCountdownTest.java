package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.countdown.CountdownService;
import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Exercises the reflective Folia scheduler path with separate region queues. */
public final class FoliaCountdownTest {
    private static final long SECOND = 1_000_000_000L;
    private static final ThreadLocal<UUID> OWNER = new ThreadLocal<>();
    private static int passed, failed;

    public static void main(String[] args) throws Exception {
        Global global = new Global();
        Viewer a = new Viewer(), b = new Viewer();
        Bukkit.testGlobal = global;
        Bukkit.testFallback = null; // any incorrect Bukkit-scheduler fallback fails the test
        Bukkit.testPlayers = List.of(a.player, b.player);
        Bukkit.testOwnership = entity -> Objects.equals(OWNER.get(), entity.getUniqueId());
        PlatformScheduler.init(new PluginDouble());
        check("Folia scheduler detected", PlatformScheduler.isFolia());
        AtomicLong clock = new AtomicLong(100 * SECOND);
        CountdownService service = new CountdownService(clock::get);
        service.start();
        eq("one global timer scheduled", global.timers.size(), 1);
        eq("timer interval", global.timers.get(0).period, 20L);
        check("startup dispatches one task to each owning entity", a.scheduler.size() == 1 && b.scheduler.size() == 1);
        a.scheduler.drain();
        b.scheduler.drain();

        long first = service.create(20, "Global event", BossBar.Color.RED);
        check("creation dispatches to both entity schedulers", first > 0 && a.scheduler.size() == 1 && b.scheduler.size() == 1);
        check("global command does not directly show a bossbar", a.ownBars().isEmpty() && b.ownBars().isEmpty());
        b.scheduler.drain();
        check("region B can render independently of region A", b.ownBars().size() == 1 && a.ownBars().isEmpty());
        a.scheduler.drain();
        check("each region receives its own bar", a.ownBars().size() == 1 && b.ownBars().size() == 1 && a.ownBars().get(0) != b.ownBars().get(0));
        BossBar barA = a.ownBars().get(0), barB = b.ownBars().get(0);
        clock.addAndGet(5 * SECOND);
        global.fire();
        near("global tick does not mutate region A", barA.progress(), 1f);
        near("global tick does not mutate region B", barB.progress(), 1f);
        a.scheduler.drain();
        near("region A timer update", barA.progress(), 0.75f);
        near("region B still awaits its own scheduler", barB.progress(), 1f);
        b.scheduler.drain();
        near("region B timer update", barB.progress(), 0.75f);

        long cancelled = service.create(30, "Cancelled before dispatch", BossBar.Color.BLUE);
        check("stop before dispatch succeeds", service.stop(cancelled));
        b.scheduler.drain();
        a.scheduler.drain();
        check("reordered tasks cannot resurrect a stopped bar", a.ownBars().size() == 1 && b.ownBars().size() == 1);
        clock.addAndGet(16 * SECOND);
        global.fire();
        b.scheduler.drain();
        a.scheduler.drain();
        check("expired bar disappears on each region", service.list().isEmpty() && a.ownBars().isEmpty() && b.ownBars().isEmpty());

        long second = service.create(60, "Quit", BossBar.Color.GREEN);
        a.scheduler.drain();
        b.scheduler.drain();
        withOwner(b.id, () -> service.onQuit(new PlayerQuitEvent() { @Override public Player getPlayer() { return b.player; } }));
        check("quit cleans up on B's own region", b.ownBars().isEmpty() && a.ownBars().size() == 1);
        global.fire();
        check("quit player receives no further tasks", b.scheduler.size() == 0);
        a.scheduler.drain();
        check("remaining countdown is still stoppable", service.stop(second));
        a.scheduler.drain();

        BossBar unrelated = BossBar.bossBar(Component.text("Unrelated"), 1f, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS);
        a.visible.add(unrelated);
        service.create(60, "Hot unload", BossBar.Color.PURPLE);
        a.scheduler.drain();
        Logger logger = Logger.getLogger(CountdownService.class.getName());
        Level previous = logger.getLevel();
        logger.setLevel(Level.OFF); // expected deferred-cleanup warning
        try { service.shutdown(); } finally { logger.setLevel(previous); }
        check("global disable defers unsafe cross-region cleanup", a.ownBars().size() == 1 && a.wrongOwner == 0);
        check("global timer cancellation uses the public task interface", global.timers.get(0).cancelled);
        Bukkit.testPlayers = List.of(a.player);
        CountdownService reenabled = new CountdownService(clock::get);
        reenabled.start();
        a.scheduler.drain();
        check("re-enable sweeps only marked bars on the owning region", a.ownBars().isEmpty() && a.visible.equals(List.of(unrelated)));
        reenabled.create(60, "Fresh", BossBar.Color.YELLOW);
        a.scheduler.drain();
        check("new bars still work after sweep", a.ownBars().size() == 1);
        withOwner(a.id, reenabled::shutdown);
        check("owned shutdown removes bar and preserves unrelated bar", a.ownBars().isEmpty() && a.visible.equals(List.of(unrelated)));
        check("all display operations were on the matching owner", a.wrongOwner == 0 && b.wrongOwner == 0);
        shutdownDuringRender(clock);
        check("all timers cancelled", global.timers.stream().allMatch(task -> task.cancelled));
        System.out.println("Folia countdown scheduler doubles: " + passed + " passed, " + failed + " failed.");
        if (failed != 0) System.exit(1);
    }

    private static void shutdownDuringRender(AtomicLong clock) throws Exception {
        Viewer viewer = new Viewer();
        Bukkit.testPlayers = List.of(viewer.player);
        CountdownService service = new CountdownService(clock::get);
        service.start();
        viewer.scheduler.drain(); // initial sweep
        viewer.showEntered = new java.util.concurrent.CountDownLatch(1);
        viewer.resumeShow = new java.util.concurrent.CountDownLatch(1);
        service.create(60, "Racing shutdown", BossBar.Color.RED);

        Logger logger = Logger.getLogger(CountdownService.class.getName());
        Level previousLevel = logger.getLevel();
        boolean previousParents = logger.getUseParentHandlers();
        List<java.util.logging.LogRecord> records = java.util.Collections.synchronizedList(new ArrayList<>());
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            public void publish(java.util.logging.LogRecord record) { records.add(record); }
            public void flush() { }
            public void close() { }
        };
        logger.addHandler(handler);
        logger.setLevel(Level.ALL);
        logger.setUseParentHandlers(false);
        Thread renderer = new Thread(viewer.scheduler::drain, "fake-region");
        Thread stopper = new Thread(service::shutdown, "fake-global");
        try {
            renderer.start();
            check("render reaches in-flight show", viewer.showEntered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            stopper.start();
            long deadline = System.nanoTime() + 5 * SECOND;
            while (stopper.getState() != Thread.State.BLOCKED && stopper.isAlive() && System.nanoTime() < deadline) {
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L);
            }
            check("shutdown waits for in-flight viewer update", stopper.getState() == Thread.State.BLOCKED);
        } finally {
            viewer.resumeShow.countDown();
            renderer.join(5_000);
            if (stopper.getState() != Thread.State.NEW) stopper.join(5_000);
            logger.removeHandler(handler);
            logger.setLevel(previousLevel);
            logger.setUseParentHandlers(previousParents);
        }
        check("concurrent shutdown completes", !renderer.isAlive() && !stopper.isAlive());
        check("a bar shown during shutdown is reported as deferred", records.stream().anyMatch(record ->
                record.getLevel().intValue() >= Level.WARNING.intValue() && record.getMessage().contains("/countdown stop all")));
        check("racing shutdown never touches the other region", viewer.wrongOwner == 0);
    }

    private static void withOwner(UUID id, Runnable task) {
        UUID previous = OWNER.get();
        OWNER.set(id);
        try { task.run(); } finally { if (previous == null) OWNER.remove(); else OWNER.set(previous); }
    }
    private static void check(String name, boolean value) {
        if (value) passed++; else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(String name, Object actual, Object expected) { check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected)); }
    private static void near(String name, float actual, float expected) { check(name + " actual=" + actual, Math.abs(actual - expected) < 0.0001f); }
    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return 0;
    }
    private static final class PluginDouble extends JavaPlugin {
        @Override public Logger getLogger() { return Logger.getLogger("folia-countdown-test"); }
    }
    private static final class Task implements ScheduledTask {
        final Consumer<ScheduledTask> action;
        final long period;
        volatile boolean cancelled;
        Task(Consumer<ScheduledTask> action, long period) { this.action = action; this.period = period; }
        public CancelledState cancel() { cancelled = true; return CancelledState.CANCELLED_BY_CALLER; }
        void fire() { if (!cancelled) action.accept(this); }
    }
    private static final class Global implements GlobalRegionScheduler {
        final List<Task> timers = new ArrayList<>();
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task) { return new Task(task, 0); }
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delay) { return new Task(task, 0); }
        public ScheduledTask runAtFixedRate(Plugin plugin, Consumer<ScheduledTask> task, long delay, long period) {
            Task result = new Task(task, period);
            timers.add(result);
            return result;
        }
        void fire() { for (Task task : List.copyOf(timers)) task.fire(); }
    }
    private static final class Region implements EntityScheduler {
        final UUID owner;
        final Queue<Task> queue = new ConcurrentLinkedQueue<>();
        Region(UUID owner) { this.owner = owner; }
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> action, Runnable retired) {
            Task task = new Task(action, 0);
            queue.add(task);
            return task;
        }
        int size() { return queue.size(); }
        void drain() {
            withOwner(owner, () -> {
                Task task;
                int count = 0;
                while ((task = queue.poll()) != null) {
                    if (++count > 10_000) throw new IllegalStateException("scheduler loop");
                    task.fire();
                }
            });
        }
    }
    private static final class Viewer implements InvocationHandler {
        final UUID id = UUID.randomUUID();
        final Region scheduler = new Region(id);
        final List<BossBar> visible = new ArrayList<>();
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        volatile java.util.concurrent.CountDownLatch showEntered, resumeShow;
        int wrongOwner;
        List<BossBar> ownBars() { return visible.stream().filter(bar -> bar.name().insertion() != null).toList(); }
        void requireOwner() {
            if (!id.equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong region"); }
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> "Folia player";
                case "isOnline" -> true;
                case "getScheduler" -> scheduler;
                case "showBossBar" -> {
                    requireOwner();
                    visible.add((BossBar) args[0]);
                    if (showEntered != null) {
                        showEntered.countDown();
                        try { resumeShow.await(); }
                        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IllegalStateException(ex); }
                    }
                    yield null;
                }
                case "hideBossBar" -> { requireOwner(); visible.remove(args[0]); yield null; }
                case "activeBossBars" -> { requireOwner(); yield java.util.Collections.unmodifiableList(visible); }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
    }
}
