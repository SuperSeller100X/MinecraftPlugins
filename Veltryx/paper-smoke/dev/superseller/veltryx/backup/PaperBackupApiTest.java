package dev.superseller.veltryx.backup;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** Real Paper API/Adventure objects with proxies; this does not start a server. */
public final class PaperBackupApiTest {
    private static final Logger LOG = Logger.getLogger("paper-backup-api");
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path root = Files.createTempDirectory("paper-backup-api-");
        Field serverField = Bukkit.class.getDeclaredField("server"); serverField.setAccessible(true);
        Object originalServer = serverField.get(null);
        try {
            descriptor();
            exercise(root, serverField);
            System.out.println("Paper API backup command and descriptor: " + passed + " passed.");
        } finally {
            serverField.set(null, originalServer);
            try (var paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ex) { throw new RuntimeException(ex); }
                });
            }
        }
    }

    private static void descriptor() throws Exception {
        PluginDescriptionFile descriptor;
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/plugin.yml"))) {
            descriptor = new PluginDescriptionFile(reader);
        }
        Map<String, Object> command = descriptor.getCommands().get("backup");
        check("Paper descriptor registers backup", command != null);
        check("descriptor documents the no-argument command", "/<command>".equals(command.get("usage")));
        check("executor, not a grantable permission alone, enforces OP", !command.containsKey("permission"));
        check("API is not an offline stub", !String.valueOf(Player.class.getProtectionDomain().getCodeSource().getLocation()).contains("offline-classes"));
        check("RCON is a separate Paper sender interface", !ConsoleCommandSender.class.isAssignableFrom(RemoteConsoleCommandSender.class));
        YamlConfiguration defaults = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/config.yml").toFile());
        check("real Paper parses the default backup folder", "".equals(new VeltryxConfig(defaults).backupFolder()));
        check("real Paper parses the 512 MiB default disk reserve", new VeltryxConfig(defaults).backupMinFreeBytes() == 512L * 1024 * 1024);
    }

    private static void exercise(Path root, Field serverField) throws Exception {
        Path plugin = root.resolve("plugins/Veltryx"); Files.createDirectories(plugin);
        Files.writeString(plugin.resolve("config.yml"), "example: enabled\n");
        Files.writeString(root.resolve("server.properties"), "motd=Paper API test\n");
        BlockingQueue<Runnable> queue = new LinkedBlockingQueue<>();
        BukkitTask task = (BukkitTask) Proxy.newProxyInstance(BukkitTask.class.getClassLoader(), new Class<?>[]{BukkitTask.class},
                (proxy, method, args) -> empty(method.getReturnType()));
        BukkitScheduler scheduler = (BukkitScheduler) Proxy.newProxyInstance(BukkitScheduler.class.getClassLoader(),
                new Class<?>[]{BukkitScheduler.class}, (proxy, method, args) -> {
                    if (method.getName().equals("runTask") && args[1] instanceof Runnable runnable) { queue.add(runnable); return task; }
                    return empty(method.getReturnType());
                });
        Server server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getScheduler" -> scheduler;
                    case "getLogger" -> LOG;
                    case "getName" -> "Paper API proxy";
                    case "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "26.3-test";
                    default -> empty(method.getReturnType());
                });
        serverField.set(null, server);
        Messages messages = realMessages();
        YamlConfiguration yaml = new YamlConfiguration(); yaml.set("backup.folder", "archives");
        VeltryxConfig config = new VeltryxConfig(yaml);
        try (BackupService service = new BackupService(root, plugin, LOG)) {
            BackupCommand command = new BackupCommand(service, config, messages);
            Sender ordinary = new Sender(Player.class, false, true);
            command.onCommand(ordinary.sender, null, "backup", new String[0]);
            check("non-op with granted permission is denied", ordinary.last().contains("permission"));
            Sender op = new Sender(Player.class, true, false);
            command.onCommand(op.sender, null, "backup", new String[]{"other"});
            check("arguments cannot override configured folder", op.last().contains("Use /backup"));
            command.onCommand(op.sender, null, "backup", new String[0]);
            check("operator starts without an extra permission", op.last().contains("Backup started"));
            check("operator sees live backup warning", op.last().contains("not a consistent"));
            Runnable playerReply = queue.poll(15, TimeUnit.SECONDS);
            check("player reply is scheduled", playerReply != null);
            playerReply.run();
            check("real Adventure renders output path", op.last().contains(root.resolve("archives/backup.zip").toString()));
            check("configured ZIP was created", Files.isRegularFile(root.resolve("archives/backup.zip")));
            check("tab completion has no path suggestions", command.onTabComplete(op.sender, null, "backup", new String[]{""}).isEmpty());

            Sender console = new Sender(ConsoleCommandSender.class, true, false);
            command.onCommand(console.sender, null, "backup", new String[0]);
            check("console starts without permission node", console.last().contains("Backup started"));
            Runnable consoleReply = queue.poll(15, TimeUnit.SECONDS);
            check("console reply is scheduled", consoleReply != null);
            consoleReply.run();
            check("console sees success", console.messages.stream().anyMatch(s -> s.contains("Created")));
            check("console sees retained previous archive", console.last().contains("Previous backup"));
            check("previous ZIP exists", Files.isRegularFile(root.resolve("archives/backup.previous.zip")));

            Sender remote = new Sender(RemoteConsoleCommandSender.class, true, false);
            CountDownLatch logged = new CountDownLatch(1);
            Handler logCapture = new Handler() {
                public void publish(LogRecord record) {
                    if (record.getMessage().startsWith("Live backup created")) logged.countDown();
                }
                public void flush() { }
                public void close() { }
            };
            LOG.setUseParentHandlers(false); LOG.setLevel(Level.INFO); LOG.addHandler(logCapture);
            try {
                command.onCommand(remote.sender, null, "backup", new String[0]);
                check("operator RCON sender can start", remote.last().contains("Backup started"));
                check("RCON is directed to the server log", remote.last().contains("server log"));
                check("RCON backup result is logged", logged.await(15, TimeUnit.SECONDS));
                check("no delayed RCON reply can enter a later request", queue.poll(1, TimeUnit.SECONDS) == null);
            } finally {
                LOG.removeHandler(logCapture); LOG.setLevel(Level.OFF);
            }

            op.messages.clear(); op.op = true;
            command.onCommand(op.sender, null, "backup", new String[0]);
            Runnable afterDeop = queue.poll(15, TimeUnit.SECONDS);
            check("de-op fixture schedules a response", afterDeop != null);
            op.op = false; int count = op.messages.size(); afterDeop.run();
            check("de-opped player does not receive the path", op.messages.size() == count);
        }
    }

    private static Messages realMessages() throws Exception {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/messages.yml").toFile());
        Map<String, String> templates = new HashMap<>();
        for (String key : yaml.getKeys(true)) if (yaml.isString(key)) templates.put(key, yaml.getString(key));
        Messages messages = new Messages(null);
        Field field = Messages.class.getDeclaredField("templates"); field.setAccessible(true); field.set(messages, templates);
        return messages;
    }
    private static void check(String label, boolean ok) { if (!ok) throw new AssertionError(label); passed++; }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false; if (type == long.class) return 0L;
        if (type == double.class) return 0d; if (type == float.class) return 0f;
        if (type == short.class) return (short) 0; if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0'; return 0;
    }
    private static final class Sender implements InvocationHandler {
        final CommandSender sender; final boolean permission; final List<String> messages = new ArrayList<>();
        volatile boolean op;
        Sender(Class<?> type, boolean op, boolean permission) {
            this.op = op; this.permission = permission;
            sender = (CommandSender) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this);
        }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "isOp" -> op;
                case "hasPermission" -> permission;
                case "isOnline" -> true;
                case "getName" -> "test";
                case "sendMessage" -> {
                    for (Object arg : args) if (arg instanceof Component component) messages.add(PLAIN.serialize(component));
                    yield null;
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
}
