package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.vote.VoteCommand;
import dev.superseller.veltryx.vote.VoteService;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** Voting commands, timers, ballots and client bossbar doubles, not a live server. */
public final class VoteTest {
    private static final long SECOND = 1_000_000_000L;
    private static int passed;
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("vote-test-");
        try { exercise(dir); }
        finally {
            Bukkit.testOnlinePlayers = List.of(); Bukkit.testScheduler = null; Bukkit.testEntityOwnership = null;
            try (var paths = Files.walk(dir)) { paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (Exception ignored) { }
            }); }
        }
        System.out.println("Vote commands, ballots and bossbar doubles: " + passed + " passed.");
    }
    private static void exercise(Path dir) throws Exception {
        FakePlugin plugin = new FakePlugin(dir); Scheduler scheduler = new Scheduler();
        Bukkit.testScheduler = scheduler; Bukkit.testEntityOwnership = entity -> scheduler.owner;
        PlatformScheduler.init(plugin);
        Messages messages = new Messages(plugin); messages.reload();
        AtomicLong clock = new AtomicLong(50 * SECOND);
        VoteService service = new VoteService(messages, clock::get);
        eq("create requires timer", service.create("Early", List.of("Yes", "No"), 0).status(), VoteService.CreateStatus.UNAVAILABLE);
        Viewer alice = new Viewer("Alice", scheduler, false), bob = new Viewer("Bob", scheduler, false);
        Bukkit.testOnlinePlayers = List.of(alice.player, bob.player);
        service.start(); service.start(); scheduler.drain();
        eq("one update timer", scheduler.timers.size(), 1);
        VoteCommand command = new VoteCommand(service, messages);
        Sender op = new Sender(true, true), denied = new Sender(false, true), noPermission = new Sender(true, false);
        run(command, denied, "create", "Question", "Yes", "No");
        check("permission alone does not allow creation", denied.last().contains("permission") && service.list().isEmpty());
        run(command, noPermission, "create", "Question", "Yes", "No");
        check("explicit vote permission denial is respected", noPermission.last().contains("permission"));
        run(command, op, "create", "\"Restart", "server?\"", "Yes", "\"No", "thanks\"", "--time", "2m");
        eq("quoted title and options create one vote", service.list().size(), 1);
        VoteService.Snapshot vote = service.list().get(0);
        eq("question preserves spaces", vote.question(), "Restart server?");
        eq("multi-word option preserves spaces", vote.options().get(1).name(), "No thanks");
        eq("time is configured", vote.remainingSeconds(), 120L);
        check("bar update is scheduled", alice.bars.isEmpty());
        scheduler.drain();
        check("all online players see their own bossbars", alice.bars.size() == 1 && bob.bars.size() == 1 && alice.bars.get(0) != bob.bars.get(0));
        check("bossbar includes question and every option", text(alice.bars.get(0).name()).contains("Restart server?")
                && text(alice.bars.get(0).name()).contains("Yes: 0") && text(alice.bars.get(0).name()).contains("No thanks: 0"));
        check("bossbar is marked for cleanup", alice.bars.get(0).name().insertion() != null);
        long id = vote.id();
        run(command, alice.player, Long.toString(id), "Yes");
        run(command, bob.player, Long.toString(id), "\"No", "thanks\"");
        eq("two unique ballots counted", service.get("1").total(), 2);
        eq("first result counted", service.get("1").options().get(0).count(), 1);
        eq("second result counted", service.get("1").options().get(1).count(), 1);
        run(command, alice.player, "1", "1");
        check("same ballot is not duplicated", alice.last().contains("already") && service.get("1").total() == 2);
        run(command, alice.player, "1", "\"No", "thanks\"");
        eq("changing ballot keeps total", service.get("1").total(), 2);
        eq("changing ballot removes old selection", service.get("1").options().get(0).count(), 0);
        eq("changing ballot adds new selection", service.get("1").options().get(1).count(), 2);
        run(command, alice.player, "1", "invalid");
        check("invalid choice does not affect ballots", alice.last().contains("not in vote") && service.get("1").total() == 2);
        scheduler.drain();
        check("bossbars show updated counts", text(bob.bars.get(0).name()).contains("No thanks: 2"));
        eq("repeated ballot stays unchanged", service.cast(alice.id, "1", "No thanks"), VoteService.CastStatus.ALREADY);
        eq("invalid ballot is rejected", service.cast(alice.id, "1", "Not an option"), VoteService.CastStatus.INVALID_OPTION);
        check("unchanged or invalid ballots do not flood viewer queues", scheduler.tasks.isEmpty());
        for (int i = 0; i < 100; i++) service.cast(alice.id, "1", i % 2 == 0 ? "Yes" : "No thanks");
        eq("ballot bursts coalesce to one redraw per viewer", scheduler.tasks.size(), 2);
        scheduler.drain();
        check("coalesced redraw shows the latest ballot counts", text(bob.bars.get(0).name()).contains("No thanks: 2"));
        scheduler.failTasks = true; service.cast(alice.id, "1", "Yes");
        check("a failed redraw schedules no viewer tasks", scheduler.tasks.isEmpty());
        scheduler.failTasks = false; service.tick(); scheduler.drain();
        check("a later tick retries after a scheduling failure", text(bob.bars.get(0).name()).contains("Yes: 1"));
        service.cast(alice.id, "1", "No thanks"); scheduler.drain();
        check("tab completion exposes active vote and options", command.onTabComplete(alice.player, null, "vote", new String[]{""}).contains("1")
                && command.onTabComplete(alice.player, null, "vote", new String[]{"1", "Y"}).contains("Yes"));
        run(command, op, "create", "\"bad");
        check("unmatched quotes rejected", op.last().contains("Unclosed quote"));
        run(command, op, "create", "Question", "Yes", "Yes");
        check("duplicate options rejected", op.last().contains("distinct options"));
        run(command, op, "create", "Question", "Yes", "No", "--time", "0");
        check("invalid timer rejected", op.last().contains("--time followed"));
        run(command, denied, "close", "1");
        check("non-operator cannot close", service.get("1") != null);
        run(command, op, "create", "Second", "A", "B", "C");
        scheduler.drain();
        eq("multiple simultaneous votes appear", alice.bars.size(), 2);
        check("manual vote has no deadline", service.get("Second").remainingSeconds() == 0);
        Viewer late = new Viewer("Late", scheduler, false);
        service.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return late.player; } });
        scheduler.drain(); eq("joining player sees active votes", late.bars.size(), 2);
        clock.addAndGet(60 * SECOND); service.tick(); scheduler.drain();
        eq("timed vote counts down", service.get("1").remainingSeconds(), 60L);
        near("bossbar tracks time", alice.bars.stream().filter(b -> text(b.name()).contains("Restart server?")).findFirst().get().progress(), 0.5f);
        clock.addAndGet(60 * SECOND);
        // Several observers racing at the deadline may claim the close only once.
        var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
        try {
            List<java.util.concurrent.Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < 30; i++) jobs.add(pool.submit(service::list));
            for (var job : jobs) job.get();
        } finally { pool.shutdownNow(); }
        scheduler.drain();
        check("timed vote removed at deadline", service.get("1") == null && service.get("Second") != null);
        eq("one close announcement per viewer", alice.count("closed:"), 1L);
        eq("expired bar removed, manual bar retained", alice.bars.size(), 1);
        run(command, op, "close", "2"); scheduler.drain();
        eq("manual close removes every viewer's bar", alice.bars.size(), 0);
        eq("manual close announces once", alice.count("closed:"), 2L);
        eq("other viewer also receives result", bob.count("closed:"), 2L);
        run(command, op, "close", "2");
        check("closed vote cannot close twice", op.last().contains("No active vote"));
        VoteService.Creation brief = service.create("Brief", List.of("Yes", "No"), 0);
        check("immediate close claims the new vote", service.close(Long.toString(brief.id())));
        scheduler.drain();
        check("queued creation cannot resurrect a closed vote bar", alice.bars.isEmpty() && bob.bars.isEmpty());
        eq("direct API rejects duplicate labels ignoring case", service.create("Dupe", List.of("yes", "YES"), 0).status(), VoteService.CreateStatus.INVALID);
        eq("blank option rejected", service.create("Empty", List.of("", "No"), 0).status(), VoteService.CreateStatus.INVALID);
        for (int i = 0; i < VoteService.MAX_ACTIVE; i++) eq("capacity slot " + i,
                service.create("Poll" + i, List.of("Yes", "No"), 0).status(), VoteService.CreateStatus.CREATED);
        eq("capacity is enforced", service.create("Overflow", List.of("Yes", "No"), 0).status(), VoteService.CreateStatus.FULL);
        scheduler.drain();
        scheduler.owner = true;
        service.onQuit(new PlayerQuitEvent() { @Override public Player getPlayer() { return late.player; } });
        scheduler.owner = false;
        check("quit hides that player's bars", late.bars.isEmpty());
        scheduler.owner = true; service.shutdown(); scheduler.owner = false;
        check("shutdown removes owned bars", alice.bars.isEmpty() && bob.bars.isEmpty());
        check("timer cancelled", scheduler.timers.get(0).cancelled);
        eq("shutdown rejects new votes", service.create("Later", List.of("Yes", "No"), 0).status(), VoteService.CreateStatus.UNAVAILABLE);
        check("all player bossbar operations were scheduled", alice.wrongThread == 0 && bob.wrongThread == 0 && late.wrongThread == 0);

        Logger voteLog = Logger.getLogger(VoteService.class.getName()); Level previousLevel = voteLog.getLevel();
        voteLog.setLevel(Level.OFF);
        try {
            VoteService old = new VoteService(messages, clock::get); old.start();
            old.create("Unload", List.of("A", "B"), 0); scheduler.drain();
            BossBar unrelated = BossBar.bossBar(Component.text("Other plugin"), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
            alice.bars.add(unrelated);
            Bukkit.testEntityOwnership = entity -> false;
            old.shutdown();
            check("unowned bars are left for safe later cleanup", alice.bars.size() == 2);
            VoteService replacement = new VoteService(messages, clock::get); replacement.start(); scheduler.drain();
            check("re-enable removes only marked stale vote bars", alice.bars.equals(List.of(unrelated)) && bob.bars.isEmpty());
            Bukkit.testEntityOwnership = entity -> scheduler.owner;
            scheduler.owner = true; replacement.shutdown(); scheduler.owner = false;
            Bukkit.testOnlinePlayers = List.of(); Bukkit.testScheduler = null;
            VoteService failed = new VoteService(messages, clock::get); failed.start();
            eq("timer scheduling failure makes votes unavailable", failed.create("No timer", List.of("A", "B"), 0).status(), VoteService.CreateStatus.UNAVAILABLE);
            failed.shutdown();
        } finally { voteLog.setLevel(previousLevel); }
    }
    private static void run(VoteCommand command, CommandSender sender, String... args) {
        check("command handled", command.onCommand(sender, null, "vote", args));
    }
    private static String text(Component component) { return ((StubComponent) component).content; }
    private static void check(String name, boolean value) { if (!value) throw new AssertionError(name); passed++; }
    private static void eq(String name, Object value, Object expected) { check(name + " expected=" + expected + " actual=" + value, Objects.equals(value, expected)); }
    private static void near(String name, float actual, float expected) { check(name, Math.abs(actual - expected) < 0.0001f); }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false; if (type == long.class) return 0L;
        if (type == double.class) return 0d; if (type == float.class) return 0f;
        if (type == short.class) return (short) 0; if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0'; return 0;
    }
    private static final class FakePlugin extends JavaPlugin {
        final Path dir; final Logger log = Logger.getLogger("vote-test");
        FakePlugin(Path dir) { this.dir = dir; log.setLevel(Level.OFF); }
        @Override public java.io.File getDataFolder() { return dir.toFile(); }
        @Override public Logger getLogger() { return log; }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); } catch (Exception ex) { return null; }
        }
    }
    private static final class Timer implements BukkitTask {
        final Runnable task; volatile boolean cancelled;
        Timer(Runnable task) { this.task = task; }
        public void cancel() { cancelled = true; }
    }
    private static final class Scheduler implements BukkitScheduler {
        final ConcurrentLinkedQueue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        final List<Timer> timers = new CopyOnWriteArrayList<>();
        boolean owner, failTasks;
        BukkitTask add(Runnable task) {
            if (failTasks) throw new IllegalStateException("simulated scheduling failure");
            tasks.add(task); return () -> { };
        }
        public BukkitTask runTask(Plugin p, Runnable r) { return add(r); }
        public BukkitTask runTaskLater(Plugin p, Runnable r, long delay) { return add(r); }
        public BukkitTask runTaskAsynchronously(Plugin p, Runnable r) { return add(r); }
        public BukkitTask runTaskTimer(Plugin p, Runnable r, long delay, long period) { Timer t = new Timer(r); timers.add(t); return t; }
        void drain() {
            int budget = 100_000; Runnable task;
            while ((task = tasks.poll()) != null && --budget > 0) { owner = true; try { task.run(); } finally { owner = false; } }
            if (budget == 0) throw new AssertionError("unbounded scheduler loop");
        }
    }
    private static final class Sender implements ConsoleCommandSender {
        final boolean op, permission; final List<String> messages = new ArrayList<>();
        Sender(boolean op, boolean permission) { this.op = op; this.permission = permission; }
        public boolean isOp() { return op; } public boolean hasPermission(String permission) { return this.permission; }
        public String getName() { return "Console"; }
        public void sendMessage(Component message) { messages.add(text(message)); }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
    }
    private static final class Viewer implements InvocationHandler {
        final String name; final UUID id = UUID.randomUUID(); final Scheduler scheduler; final boolean op;
        final Player player; final List<BossBar> bars = new ArrayList<>(); final List<String> messages = new ArrayList<>();
        int wrongThread;
        Viewer(String name, Scheduler scheduler, boolean op) {
            this.name = name; this.scheduler = scheduler; this.op = op;
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        void owner() { if (!scheduler.owner) { wrongThread++; throw new IllegalStateException("wrong owner"); } }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
        long count(String fragment) { return messages.stream().filter(message -> message.contains(fragment)).count(); }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id; case "getName" -> name; case "isOnline" -> true;
                case "isOp" -> op; case "hasPermission" -> true;
                case "sendMessage" -> { messages.add(text((Component) args[0])); yield null; }
                case "showBossBar" -> { owner(); bars.add((BossBar) args[0]); yield null; }
                case "hideBossBar" -> { owner(); bars.remove(args[0]); yield null; }
                case "activeBossBars" -> { owner(); yield List.copyOf(bars); }
                case "equals" -> proxy == args[0]; case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
}
