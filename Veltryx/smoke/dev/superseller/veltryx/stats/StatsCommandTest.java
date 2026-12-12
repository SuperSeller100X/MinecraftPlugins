package dev.superseller.veltryx.stats;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.shards.ShardService;
import dev.superseller.veltryx.storage.YamlDataStore;
import dev.superseller.veltryx.util.Money;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Offline command, profile lookup, session and persistence doubles. */
public final class StatsCommandTest {
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("stats-command-");
        try { run(dir); }
        finally {
            Bukkit.testOnlinePlayers = List.of();
            Bukkit.testOfflinePlayerLookup = null;
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("Stats command and YAML doubles: " + passed + " passed.");
    }

    private static void run(Path dir) throws Exception {
        FakePlugin plugin = new FakePlugin(dir);
        Messages messages = new Messages(plugin); messages.reload();
        YamlDataStore data = new YamlDataStore(dir.toFile(), plugin.getLogger()); data.load();
        EconomyService economy = new EconomyService(data, new VeltryxConfig(new YamlConfiguration()));
        ShardService shards = new ShardService(data);
        StatsService stats = new StatsService(data);
        StatsCommand command = new StatsCommand(stats, economy, shards, data, messages);
        User alice = new User("Alice", true), bob = new User("Bob", true), console = new User("Console", false);
        Bukkit.testOnlinePlayers = List.of(bob.player(), alice.player());
        Bukkit.testOfflinePlayerLookup = name -> { throw new AssertionError("Stats must never contact an offline-player lookup"); };

        data.upsertProfile(alice.id, "Alice", 1_000L, 3_600_000L, true);
        data.upsertProfile(bob.id, "Bob", 2_000L, 0L, true);
        UUID oldCarol = UUID.randomUUID(), newCarol = UUID.randomUUID();
        data.upsertProfile(oldCarol, "Carol", 1_000L, 180_000L, true);
        data.upsertProfile(newCarol, "cAROL", 2_000L, 240_000L, true);
        eq("offline names are case-insensitive and prefer the last seen profile", data.findProfileByName("carol").uuid(), newCarol);
        data.upsertProfile(newCarol, "Dana", 3_000L, 0L, true);
        eq("renamed profile no longer matches the old name", data.findProfileByName("CAROL").uuid(), oldCarol);
        eq("unknown cached name does not fabricate a profile", data.findProfileByName("Unknown"), null);
        eq("null lookup is harmless", data.findProfileByName(null), null);

        economy.setBalanceExact(alice.id, "Alice", Money.parseExact("12345678901234567890.37"));
        shards.set(alice.id, 12_345L);
        data.setKills(bob.id, 10L);
        stats.recordDeath(alice.player(), bob.player());
        stats.recordDeath(alice.player(), alice.player());
        stats.recordDeath(alice.player(), null);
        eq("every death is counted", stats.deaths(alice.id), 3L);
        eq("PvP killer gains one kill", stats.kills(bob.id), 11L);
        eq("self-kills do not count as PvP kills", stats.kills(alice.id), 0L);

        stats.sessionStart(alice.player());
        Field sessionsField = StatsService.class.getDeclaredField("sessionStart"); sessionsField.setAccessible(true);
        @SuppressWarnings("unchecked") Map<UUID, Long> sessions = (Map<UUID, Long>) sessionsField.get(stats);
        sessions.put(alice.id, System.currentTimeMillis() - 120_000L);
        check("live session is added to stored playtime", stats.playtimeMillis(alice.id) >= 3_720_000L);
        stats.sessionEnd(alice.player());
        eq("offline playtime uses the persisted profile", stats.playtimeMillis(alice.id), 3_600_000L);

        check("own command is handled", invoke(command, alice));
        eq("stats display sends header and five lines", alice.lines.size(), 6);
        for (String label : List.of("Money:", "Shards:", "Playtime:", "Deaths:", "Kills (PvP):")) {
            check("stats display includes " + label, alice.lines.stream().anyMatch(line -> line.contains(label)));
        }
        alice.clear();
        check("known offline command is handled", invoke(command, alice, "cArOl"));
        eq("known offline profile has all five rows", alice.lines.size(), 6);
        alice.clear();
        check("unknown command is handled", invoke(command, alice, "DoesNotExist"));
        check("unknown name gets not-found rather than fabricated stats", alice.lines.size() == 1 && alice.last().contains("Could not find"));
        alice.clear();
        check("too many arguments handled", invoke(command, alice, "Bob", "extra"));
        check("too many arguments produce usage", alice.last().contains("[player]"));
        check("console without a target is handled", invoke(command, console));
        check("console without a target gets usage", console.last().contains("Console must specify"));
        console.clear();
        check("console can view offline stats", invoke(command, console, "Carol"));
        eq("console receives five stats", console.lines.size(), 6);

        eq("tab completion is sorted and case-insensitive", command.onTabComplete(alice.sender, null, "stats", new String[]{""}), List.of("Alice", "Bob"));
        eq("tab completion filters prefix case-insensitively", command.onTabComplete(alice.sender, null, "stats", new String[]{"b"}), List.of("Bob"));
        check("extra argument has no suggestions", command.onTabComplete(alice.sender, null, "stats", new String[]{"Bob", ""}).isEmpty());
        alice.hidden.add(bob.id);
        check("hidden player is omitted from suggestions", command.onTabComplete(alice.sender, null, "stats", new String[]{""}).equals(List.of("Alice")));
        alice.clear(); invoke(command, alice, "Bob");
        check("hidden player cannot be queried by exact name", alice.lines.size() == 1 && alice.last().contains("Could not find"));
        console.clear(); invoke(command, console, "Bob");
        eq("console can still inspect hidden player", console.lines.size(), 6);
        alice.denied.add("veltryx.stats");
        alice.clear(); invoke(command, alice);
        check("explicit denial is respected", alice.last().contains("permission"));
        check("denied player sees no completions", command.onTabComplete(alice.sender, null, "stats", new String[]{""}).isEmpty());

        data.close();
        YamlDataStore restarted = new YamlDataStore(dir.toFile(), plugin.getLogger()); restarted.load();
        eq("offline name survives YAML restart", restarted.findProfileByName("carol").uuid(), oldCarol);
        eq("money survives YAML restart", restarted.getBalanceExact(alice.id), Money.parseExact("12345678901234567890.37"));
        eq("shards survive YAML restart", restarted.shards(alice.id), 12_345L);
        eq("deaths survive YAML restart", restarted.deaths(alice.id), 3L);
        eq("PvP kills survive YAML restart", restarted.kills(bob.id), 11L);
        eq("playtime survives YAML restart", restarted.getProfile(alice.id).playtimeMs(), 3_600_000L);
        restarted.close();
    }

