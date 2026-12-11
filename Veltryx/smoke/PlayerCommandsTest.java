package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.command.EcoCommand;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.storage.YamlDataStore;
import dev.superseller.veltryx.teleport.TpaCommand;
import dev.superseller.veltryx.teleport.TpaService;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Money;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** Ordinary player command/permission and teleport consent doubles. */
public final class PlayerCommandsTest {
    private static int passed;
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("player-commands-");
        try { exercise(dir); }
        finally {
            Bukkit.testScheduler = null; Bukkit.testOnlinePlayers = List.of(); Bukkit.testOfflinePlayerLookup = null;
            try (var paths = Files.walk(dir)) { paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (Exception ignored) { }
            }); }
        }
        System.out.println("Pay, balance and teleport command doubles: " + passed + " passed.");
    }
    private static void exercise(Path dir) throws Exception {
        FakePlugin plugin = new FakePlugin(dir); Scheduler scheduler = new Scheduler();
        Bukkit.testScheduler = scheduler; PlatformScheduler.init(plugin);
        Messages messages = new Messages(plugin); messages.reload();
        YamlConfiguration yaml = new YamlConfiguration(); yaml.set("tpa.cooldown-seconds", "0");
        VeltryxConfig config = new VeltryxConfig(yaml);
        YamlDataStore data = new YamlDataStore(dir.toFile(), plugin.getLogger()); data.load();
        EconomyService economy = new EconomyService(data, config);
        World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, (p,m,a) -> empty(m.getReturnType()));
        Viewer alice = new Viewer("Alice", world, 10), bob = new Viewer("Bob", world, 30);
        Bukkit.testOnlinePlayers = List.of(alice.player, bob.player);
        alice.denied.add("veltryx.eco.admin"); alice.denied.add("veltryx.tp");
        bob.denied.add("veltryx.eco.admin"); bob.denied.add("veltryx.tp");
        economy.setBalanceExact(alice.id, "Alice", Money.parseExact("100"));
        economy.setBalanceExact(bob.id, "Bob", Money.parseExact("2"));
        EcoCommand eco = new EcoCommand(economy, messages, config);
        check("standalone pay handled", eco.onCommand(alice.player, command("pay"), "pay", new String[]{"Bob", "1.25"}));
        eq("standalone pay debits sender exactly", economy.getBalanceExact(alice.id), Money.parseExact("98.75"));
        eq("standalone pay credits recipient exactly", economy.getBalanceExact(bob.id), Money.parseExact("3.25"));
        eco.onCommand(alice.player, command("pay"), "veltryx:pay", new String[]{"Alice", "1"});
        eq("self payment is rejected", economy.getBalanceExact(alice.id), Money.parseExact("98.75"));
        eco.onCommand(alice.player, command("pay"), "pay", new String[]{"Bob", "-1"});
        eq("invalid amount cannot move money", economy.getBalanceExact(bob.id), Money.parseExact("3.25"));
        alice.denied.add("veltryx.eco.pay");
        eco.onCommand(alice.player, command("pay"), "pay", new String[]{"Bob", "1"});
        eq("explicit pay denial is respected", economy.getBalanceExact(bob.id), Money.parseExact("3.25"));
        alice.denied.remove("veltryx.eco.pay");
        eco.onCommand(alice.player, command("balance"), "bal", new String[0]);
        check("non-admin can see own balance", alice.last().contains("Balance:"));
        eco.onCommand(alice.player, command("balance"), "bal", new String[]{"Bob"});
        check("non-admin can see another player's balance", alice.last().contains("'s balance:"));
        check("standalone balance completes online players", eco.onTabComplete(alice.player, command("balance"), "bal", new String[]{"B"}).contains("Bob"));
        alice.denied.add("veltryx.eco.balance");
        eco.onCommand(alice.player, command("balance"), "bal", new String[]{"Bob"});
        check("explicit balance denial is respected", alice.last().contains("permission"));
        alice.denied.remove("veltryx.eco.balance");
        eco.onCommand(alice.player, command("baltop"), "baltop", new String[0]);
        check("standalone baltop shows leaderboard", alice.messages.stream().anyMatch(m -> m.contains("Money top")));
        eco.onCommand(alice.player, command("eco"), "eco", new String[]{"pay", "Bob", "0.25"});
        eq("old /eco pay remains available", economy.getBalanceExact(bob.id), Money.parseExact("3.50"));
        eco.onCommand(alice.player, command("balance"), "bal", new String[]{"pay", "Bob", "0.50"});
        eq("legacy /bal pay also remains available", economy.getBalanceExact(bob.id), Money.parseExact("4.00"));
        eco.onCommand(alice.player, command("balance"), "bal", new String[]{"balance", "Bob"});
        check("legacy /bal balance player remains available", alice.last().contains("'s balance:"));

        TpaService requests = new TpaService(); TpaCommand tpa = new TpaCommand(requests, messages, config);
        check("ordinary /tpa handled", tpa.onCommand(alice.player, command("tpa"), "tpa", new String[]{"Bob"}));
        check("normal player can request without staff permission", requests.peekPending(bob.id) != null && !requests.peekPending(bob.id).here());
        check("request never teleports before consent", alice.destination == null && bob.destination == null);
        scheduler.drain(); check("recipient is told to use /tpaccept", bob.last().contains("/tpaccept"));
        tpa.onCommand(bob.player, command("tpaccept"), "tpaccept", new String[0]);
        check("accept schedules the teleport", alice.destination == null); scheduler.drain();
        eq("/tpa acceptance moves requester to recipient", alice.destination.getX(), bob.location.getX());
        check("accept consumes the request", requests.peekPending(bob.id) == null);
        alice.destination = null; bob.destination = null;
        tpa.onCommand(alice.player, command("tpahere"), "tpahere", new String[]{"Bob"}); scheduler.drain();
        check("/tpahere is available to normal players", requests.peekPending(bob.id) != null && requests.peekPending(bob.id).here());
        tpa.onCommand(bob.player, command("tpaccept"), "tpaccept", new String[0]); scheduler.drain();
        eq("/tpahere acceptance moves recipient to requester", bob.destination.getX(), alice.location.getX());
        bob.destination = null; alice.op = true;
        tpa.onCommand(alice.player, command("tphere"), "tphere", new String[]{"Bob"}); scheduler.drain();
        check("/tphere requires consent even from operators", requests.peekPending(bob.id) != null && bob.destination == null);
        tpa.onCommand(bob.player, command("tphere"), "tphere", new String[0]); scheduler.drain();
        eq("legacy no-argument /tphere still accepts", bob.destination.getX(), alice.location.getX());
        alice.teleportSucceeds = false; alice.destination = null;
        tpa.onCommand(alice.player, command("tpa"), "tpa", new String[]{"Bob"}); scheduler.drain();
        tpa.onCommand(bob.player, command("tpaccept"), "tpaccept", new String[0]); scheduler.drain();
        check("failed asynchronous teleport is reported to the moving player", alice.last().contains("could not be completed"));
        check("a failed teleport is not reported as completed to the other player", !bob.last().contains("completed"));
        alice.teleportSucceeds = true; alice.destination = null; bob.destination = null;
        requests.send(alice.id, bob.id, false, System.currentTimeMillis() - 120_000L);
        tpa.onCommand(bob.player, command("tpaccept"), "tpaccept", new String[0]); scheduler.drain();
        check("an expired request cannot teleport either player", bob.last().contains("expired") && alice.destination == null && bob.destination == null);
        alice.denied.add("veltryx.tpa");
        tpa.onCommand(alice.player, command("tpa"), "tpa", new String[]{"Bob"});
        check("explicit request denial is respected", requests.peekPending(bob.id) == null && alice.last().contains("permission"));
        alice.denied.remove("veltryx.tpa");
        tpa.onCommand(alice.player, command("tp"), "tp", new String[]{"Bob"});
        check("instant /tp remains staff-permission protected", alice.last().contains("permission"));
        TpaService concurrent = new TpaService(); UUID from = UUID.randomUUID(), to = UUID.randomUUID();
        var pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<Long>> jobs = new ArrayList<>();
            for (int i = 0; i < 30; i++) jobs.add(pool.submit(() -> concurrent.trySend(from, to, false, 1000, 10000)));
            int success = 0; for (var job : jobs) if (job.get() == 0L) success++;
            eq("cooldown check and send are atomic across regions", success, 1);
        } finally { pool.shutdownNow(); }
        data.close();
    }
    private static Command command(String name) { return new Command() { @Override public String getName() { return name; } }; }
    private static void check(String name, boolean value) { if (!value) throw new AssertionError(name); passed++; }
    private static void eq(String name, Object actual, Object expected) { check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected)); }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false; if (type == long.class) return 0L;
        if (type == double.class) return 0d; if (type == float.class) return 0f;
        if (type == short.class) return (short) 0; if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0'; return 0;
    }
    private static final class FakePlugin extends JavaPlugin {
        final Path dir; final Logger logger = Logger.getLogger("player-command-test");
        FakePlugin(Path dir) { this.dir = dir; logger.setLevel(Level.OFF); }
        @Override public Logger getLogger() { return logger; }
        @Override public java.io.File getDataFolder() { return dir.toFile(); }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); } catch (Exception ex) { return null; }
        }
    }
    private static final class Scheduler implements BukkitScheduler {
        final Deque<Runnable> tasks = new ArrayDeque<>();
        BukkitTask add(Runnable r) { tasks.addLast(r); return () -> { }; }
        public BukkitTask runTask(Plugin p, Runnable r) { return add(r); }
        public BukkitTask runTaskAsynchronously(Plugin p, Runnable r) { return add(r); }
        public BukkitTask runTaskLater(Plugin p, Runnable r, long ticks) { return add(r); }
        public BukkitTask runTaskTimer(Plugin p, Runnable r, long delay, long period) { return () -> { }; }
        void drain() { int budget = 10_000; while (!tasks.isEmpty() && --budget > 0) tasks.removeFirst().run(); if (budget == 0) throw new AssertionError("scheduler loop"); }
    }
    private static final class Viewer implements InvocationHandler {
        final String name; final UUID id = UUID.randomUUID(); final Set<String> denied = new HashSet<>();
        final Player player; final Location location; final List<String> messages = new ArrayList<>();
        boolean op, teleportSucceeds = true; Location destination;
        Viewer(String name, World world, double x) {
            this.name = name; this.location = new Location(world, x, 64, 20);
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id; case "getName" -> name; case "isOnline", "hasPlayedBefore" -> true;
                case "getLocation" -> location; case "isOp" -> op; case "hasPermission" -> !denied.contains(args[0]);
                case "sendMessage" -> { messages.add(((StubComponent) args[0]).content); yield null; }
                case "teleportAsync" -> { destination = (Location) args[0]; yield CompletableFuture.completedFuture(teleportSucceeds); }
                case "equals" -> proxy == args[0]; case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
}
