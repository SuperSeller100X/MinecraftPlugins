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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginDescriptionFile;

/** Real Paper YAML/commands and Adventure rendering with a server proxy, not a running server. */
public final class PaperStatsApiTest {
    private static final Logger LOG = Logger.getLogger("paper-stats-test");
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("paper-stats-");
        Field serverField = Bukkit.class.getDeclaredField("server"); serverField.setAccessible(true);
        Object previousServer = serverField.get(null);
        try {
            descriptor();
            run(dir, serverField);
            System.out.println("Real Paper/Adventure stats command: " + passed + " passed.");
        } finally {
            serverField.set(null, previousServer);
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
    }

    private static void descriptor() throws Exception {
        PluginDescriptionFile descriptor;
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/plugin.yml"))) {
            descriptor = new PluginDescriptionFile(reader);
        }
        Map<String, Object> command = descriptor.getCommands().get("stats");
        check("descriptor registers /stats", command != null);
        eq("command exposes optional player", command.get("usage"), "/<command> [player]");
        eq("command uses its dedicated permission", command.get("permission"), "veltryx.stats");
        var permission = descriptor.getPermissions().stream().filter(p -> p.getName().equals("veltryx.stats")).findFirst().orElseThrow();
        eq("everyone receives stats permission by default", permission.getDefault(), PermissionDefault.TRUE);
        var wildcard = descriptor.getPermissions().stream().filter(p -> p.getName().equals("veltryx.*")).findFirst().orElseThrow();
        check("wildcard grants stats: " + wildcard.getChildren(), Boolean.TRUE.equals(wildcard.getChildren().get("veltryx.stats")));
        check("real Paper precedes stubs", !String.valueOf(Player.class.getProtectionDomain().getCodeSource().getLocation()).contains("offline-classes"));
    }

    private static void run(Path dir, Field serverField) throws Exception {
        User alice = new User("Alice", true), bob = new User("Bob", true), console = new User("Console", false);
        List<Player> online = new ArrayList<>(List.of(bob.player(), alice.player()));
        AtomicInteger offlineLookups = new AtomicInteger();
        AtomicReference<Player> joining = new AtomicReference<>();
        Server server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLogger" -> LOG;
                    case "getName" -> "Paper stats proxy";
                    case "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "26.3-test";
                    case "getOnlinePlayers" -> online;
                    case "getPlayer" -> {
                        if (!(args[0] instanceof UUID id)) yield null;
                        Player found = online.stream().filter(player -> player.getUniqueId().equals(id)).findFirst().orElse(null);
                        Player justJoined = joining.get();
                        yield found != null ? found : justJoined != null && justJoined.getUniqueId().equals(id) ? justJoined : null;
                    }
                    case "getOfflinePlayer" -> { offlineLookups.incrementAndGet(); throw new AssertionError("unexpected offline lookup"); }
                    default -> empty(method.getReturnType());
                });
        // Bukkit.setServer requires a server-side build info service not present on the API-only classpath.
        serverField.set(null, server);

        Messages messages = realMessages();
        YamlDataStore data = new YamlDataStore(dir.toFile(), LOG); data.load();
        YamlConfiguration config = new YamlConfiguration(); config.set("economy.currency-symbol", "€");
        EconomyService economy = new EconomyService(data, new VeltryxConfig(config));
        ShardService shards = new ShardService(data);
        StatsService stats = new StatsService(data);
        StatsCommand command = new StatsCommand(stats, economy, shards, data, messages);
        UUID offline = UUID.randomUUID();
        data.upsertProfile(alice.id, "Alice", 1_000L, 5_400_000L, true);
        data.upsertProfile(bob.id, "Bob", 2_000L, 366_000L, true);
        data.upsertProfile(offline, "Carol", 3_000L, 180_000L, true);
        economy.setBalanceExact(alice.id, "Alice", Money.parseExact("1234567890123456789012345678.90"));
        economy.setBalanceExact(bob.id, "Bob", Money.parseExact("34567.89"));
        economy.setBalanceExact(offline, "Carol", Money.parseExact("42.05"));
        shards.set(alice.id, Long.MAX_VALUE); shards.set(bob.id, 800L); shards.set(offline, 9L);
        data.setDeaths(alice.id, 12_345L); data.setKills(alice.id, 67_890L);
        data.setDeaths(bob.id, 15L); data.setKills(bob.id, 21L);
        data.setDeaths(offline, 2L); data.setKills(offline, 3L);
        stats.sessionStart(alice.player());
        Field sessionsField = StatsService.class.getDeclaredField("sessionStart"); sessionsField.setAccessible(true);
        @SuppressWarnings("unchecked") Map<UUID, Long> sessions = (Map<UUID, Long>) sessionsField.get(stats);
        sessions.put(alice.id, System.currentTimeMillis() - 120_000L);
        var originalProfile = data.getProfile(alice.id);

        check("own command handled", invoke(command, alice));
        eq("real MiniMessage renders exact values and the live session", alice.lines, List.of(
                "━━━ Alice's stats ━━━",
                "◆ Money: €1,234,567,890,123,456,789,012,345,678.90",
                "✦ Shards: 9,223,372,036,854,775,807",
                "⏱ Playtime: 1h 32m",
                "☠ Deaths: 12,345",
                "⚔ Kills (PvP): 67,890"));
        check("stats read does not modify the profile", data.getProfile(alice.id).equals(originalProfile));
        eq("stats read does not modify money", economy.getBalanceExact(alice.id), Money.parseExact("1234567890123456789012345678.90"));
        eq("stats read does not modify shards", shards.balance(alice.id), Long.MAX_VALUE);
        eq("stats read does not modify deaths", stats.deaths(alice.id), 12_345L);
        eq("stats read does not modify kills", stats.kills(alice.id), 67_890L);

        alice.denied.add("veltryx.shards.admin"); alice.denied.add("veltryx.shards");
        alice.clear();
        check("ordinary player can inspect another player", invoke(command, alice, "bOb"));
        eq("online lookup shows the target's actual values", alice.lines, List.of(
                "━━━ Bob's stats ━━━", "◆ Money: €34,567.89", "✦ Shards: 800",
                "⏱ Playtime: 6m 6s", "☠ Deaths: 15", "⚔ Kills (PvP): 21"));
        alice.clear();
        check("offline profile handled", invoke(command, alice, "cAROL"));
        eq("offline player renders stored values", alice.lines, List.of(
                "━━━ Carol's stats ━━━", "◆ Money: €42.05", "✦ Shards: 9",
                "⏱ Playtime: 3m", "☠ Deaths: 2", "⚔ Kills (PvP): 3"));
        alice.clear(); invoke(command, alice, "Nobody");
        eq("unknown player gets a clear error", alice.lines, List.of("Could not find a player named Nobody."));
        eq("name lookups never ask Bukkit to fetch an offline account", offlineLookups.get(), 0);
        alice.clear(); invoke(command, alice, "Bob", "extra");
        eq("excess arguments show usage", alice.last(), "Use /stats [player]. Console must specify a player.");
        console.clear(); invoke(command, console);
        eq("console must name a target", console.last(), "Use /stats [player]. Console must specify a player.");
        console.clear(); invoke(command, console, "Carol");
        check("console can see offline statistics", console.lines.size() == 6 && console.lines.get(1).contains("€42.05"));
        eq("online tab suggestions are sorted", command.onTabComplete(alice.sender, null, "stats", new String[]{""}), List.of("Alice", "Bob"));
        eq("tab prefix is case-insensitive", command.onTabComplete(alice.sender, null, "stats", new String[]{"b"}), List.of("Bob"));
        check("offline players are not exposed in tab suggestions", command.onTabComplete(alice.sender, null, "stats", new String[]{"c"}).isEmpty());
        alice.hidden.add(bob.id);
        alice.clear(); invoke(command, alice, "Bob");
        eq("hidden player is not disclosed by querying", alice.lines, List.of("Could not find a player named Bob."));
        eq("hidden player is not disclosed in completions", command.onTabComplete(alice.sender, null, "stats", new String[]{""}), List.of("Alice"));
        online.remove(bob.player()); joining.set(bob.player());
        alice.clear(); invoke(command, alice, "Bob");
        eq("profile fallback does not bypass vanish during a join race", alice.lines, List.of("Could not find a player named Bob."));
        joining.set(null); online.add(bob.player());
        console.clear(); invoke(command, console, "Bob");
        check("console can inspect a hidden player", console.lines.size() == 6 && console.lines.get(0).contains("Bob"));
        alice.denied.add("veltryx.stats");
        alice.clear(); invoke(command, alice);
        eq("explicit permission denial is respected", alice.last(), "You don't have permission to do that.");
        check("permission-denied tab completion is empty", command.onTabComplete(alice.sender, null, "stats", new String[]{""}).isEmpty());
        String escaped = PLAIN.serialize(messages.render("general.player-not-found", Map.of("input", "<red>Nobody</red>")));
        check("untrusted player input is rendered literally", escaped.contains("<red>Nobody</red>"));

        data.close();
        YamlDataStore reloaded = new YamlDataStore(dir.toFile(), LOG); reloaded.load();
        eq("real YAML retains offline lookup", reloaded.findProfileByName("carol").uuid(), offline);
        eq("real YAML retains offline deaths", reloaded.deaths(offline), 2L);
        eq("real YAML retains offline kills", reloaded.kills(offline), 3L);
        eq("real YAML retains offline shards", reloaded.shards(offline), 9L);
        eq("real YAML retains offline balance", reloaded.getBalanceExact(offline), Money.parseExact("42.05"));
        reloaded.close();
    }

    private static Messages realMessages() throws Exception {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/messages.yml").toFile());
        Map<String, String> templates = new HashMap<>();
        for (String key : yaml.getKeys(true)) if (yaml.isString(key)) templates.put(key, yaml.getString(key));
        Messages messages = new Messages(null);
        Field field = Messages.class.getDeclaredField("templates"); field.setAccessible(true); field.set(messages, templates);
        return messages;
    }
    private static boolean invoke(StatsCommand command, User sender, String... args) {
        return command.onCommand(sender.sender, null, "stats", args);
    }
    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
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
                case "sendMessage" -> {
                    if (args != null) for (Object arg : args) if (arg instanceof Component c) lines.add(PLAIN.serialize(c));
                    yield null;
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
}
