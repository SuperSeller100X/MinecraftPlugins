package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rules.RuleAgreementStore;
import dev.superseller.veltryx.rules.RulesCommand;
import dev.superseller.veltryx.rules.RulesListener;
import dev.superseller.veltryx.rules.RulesService;
import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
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
import java.util.Locale;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Exercises entity-owned prompts and async-chat reminders using Folia scheduler doubles. */
public final class FoliaRulesTest {
    private static final ThreadLocal<UUID> OWNER = new ThreadLocal<>();
    private static final Logger LOG = Logger.getLogger("folia-rules-test");
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("folia-rules-");
        try {
            Bukkit.testGlobal = new Global();
            PluginDouble plugin = new PluginDouble(dir);
            PlatformScheduler.init(plugin);
            check("entity scheduler path is active", PlatformScheduler.isFolia());
            Messages messages = new Messages(plugin);
            messages.reload();
            RuleAgreementStore store = new RuleAgreementStore(dir.resolve("agreements.properties"), LOG);
            store.load();
            RulesService rules = new RulesService(store, messages, LOG);
            RulesListener listener = new RulesListener(rules);
            RulesCommand command = new RulesCommand(rules, messages);
            Viewer a = new Viewer(Locale.GERMAN), b = new Viewer(Locale.ENGLISH);
            a.riding = true;
            Bukkit.testPlayers = List.of(a.player, b.player);

            rules.promptOnlinePlayers(); // on the global thread, not either viewer's region
            check("global thread only queues prompts", a.books.isEmpty() && b.books.isEmpty()
                    && a.scheduler.queue.size() == 1 && b.scheduler.queue.size() == 1);
            b.scheduler.drain();
            check("B receives their own English book", b.books.size() == 1 && plain(b.books.get(0).pages().get(0)).contains("Server Rules"));
            check("B's task does not touch A", a.books.isEmpty());
            a.scheduler.drain();
            check("A receives their own German book", a.books.size() == 1 && plain(a.books.get(0).pages().get(0)).contains("Serverregeln"));
            check("dismount and close run only on the correct region", a.leftVehicle == 1 && a.closed == 1 && b.closed == 1);

            AsyncChatEvent chat = new AsyncChatEvent() { @Override public Player getPlayer() { return a.player; } };
            Thread chatThread = new Thread(() -> listener.onChat(chat), "async-chat-test");
            chatThread.start();
            chatThread.join(5_000);
            check("async chat handler finishes", !chatThread.isAlive());
            check("async chat is cancelled without direct messaging", chat.isCancelled() && a.messages.isEmpty());
            a.scheduler.drain();
            check("reminder is delivered on A's region in German", a.messages.size() == 1 && a.messages.get(0).contains("Bitte öffne"));
            withOwner(a.id, () -> command.onCommand(a.player, null, "rules", new String[]{"agree"}));
            check("A's own acceptance is persisted", store.hasAgreed(a.id) && !store.hasAgreed(b.id));
            withOwner(b.id, () -> command.onCommand(b.player, null, "rules", new String[]{"agree"}));
            check("B's acceptance is independent and persisted", store.hasAgreed(a.id) && store.hasAgreed(b.id));
            RuleAgreementStore restarted = new RuleAgreementStore(dir.resolve("agreements.properties"), LOG);
            restarted.load();
            check("both region writes survive restart", restarted.hasAgreed(a.id) && restarted.hasAgreed(b.id));

            Viewer c = new Viewer(Locale.ENGLISH);
            rules.promptWhenReady(c.player);
            withOwner(c.id, () -> command.onCommand(c.player, null, "rules", new String[]{"agree"}));
            check("first early agree opens the book but does not consent", !store.hasAgreed(c.id) && c.books.size() == 1);
            withOwner(c.id, () -> command.onCommand(c.player, null, "rules", new String[]{"agree"}));
            check("a second explicit agree persists", store.hasAgreed(c.id) && c.books.size() == 1);
            c.scheduler.drain();
            check("queued join prompt cannot reopen after agreement", c.books.size() == 1);

            Viewer d = new Viewer(Locale.ENGLISH);
            withOwner(d.id, () -> listener.onJoin(new org.bukkit.event.player.PlayerJoinEvent() {
                @Override public Player getPlayer() { return d.player; }
            }));
            d.scheduler.drain();
            check("Folia join gates without opening during terrain loading", d.books.isEmpty() && rules.needsAgreement(d.player));
            withOwner(d.id, () -> listener.onClientLoaded(new PlayerClientLoadedWorldEvent() {
                @Override public Player getPlayer() { return d.player; }
            }));
            check("client-ready event queues the book", d.books.isEmpty());
            d.scheduler.drain();
            check("client-ready event opens the book on the owner", d.books.size() == 1);
            check("all player GUI and message calls stay on their own region", a.wrongOwner == 0 && b.wrongOwner == 0
                    && c.wrongOwner == 0 && d.wrongOwner == 0);
            System.out.println("Folia rules scheduler doubles: " + passed + " passed.");
        } finally {
            Bukkit.testPlayers = List.of();
            try (var files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
    }

    private static String plain(Component component) { return ((StubComponent) component).content; }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }
    private static void withOwner(UUID id, Runnable task) {
        UUID before = OWNER.get();
        OWNER.set(id);
        try { task.run(); } finally { if (before == null) OWNER.remove(); else OWNER.set(before); }
    }
    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == int.class) return 0;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return null;
    }
    private static final class PluginDouble extends JavaPlugin {
        final Path dir;
        PluginDouble(Path dir) { this.dir = dir; }
        @Override public java.io.File getDataFolder() { return dir.toFile(); }
        @Override public Logger getLogger() { return LOG; }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); }
            catch (Exception e) { return null; }
        }
    }
    private static final class Task implements ScheduledTask {
        final Consumer<ScheduledTask> action;
        boolean cancelled;
        Task(Consumer<ScheduledTask> action) { this.action = action; }
        public CancelledState cancel() { cancelled = true; return CancelledState.CANCELLED_BY_CALLER; }
        void fire() { if (!cancelled) action.accept(this); }
    }
    private static final class Global implements GlobalRegionScheduler {
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task) { return new Task(task); }
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delay) { return new Task(task); }
        public ScheduledTask runAtFixedRate(Plugin plugin, Consumer<ScheduledTask> task, long delay, long period) { return new Task(task); }
    }
    private static final class Region implements EntityScheduler {
        final UUID owner;
        final Queue<Task> queue = new ConcurrentLinkedQueue<>();
        Region(UUID owner) { this.owner = owner; }
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> action, Runnable retired) {
            Task task = new Task(action); queue.add(task); return task;
        }
        void drain() {
            withOwner(owner, () -> {
                Task task;
                while ((task = queue.poll()) != null) task.fire();
            });
        }
    }
    private static final class Viewer implements InvocationHandler {
        final UUID id = UUID.randomUUID();
        final Region scheduler = new Region(id);
        final Locale locale;
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        final List<Book> books = new ArrayList<>();
        final List<String> messages = new ArrayList<>();
        boolean riding;
        int wrongOwner, closed, leftVehicle;
        Viewer(Locale locale) { this.locale = locale; }
        void requireOwner() {
            if (!id.equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong region"); }
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> "Folia player";
                case "isOnline" -> true;
                case "getScheduler" -> scheduler;
                case "locale" -> { requireOwner(); yield locale; }
                case "openBook" -> { requireOwner(); books.add((Book) args[0]); yield null; }
                case "closeInventory" -> { requireOwner(); closed++; yield null; }
                case "sendMessage" -> { requireOwner(); messages.add(plain((Component) args[0])); yield null; }
                case "isInsideVehicle" -> { requireOwner(); yield riding; }
                case "leaveVehicle" -> { requireOwner(); leftVehicle++; riding = false; yield true; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
    }
}