    private static boolean invoke(StatsCommand command, User user, String... args) {
        return command.onCommand(user.sender, null, "stats", args);
    }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }
    private static void eq(String name, Object actual, Object expected) {
        check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected));
    }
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
    private static final class FakePlugin extends JavaPlugin {
        final Path dir;
        final Logger logger = Logger.getLogger("stats-command-test");
        FakePlugin(Path dir) { this.dir = dir; logger.setLevel(Level.OFF); }
        @Override public Logger getLogger() { return logger; }
        @Override public java.io.File getDataFolder() { return dir.toFile(); }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); }
            catch (Exception ex) { return null; }
        }
    }
    private static final class User implements InvocationHandler {
        final String name;
        final UUID id = UUID.randomUUID();
        final CommandSender sender;
        final Set<String> denied = new HashSet<>();
        final Set<UUID> hidden = new HashSet<>();
        final List<String> lines = new ArrayList<>();
        User(String name, boolean isPlayer) {
            this.name = name;
            Class<?> type = isPlayer ? Player.class : CommandSender.class;
            sender = (CommandSender) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this);
        }
        Player player() { return (Player) sender; }
        void clear() { lines.clear(); }
        String last() { return lines.isEmpty() ? "" : lines.get(lines.size() - 1); }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getName" -> name;
                case "getUniqueId" -> id;
                case "isOnline", "hasPlayedBefore" -> true;
                case "isOp" -> false;
                case "hasPermission" -> !denied.contains(args[0]);
                case "canSee" -> !hidden.contains(((Player) args[0]).getUniqueId());
                case "sendMessage" -> { lines.add(((StubComponent) args[0]).content); yield null; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
}
