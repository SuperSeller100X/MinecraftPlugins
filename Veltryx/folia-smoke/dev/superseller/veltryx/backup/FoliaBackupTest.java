package dev.superseller.veltryx.backup;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Folia-shaped schedulers and real ZIP I/O; no live Folia server is started. */
public final class FoliaBackupTest {
    private static final ThreadLocal<UUID> OWNER = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> GLOBAL = ThreadLocal.withInitial(() -> false);
    private static final Logger LOG = Logger.getLogger("folia-backup-test");
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path root = Files.createTempDirectory("folia-backup-");
        Path pluginFolder = root.resolve("plugins/Veltryx");
        Files.createDirectories(pluginFolder);
        Files.writeString(root.resolve("server.properties"), "motd=folia\n");
        Global global = new Global(); Bukkit.testGlobal = global;
        PluginDouble plugin = new PluginDouble(pluginFolder);
        PlatformScheduler.init(plugin);
        check("Folia runtime marker detected", PlatformScheduler.isFolia());
        Messages messages = new Messages(plugin); messages.reload();
        VeltryxConfig config = new VeltryxConfig(new YamlConfiguration());
        var executor = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        executor.submit(() -> { entered.countDown(); try { release.await(); } catch (InterruptedException ex) { Thread.currentThread().interrupt(); } });
        check("worker barrier ready", entered.await(5, TimeUnit.SECONDS));
        try (BackupService service = new BackupService(root, pluginFolder, LOG, executor,
                (from, to) -> Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING))) {
            BackupCommand command = new BackupCommand(service, config, messages);
            Command descriptor = new Command() { };
            Viewer alice = new Viewer(true, false), bob = new Viewer(false, true);
            Console console = new Console();
            owner(alice.id, () -> command.onCommand(alice.player, descriptor, "backup", new String[0]));
            check("operator starts from their own region", alice.last().contains("Backup started"));
            owner(bob.id, () -> command.onCommand(bob.player, descriptor, "backup", new String[0]));
            check("non-op is denied despite permission", bob.last().contains("permission"));
            global(() -> command.onCommand(console, descriptor, "backup", new String[0]));
            check("global console receives busy response", console.last().contains("already running"));
            release.countDown();
            Task reply = alice.region.queue.poll(15, TimeUnit.SECONDS);
            check("completion is queued on the operator entity scheduler", reply != null);
            check("worker did not send directly to the player", alice.messages.size() == 1);
            owner(alice.id, reply::fire);
            check("success message runs on the owning region", alice.messages.stream().anyMatch(s -> s.contains("Created")));
            check("archive is created at the default folder", Files.isRegularFile(pluginFolder.resolve("backup.zip")));
            check("no player messages were sent on the wrong region", alice.wrongOwner == 0 && bob.wrongOwner == 0);
            check("worker never read player state outside the owning region", alice.wrongState == 0 && bob.wrongState == 0);

            owner(alice.id, () -> command.onCommand(alice.player, descriptor, "backup", new String[0]));
            Task offlineReply = alice.region.queue.poll(15, TimeUnit.SECONDS);
            check("another completion is scheduled on the owning region", offlineReply != null);
            alice.online = false;
            int priorMessages = alice.messages.size();
            owner(alice.id, offlineReply::fire);
            check("a player who left receives no delayed message", alice.messages.size() == priorMessages);
            alice.online = true;

            global(() -> command.onCommand(console, descriptor, "backup", new String[0]));
            check("console starts next backup on the global region", console.last().contains("Backup started"));
            Task consoleReply = global.queue.poll(15, TimeUnit.SECONDS);
            check("console completion is scheduled globally", consoleReply != null);
            global(consoleReply::fire);
            check("console receives completion on global region", console.messages.stream().anyMatch(s -> s.contains("Created")));
            check("console was never messaged off the global region", console.wrongGlobal == 0);
            check("second ZIP retains the previous archive", Files.isRegularFile(pluginFolder.resolve("backup.previous.zip")));
            System.out.println("Folia backup scheduling doubles: " + passed + " passed.");
        } finally {
            release.countDown(); Bukkit.testGlobal = null;
            try (var paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ex) { throw new RuntimeException(ex); }
                });
            }
        }
    }
    private static void owner(UUID id, Runnable action) {
        UUID old = OWNER.get(); OWNER.set(id);
        try { action.run(); } finally { if (old == null) OWNER.remove(); else OWNER.set(old); }
    }
    private static void global(Runnable action) {
        boolean old = GLOBAL.get(); GLOBAL.set(true);
        try { action.run(); } finally { GLOBAL.set(old); }
    }
    private static void check(String label, boolean ok) { if (!ok) throw new AssertionError(label); passed++; }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false; if (type == long.class) return 0L;
        if (type == double.class) return 0d; if (type == float.class) return 0f;
        if (type == short.class) return (short) 0; if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0'; return 0;
    }
    private static final class PluginDouble extends JavaPlugin {
        final Path folder;
        PluginDouble(Path folder) { this.folder = folder; }
        @Override public java.io.File getDataFolder() { return folder.toFile(); }
        @Override public Logger getLogger() { return LOG; }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); }
            catch (Exception ex) { return null; }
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
        final BlockingQueue<Task> queue = new LinkedBlockingQueue<>();
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> action) {
            Task task = new Task(action); queue.add(task); return task;
        }
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> action, long delay) { return run(plugin, action); }
        public ScheduledTask runAtFixedRate(Plugin plugin, Consumer<ScheduledTask> action, long delay, long period) { return run(plugin, action); }
    }
    private static final class Region implements EntityScheduler {
        final BlockingQueue<Task> queue = new LinkedBlockingQueue<>();
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> action, Runnable retired) {
            Task task = new Task(action); queue.add(task); return task;
        }
    }
    private static final class Viewer implements InvocationHandler {
        final UUID id = UUID.randomUUID(); final Region region = new Region();
        final boolean op, permission; final Player player; final List<String> messages = new ArrayList<>();
        volatile boolean online = true;
        int wrongOwner, wrongState;
        Viewer(boolean op, boolean permission) {
            this.op = op; this.permission = permission;
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> "Operator";
                case "getScheduler" -> region;
                case "isOnline", "isOp" -> {
                    if (!id.equals(OWNER.get())) { wrongState++; throw new IllegalStateException("player state read off-region"); }
                    yield method.getName().equals("isOnline") ? online : op;
                }
                case "hasPermission" -> permission;
                case "sendMessage" -> {
                    if (!id.equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong region"); }
                    messages.add(((StubComponent) args[0]).content); yield null;
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
    private static final class Console implements ConsoleCommandSender {
        final List<String> messages = new ArrayList<>(); int wrongGlobal;
        public boolean isOp() { return true; }
        public boolean hasPermission(String permission) { return false; }
        public String getName() { return "Console"; }
        public void sendMessage(Component message) {
            if (!GLOBAL.get()) { wrongGlobal++; throw new IllegalStateException("wrong global thread"); }
            messages.add(((StubComponent) message).content);
        }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
    }
}
