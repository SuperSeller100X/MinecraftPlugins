package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.countdown.CountdownCommand;
import dev.superseller.veltryx.countdown.CountdownDuration;
import dev.superseller.veltryx.countdown.CountdownService;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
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

/** Stateful offline doubles; these tests do not replace a live Paper/Folia test. */
public final class CountdownTest {
    private static final long SECOND = 1_000_000_000L;
    private static final Path RESOURCES = Path.of("src/main/resources");
    private static int passed, failed;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("veltryx-countdown-");
        try {
            durationParsing();
            serviceAndCommands(dir);
        } finally {
            Bukkit.testScheduler = null;
            Bukkit.testOnlinePlayers = List.of();
            Bukkit.testEntityOwnership = null;
            Bukkit.testConsoleSender = null;
            Bukkit.testCommandDispatcher = null;
            try (var files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("Countdown: " + passed + " passed, " + failed + " failed.");
        if (failed != 0) System.exit(1);
    }

    private static void durationParsing() {
        Object[][] valid = {
            {"1", 1L}, {"00030", 30L}, {"30s", 30L}, {"45SEC", 45L},
            {"2seconds", 2L}, {"5m", 300L}, {"3mins", 180L}, {"2hours", 7_200L},
            {"1hr30min45s", 5_445L}, {"0h1m0s", 60L}, {"01:30", 90L},
            {"1:02:03", 3_723L}, {"720h", 2_592_000L}, {"720:00:00", 2_592_000L},
            {"43200:00", 2_592_000L}, {"  5M  ", 300L}
        };
        for (Object[] test : valid) eq("valid duration " + test[0], CountdownDuration.parseSeconds((String) test[0]), test[1]);
        String[] invalid = {null, "", " ", "0", "0s", "00:00", "-1s", "+5", "5d", "perm", "1.5h",
                "1:60", "1:60:00", "1::01", ":30", "1h 30m", "720h1s", "2592001", "720:00:01",
                "99999999999999999999999999999h", "12ms", "1s!", "1:2:3:4", "1".repeat(65)};
        for (String test : invalid) eq("invalid duration " + test, CountdownDuration.parseSeconds(test), CountdownDuration.INVALID);
        check("unit words case-insensitive", CountdownDuration.isUnit("MINUTES") && CountdownDuration.isUnit("hr"));
        check("unknown unit rejected", !CountdownDuration.isUnit("day") && !CountdownDuration.isUnit(null));
        eq("format seconds", CountdownService.formatTime(9), "00:09");
        eq("format minutes", CountdownService.formatTime(90), "01:30");
        eq("format hours", CountdownService.formatTime(3_723), "01:02:03");
        eq("format multiple days as hours", CountdownService.formatTime(2_592_000), "720:00:00");
    }

    private static void serviceAndCommands(Path dir) throws Exception {
        FakeScheduler scheduler = new FakeScheduler();
        FakePlugin plugin = new FakePlugin(dir);
        Bukkit.testScheduler = scheduler;
        Bukkit.testEntityOwnership = entity -> scheduler.inOwner;
        PlatformScheduler.init(plugin);
        Messages messages = new Messages(plugin);
        messages.reload();
        AtomicLong clock = new AtomicLong(50 * SECOND);
        PlayerState first = new PlayerState(scheduler);
        BossBar otherPlugin = BossBar.bossBar(Component.text("Other plugin"), 0.5f, BossBar.Color.WHITE, BossBar.Overlay.PROGRESS);
        first.visible.add(otherPlugin);
        Bukkit.testOnlinePlayers = List.of(first.player);

        CountdownService service = new CountdownService(clock::get);
        eq("creation rejected before timer starts", service.create(30, "Early", BossBar.Color.RED), CountdownService.UNAVAILABLE);
        service.start();
        eq("one global timer started", scheduler.timers.size(), 1);
        eq("timer updates every second in ticks", scheduler.timers.get(0).period, 20L);
        service.start();
        eq("starting twice does not duplicate the timer", scheduler.timers.size(), 1);
        scheduler.drain();
        check("startup preserves another plugin's bar", first.visible.equals(List.of(otherPlugin)));

        CountdownCommand command = new CountdownCommand(service, messages);
        Sender op = new Sender(true, true);
        Sender nonOp = new Sender(false, true);
        Sender deniedOp = new Sender(true, false);
        Sender console = new Sender(true, true);
        check("no-argument usage handled", run(command, op));
        check("usage is useful", op.last().contains("Try") && op.last().contains("list") && op.last().contains("stop"));
        run(command, nonOp, "30s", "Nope");
        check("permission grant alone does not let a non-op start a bar", service.list().isEmpty() && nonOp.last().contains("permission"));
        run(command, deniedOp, "30s", "Nope");
        check("explicit permission denial also blocks an op", service.list().isEmpty() && deniedOp.last().contains("permission"));
        check("non-op gets no tab completions", command.onTabComplete(nonOp, null, "countdown", new String[]{""}).isEmpty());
        check("op gets duration and management suggestions", command.onTabComplete(op, null, "countdown", new String[]{""}).containsAll(List.of("30s", "5m", "1h", "stop", "list")));
        check("list does not suggest a color argument", command.onTabComplete(op, null, "countdown", new String[]{"list", ""}).isEmpty());
        check("color suggestions match the typed prefix", command.onTabComplete(op, null, "countdown", new String[]{"5m", "--r"}).equals(List.of("--red")));

        String[] invalidTimes = {"0", "-5s", "5d", "permanent", "1h30", "999999999999999999999h"};
        for (String invalid : invalidTimes) {
            run(command, op, invalid, "Ignored");
            check("bad time is rejected " + invalid, op.last().contains("Use a time") && service.list().isEmpty());
        }
        run(command, op, "5m", "--orange", "Ignored");
        check("unknown color is rejected", op.last().contains("Colors:") && service.list().isEmpty());
        run(command, op, "5m", "x".repeat(101));
        check("long title rejected", op.last().contains("title") && service.list().isEmpty());
        run(command, op, "5m", "bad\nname");
        check("control characters rejected", op.last().contains("title") && service.list().isEmpty());

        run(command, op, "30s", "--red", "&aGame", "starts");
        check("creation confirmation is sent", op.last().contains("Started countdown"));
        eq("created one countdown", service.list().size(), 1);
        CountdownService.Snapshot initial = service.list().get(0);
        eq("first ID", initial.id(), 1L);
        eq("custom title", initial.title(), "&aGame starts");
        eq("custom color", initial.color(), BossBar.Color.RED);
        eq("initial remaining time", initial.remainingSeconds(), 30L);
        check("global command does not touch a player's bar directly", first.ownBars().isEmpty());
        scheduler.drain();
        eq("existing player sees one bar", first.ownBars().size(), 1);
        BossBar firstBar = first.ownBars().get(0);
        eq("bossbar color", firstBar.color(), BossBar.Color.RED);
        eq("bossbar overlay", firstBar.overlay(), BossBar.Overlay.PROGRESS);
        check("bar has formatted custom text and countdown", text(firstBar.name()).contains("§aGame starts §r§8| §f00:30"));
        check("bar is marked for safe cleanup", firstBar.name().insertion() != null);
        near("initial progress", firstBar.progress(), 1.0f);

        clock.addAndGet(10 * SECOND + SECOND / 2);
        scheduler.fireTimers();
        near("timer does not mutate a player off-region", firstBar.progress(), 1.0f);
        scheduler.drain();
        near("progress follows elapsed real time", firstBar.progress(), 0.65f);
        check("remaining seconds round upward", text(firstBar.name()).endsWith("00:20"));
        eq("reported remaining seconds round upward", service.list().get(0).remainingSeconds(), 20L);

        PlayerState second = new PlayerState(scheduler);
        service.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return second.player; } });
        check("join is scheduled on the viewer", second.ownBars().isEmpty());
        scheduler.drain();
        eq("new player sees in-progress bar", second.ownBars().size(), 1);
        BossBar secondBar = second.ownBars().get(0);
        check("each player owns an independent bar", firstBar != secondBar);
        near("joining progress is current", secondBar.progress(), 0.65f);
        check("joining time is current", text(secondBar.name()).endsWith("00:20"));
        service.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return second.player; } });
        scheduler.drain();
        eq("duplicate join does not duplicate a bar", second.ownBars().size(), 1);

        run(command, console, "create", "5", "minutes", "--blue", "Server", "restart");
        eq("console can create a second bar", service.list().size(), 2);
        CountdownService.Snapshot restart = service.list().get(1);
        eq("separate unit word is accepted", restart.remainingSeconds(), 300L);
        eq("second custom title", restart.title(), "Server restart");
        eq("second color", restart.color(), BossBar.Color.BLUE);
        scheduler.drain();
        eq("first player sees both bars", first.ownBars().size(), 2);
        eq("second player sees both bars", second.ownBars().size(), 2);
        check("stop completion includes active IDs", command.onTabComplete(op, null, "countdown", new String[]{"stop", ""})
                .containsAll(List.of("all", Long.toString(initial.id()), Long.toString(restart.id()))));
        run(command, op, "list");
        check("list provides a header and entries", op.messages.size() >= 3 && op.messages.get(op.messages.size() - 3).contains("Active countdowns"));
        run(command, op, "stop", Long.toString(initial.id()));
        check("stopping an ID confirms", op.last().contains("Stopped countdown"));
        check("stop is dispatched to player schedulers", first.ownBars().contains(firstBar) && second.ownBars().contains(secondBar));
        scheduler.drain();
        check("only the requested bar was hidden", first.ownBars().size() == 1 && second.ownBars().size() == 1
                && !first.ownBars().contains(firstBar) && !second.ownBars().contains(secondBar));
        run(command, op, "stop", "not-an-id");
        check("unknown ID is reported", op.last().contains("No active countdown"));

        clock.addAndGet(300 * SECOND);
        scheduler.fireTimers();
        scheduler.drain();
        check("elapsed countdown expires without counting ticks", service.list().isEmpty());
        check("expiry removes both viewers' bars", first.ownBars().isEmpty() && second.ownBars().isEmpty());
        check("expiry leaves unrelated bar alone", first.visible.contains(otherPlugin));
        run(command, op, "stop");
        check("stopping when empty is clear", op.last().contains("no active countdowns"));

        run(command, op, "start", "1h30m", "--color=green", "Long", "event");
        CountdownService.Snapshot longer = service.list().get(0);
        check("start alias, combined units, and color option work", longer.remainingSeconds() == 5_400L && longer.color() == BossBar.Color.GREEN);
        scheduler.drain();
        run(command, op, "stop", Long.toString(longer.id()));
        run(command, op, "60", "--", "--literal", "title");
        check("double dash permits a title starting with dashes", service.list().size() == 1 && service.list().get(0).title().equals("--literal title"));
        scheduler.drain();
        check("queued updates cannot resurrect a stopped countdown", first.ownBars().size() == 1 && text(first.ownBars().get(0).name()).contains("--literal title"));
        run(command, op, "stop", "all");
        scheduler.drain();
        check("stop all removes the current bar for everyone", first.ownBars().isEmpty() && second.ownBars().isEmpty());

        run(command, op, "1h", "--purple");
        check("omitted title has a useful default", service.list().get(0).title().equals("Countdown"));
        run(command, op, "stop", "all");
        scheduler.drain();
        for (int i = 0; i < CountdownService.MAX_ACTIVE; i++) {
            check("can create within capacity " + i, service.create(600, "Event " + i, BossBar.Color.YELLOW) > 0);
        }
        run(command, op, "60s", "Ninth");
        check("capacity limit is reported without evicting an existing bar", op.last().contains("at most") && service.list().size() == CountdownService.MAX_ACTIVE);
        scheduler.drain();
        check("all active bars appear for each viewer", first.ownBars().size() == CountdownService.MAX_ACTIVE && second.ownBars().size() == CountdownService.MAX_ACTIVE);
        long removed = service.list().get(3).id();
        check("stop existing ID succeeds", service.stop(removed));
        check("freed slot can be reused", service.create(600, "Replacement", BossBar.Color.BLUE) > 0);
        scheduler.drain();
        check("replacement does not disturb other bars", first.ownBars().size() == CountdownService.MAX_ACTIVE
                && first.ownBars().stream().anyMatch(bar -> text(bar.name()).contains("Replacement")));
        eq("stop all reports number removed", service.stopAll(), CountdownService.MAX_ACTIVE);
        scheduler.drain();
        check("clearing capacity leaves no own bars", first.ownBars().isEmpty() && second.ownBars().isEmpty());

        long quitId = service.create(60, "Quit test", BossBar.Color.PINK);
        scheduler.drain();
        scheduler.inOwner(() -> service.onQuit(new PlayerQuitEvent() { @Override public Player getPlayer() { return second.player; } }));
        check("quit hides that viewer's bar only", second.ownBars().isEmpty() && first.ownBars().size() == 1);
        scheduler.fireTimers();
        scheduler.drain();
        check("quit viewer is not updated again", second.ownBars().isEmpty());
        check("quit test countdown remains active", service.stop(quitId));
        scheduler.drain();

        PlayerState reconnect = new PlayerState(scheduler, second.id);
        long joinId = service.create(2, "Late join", BossBar.Color.WHITE);
        scheduler.drain();
        clock.addAndGet(3 * SECOND);
        service.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return reconnect.player; } });
        scheduler.drain();
        check("join after expiry cannot resurrect the old bar", reconnect.ownBars().isEmpty());
        check("expired ID cannot be stopped", !service.stop(joinId));
        scheduler.fireTimers();
        scheduler.drain();
        check("remaining viewer is cleaned after expiry", first.ownBars().isEmpty());

        service.create(60, "Shutdown", BossBar.Color.BLUE);
        scheduler.drain();
        scheduler.inOwner(service::shutdown);
        check("owned shutdown removes its own bar", first.ownBars().isEmpty() && first.visible.contains(otherPlugin));
        check("shutdown cancels global timer", scheduler.timers.get(0).cancelled);
        eq("creation rejected after shutdown", service.create(30, "Too late", BossBar.Color.RED), CountdownService.UNAVAILABLE);
        scheduler.fireTimers();
        scheduler.drain();
        check("no bars reappear after shutdown", first.ownBars().isEmpty());
        check("no player display methods ran off-owner", first.wrongThread == 0 && second.wrongThread == 0 && reconnect.wrongThread == 0);

        hotUnloadAndRecovery(scheduler, clock);
        timerFailure(scheduler, messages, clock);
        completionCases(scheduler, messages, clock);
    }

    private static void completionCases(FakeScheduler scheduler, Messages messages, AtomicLong clock) throws Exception {
        Bukkit.testOnlinePlayers = List.of();
        List<String> executed = java.util.Collections.synchronizedList(new ArrayList<>());
        CountdownService service = new CountdownService(clock::get, executed::add);
        service.start();
        CountdownCommand cmd = new CountdownCommand(service, messages);
        Sender op = new Sender(true, true), nonOp = new Sender(false, true);
        run(cmd, nonOp, "create", "1s", "--command", "/say", "forbidden");
        check("non-ops cannot schedule console commands", service.list().isEmpty());
        run(cmd, op, "create", "2s", "--red", "Event", "--command", "/say", "Start");
        eq("completion syntax retains title", service.list().get(0).title(), "Event");
        clock.addAndGet(SECOND); service.tick();
        check("command does not run early", executed.isEmpty());
        clock.addAndGet(SECOND);
        check("list observes expiration", service.list().isEmpty());
        eq("natural expiration runs console command without slash once", executed, List.of("say Start"));
        service.tick(); service.list();
        eq("repeated expiration checks never rerun it", executed.size(), 1);
        run(cmd, op, "1s", "Finale", "/say", "Done");
        check("slash after title is accepted", service.list().get(0).title().equals("Finale"));
        clock.addAndGet(SECOND); service.tick();
        eq("direct trailing command is run", executed, List.of("say Start", "say Done"));
        run(cmd, op, "20s", "--command");
        check("empty command is rejected", service.list().isEmpty() && op.last().contains("Provide one command"));
        run(cmd, op, "20s", "--command", "//invalid");
        check("double slash is rejected", service.list().isEmpty());
        run(cmd, op, "3s", "--command", "say", "cancelled");
        long cancelled = service.list().get(0).id();
        check("early stop succeeds", service.stop(cancelled));
        clock.addAndGet(4 * SECOND); service.tick();
        eq("stopped countdown never dispatches its command", executed.size(), 2);
        service.create(1, "Racing", BossBar.Color.BLUE, "say once");
        clock.addAndGet(SECOND);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(6);
        try {
            List<java.util.concurrent.Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < 20; i++) jobs.add(pool.submit(service::list));
            for (var job : jobs) job.get();
        } finally { pool.shutdownNow(); }
        eq("concurrent expiration observers dispatch only once", java.util.Collections.frequency(executed, "say once"), 1);
        service.create(100, "Shutdown", BossBar.Color.WHITE, "say never");
        service.shutdown(); clock.addAndGet(200 * SECOND); service.tick();
        check("shutdown cancels active commands", !executed.contains("say never"));

        Sender console = new Sender(true, true);
        Bukkit.testConsoleSender = console;
        Bukkit.testCommandDispatcher = (sender, line) -> { check("uses console sender", sender == console); executed.add("default:" + line); return true; };
        CountdownService actualDispatch = new CountdownService(clock::get);
        actualDispatch.start(); actualDispatch.create(1, "Dispatch", BossBar.Color.BLUE, "/say global");
        clock.addAndGet(SECOND); actualDispatch.tick();
        check("actual dispatch is scheduled, not run on the observer thread", !executed.contains("default:say global"));
        scheduler.drain();
        eq("default dispatch runs via scheduler", java.util.Collections.frequency(executed, "default:say global"), 1);
        actualDispatch.shutdown();
    }

    private static void hotUnloadAndRecovery(FakeScheduler scheduler, AtomicLong clock) {
        PlayerState player = new PlayerState(scheduler);
        BossBar unrelated = BossBar.bossBar(Component.text("Unrelated"), 1f, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
        player.visible.add(unrelated);
        Bukkit.testOnlinePlayers = List.of(player.player);
        CountdownService old = new CountdownService(clock::get);
        old.start();
        old.create(60, "Old instance", BossBar.Color.RED);
        scheduler.drain();
        eq("old instance has a visible bar", player.ownBars().size(), 1);
        // Simulate Folia's global disable thread, which does not own the player.
        List<java.util.logging.LogRecord> unloadLogs = captureServiceLogs(old::shutdown);
        check("off-region disable warns the operator about deferred cleanup", unloadLogs.stream().anyMatch(record ->
                record.getLevel().intValue() >= Level.WARNING.intValue() && record.getMessage().contains("/countdown stop all")));
        check("off-region disable never touches live player state", player.ownBars().size() == 1 && player.wrongThread == 0);
        CountdownService fresh = new CountdownService(clock::get);
        fresh.start();
        check("re-enable does not sweep players off-region", player.ownBars().size() == 1);
        scheduler.drain();
        check("next enable cleans only the marked stale bar", player.ownBars().isEmpty() && player.visible.equals(List.of(unrelated)));
        fresh.create(60, "New instance", BossBar.Color.BLUE);
        scheduler.drain();
        eq("a new bar can be shown after cleanup", player.ownBars().size(), 1);
        scheduler.inOwner(fresh::shutdown);
        check("new instance cleans up independently", player.ownBars().isEmpty() && player.visible.contains(unrelated));

        CountdownService queued = new CountdownService(clock::get);
        queued.start();
        queued.create(60, "Never shown", BossBar.Color.RED);
        scheduler.inOwner(queued::shutdown);
        scheduler.drain();
        check("queued work cannot show a bar after shutdown", player.ownBars().isEmpty() && player.wrongThread == 0);
    }

    private static void timerFailure(FakeScheduler scheduler, Messages messages, AtomicLong clock) {
        scheduler.failTimer = true;
        CountdownService unavailable = new CountdownService(clock::get);
        List<java.util.logging.LogRecord> failureLogs = captureServiceLogs(unavailable::start);
        check("timer failure is logged", failureLogs.stream().anyMatch(record -> record.getLevel().intValue() >= Level.SEVERE.intValue()));
        eq("timer failure rejects creation instead of leaving a stuck bar", unavailable.create(10, "No timer", BossBar.Color.RED), CountdownService.UNAVAILABLE);
        Sender op = new Sender(true, true);
        run(new CountdownCommand(unavailable, messages), op, "10s", "No timer");
        check("operator is told countdowns are unavailable", op.last().contains("unavailable"));
        scheduler.failTimer = false;
        unavailable.start();
        check("a successful retry restores countdowns", unavailable.create(10, "Recovered", BossBar.Color.GREEN) > 0);
        scheduler.drain();
        scheduler.inOwner(unavailable::shutdown);
        scheduler.drain();
    }

    private static List<java.util.logging.LogRecord> captureServiceLogs(Runnable task) {
        Logger logger = Logger.getLogger(CountdownService.class.getName());
        Level previousLevel = logger.getLevel();
        boolean previousParents = logger.getUseParentHandlers();
        List<java.util.logging.LogRecord> records = new ArrayList<>();
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            public void publish(java.util.logging.LogRecord record) { records.add(record); }
            public void flush() { }
            public void close() { }
        };
        logger.addHandler(handler);
        logger.setLevel(Level.ALL);
        logger.setUseParentHandlers(false);
        try { task.run(); }
        finally {
            logger.removeHandler(handler);
            logger.setLevel(previousLevel);
            logger.setUseParentHandlers(previousParents);
        }
        return records;
    }

    private static boolean run(CountdownCommand command, CommandSender sender, String... args) {
        return command.onCommand(sender, null, "countdown", args);
    }

    private static String text(Component component) { return ((StubComponent) component).content; }
    private static void check(String name, boolean result) {
        if (result) passed++;
        else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(String name, Object actual, Object expected) {
        check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected));
    }
    private static void near(String name, float actual, float expected) {
        check(name + " expected=" + expected + " actual=" + actual, Math.abs(actual - expected) < 0.0001f);
    }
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

    private static final class FakePlugin extends JavaPlugin {
        private final Path data;
        private final Logger logger = Logger.getLogger("countdown-test");
        FakePlugin(Path data) { this.data = data; logger.setLevel(Level.OFF); }
        @Override public java.io.File getDataFolder() { return data.toFile(); }
        @Override public Logger getLogger() { return logger; }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(RESOURCES.resolve(name)); } catch (Exception ex) { return null; }
        }
    }
    private static final class FakeScheduler implements BukkitScheduler {
        final Deque<Runnable> tasks = new ArrayDeque<>();
        final List<Timer> timers = new ArrayList<>();
        boolean inOwner, failTimer;
        private BukkitTask add(Runnable task) { tasks.addLast(task); return () -> { }; }
        public BukkitTask runTask(Plugin plugin, Runnable task) { return add(task); }
        public BukkitTask runTaskAsynchronously(Plugin plugin, Runnable task) { return add(task); }
        public BukkitTask runTaskLater(Plugin plugin, Runnable task, long delay) { return add(task); }
        public BukkitTask runTaskTimer(Plugin plugin, Runnable task, long delay, long period) {
            if (failTimer) throw new IllegalStateException("injected timer failure");
            Timer timer = new Timer(task, period);
            timers.add(timer);
            return timer;
        }
        void drain() {
            int count = 0;
            while (!tasks.isEmpty()) {
                if (++count > 100_000) throw new IllegalStateException("unexpected scheduler loop");
                inOwner(tasks.removeFirst());
            }
        }
        void inOwner(Runnable task) {
            boolean before = inOwner;
            inOwner = true;
            try { task.run(); } finally { inOwner = before; }
        }
        void fireTimers() {
            for (Timer timer : List.copyOf(timers)) if (!timer.cancelled) timer.task.run();
        }
    }
    private static final class Timer implements BukkitTask {
        final Runnable task;
        final long period;
        boolean cancelled;
        Timer(Runnable task, long period) { this.task = task; this.period = period; }
        public void cancel() { cancelled = true; }
    }
    private static final class Sender implements ConsoleCommandSender {
        final boolean op, permission;
        final List<String> messages = new ArrayList<>();
        Sender(boolean op, boolean permission) { this.op = op; this.permission = permission; }
        public boolean isOp() { return op; }
        public boolean hasPermission(String permission) { return this.permission; }
        public String getName() { return "test sender"; }
        public void sendMessage(Component message) { messages.add(text(message)); }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
    }
    private static final class PlayerState implements InvocationHandler {
        final UUID id;
        final FakeScheduler scheduler;
        final Player player;
        final List<BossBar> visible = new ArrayList<>();
        boolean online = true;
        int wrongThread;
        PlayerState(FakeScheduler scheduler) { this(scheduler, UUID.randomUUID()); }
        PlayerState(FakeScheduler scheduler, UUID id) {
            this.scheduler = scheduler;
            this.id = id;
            this.player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        List<BossBar> ownBars() {
            return visible.stream().filter(bar -> bar.name().insertion() != null).toList();
        }
        private void requireOwner() {
            if (!scheduler.inOwner) { wrongThread++; throw new IllegalStateException("display operation off owner"); }
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> "Test player";
                case "isOnline" -> online;
                case "showBossBar" -> { requireOwner(); if (!visible.contains(args[0])) visible.add((BossBar) args[0]); yield null; }
                case "hideBossBar" -> { requireOwner(); visible.remove(args[0]); yield null; }
                case "activeBossBars" -> { requireOwner(); yield java.util.Collections.unmodifiableList(visible); }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
    }
}
