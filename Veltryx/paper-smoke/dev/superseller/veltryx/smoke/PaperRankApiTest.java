package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rank.Rank;
import dev.superseller.veltryx.rank.RankCommand;
import dev.superseller.veltryx.rank.RankStore;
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
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginDescriptionFile;

/** Real Paper/Adventure command objects with a lightweight server proxy, not a live server. */
public final class PaperRankApiTest {
    private static final Logger LOG = Logger.getLogger("paper-rank-test");
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("paper-rank-");
        try {
            descriptorAndMessages();
            commandAndPersistence(dir);
            System.out.println("Real Paper/Adventure rank integration: " + passed + " passed.");
        } finally {
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
    }

    private static void descriptorAndMessages() throws Exception {
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/plugin.yml"))) {
            PluginDescriptionFile descriptor = new PluginDescriptionFile(reader);
            Map<String, Object> command = descriptor.getCommands().get("rank");
            check("descriptor registers rank", command != null);
            check("root command has no permission that could block self lookup", command.get("permission") == null);
            check("descriptor describes set syntax", command.get("usage").toString().contains("set <player> <rank> [time]"));
            check("descriptor describes remove syntax", command.get("usage").toString().contains("remove <player> <rank>"));
        }
        check("real Paper API precedes offline stubs", !String.valueOf(Player.class.getProtectionDomain()
                .getCodeSource().getLocation()).contains("offline-classes"));
        Messages messages = realMessages();
        eq("real Adventure renders self rank", plain(messages.render("rank.self", Map.of("rank", "Player"))), "Your rank: Player");
        eq("real Adventure renders duration", plain(messages.render("rank.self-temporary", Map.of("rank", "Moderator", "time", "7d"))),
                "Your rank: Moderator (expires in 7d)");
        eq("real Adventure renders multiple ranks", plain(messages.render("rank.self-multiple", Map.of("ranks", "Contributor, Moderator, OG"))),
                "Your ranks: Contributor, Moderator, OG");
        eq("real Adventure renders set confirmation", plain(messages.render("rank.set-temporary", Map.of(
                "player", "Alex", "rank", "Admin", "time", "2h"))), "Set Alex's rank to Admin for 2h.");
        String safe = plain(messages.render("rank.set-permanent", Map.of("player", "<red>Alex</red>", "rank", "Admin")));
        check("unparsed player names cannot inject formatting", safe.contains("<red>Alex</red>"));
        check("usage contains both command and arguments", plain(messages.render("rank.usage", Map.of("command", "/rank")))
                .contains("/rank set player rank [time]"));
    }

    private static void commandAndPersistence(Path dir) throws Exception {
        AtomicLong clock = new AtomicLong(1_000_000L);
        RankStore store = new RankStore(dir.resolve("ranks.properties"), LOG, clock::get);
        store.load();
        Messages messages = realMessages();
        List<UUID> rankChanges = new ArrayList<>();
        RankCommand command = new RankCommand(store, messages, rankChanges::add);
        PlayerState op = new PlayerState("Operator", true, false);
        PlayerState player = new PlayerState("Alice", false, true);
        PlayerState other = new PlayerState("Bob", false, false);
        UUID offlineId = UUID.randomUUID();
        OfflinePlayer offline = (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(),
                new Class<?>[]{OfflinePlayer.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> offlineId;
                    case "getName" -> "OfflineUser";
                    case "hasPlayedBefore" -> true;
                    case "isOnline" -> false;
                    default -> defaultValue(method.getReturnType());
                });
        Server server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getLogger" -> LOG;
                    case "getName" -> "Test Paper";
                    case "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "26.3-test";
                    case "getOnlinePlayers" -> List.of(op.player, player.player, other.player);
                    case "getPlayerExact" -> switch ((String) args[0]) {
                        case "Alice" -> player.player;
                        case "Operator" -> op.player;
                        case "Bob" -> other.player;
                        default -> null;
                    };
                    case "getOfflinePlayer" -> args[0] instanceof String s && s.equalsIgnoreCase("OfflineUser") ? offline : null;
                    default -> defaultValue(method.getReturnType());
                });
        // The API-only classpath has no server-side ServerBuildInfo service.
        // Install the proxy directly instead of invoking Bukkit.setServer's version logger.
        Field serverField = Bukkit.class.getDeclaredField("server");
        serverField.setAccessible(true);
        serverField.set(null, server);

        run(command, player);
        eq("unassigned non-op sees Player", player.last(), "Your ranks: Player");
        run(command, op, "set", "Alice", "Owner");
        eq("op may assign despite lacking extra permissions", store.view(player.id).rank(), Rank.OWNER);
        eq("successful assignment refreshes that target", rankChanges, List.of(player.id));
        eq("real command confirmation", op.last(), "Added or updated Owner for Alice.");
        run(command, player, "set", "Bob", "Admin");
        eq("non-op Owner cannot assign", store.view(other.id).rank(), Rank.PLAYER);
        eq("denied assignment does not trigger a display refresh", rankChanges, List.of(player.id));
        check("non-op sees permission denial", player.last().contains("permission"));
        check("assignment never changes operator status or attachments", player.mutatorCalls == 0 && !player.player.isOp());

        run(command, op, "set", "Alice", "Moderator", "7d");
        eq("temporary confirmation includes actual duration", op.last(), "Added or updated Moderator for Alice for 7d.");
        run(command, player);
        eq("temporary self command shows rank and duration", player.last(), "Your ranks: Owner, Moderator (expires in 7d)");
        RankStore restarted = new RankStore(dir.resolve("ranks.properties"), LOG, clock::get);
        restarted.load();
        eq("ranks survive real API restart", restarted.views(player.id).stream().map(RankStore.View::rank).toList(), List.of(Rank.OWNER, Rank.MODERATOR));
        clock.addAndGet(7L * 86_400_000L);
        run(command, player);
        eq("expiry preserves Owner", player.last(), "Your ranks: Owner");
        eq("offline restart sees Owner", restarted.view(player.id).rank(), Rank.OWNER);
        run(command, op, "remove", "Alice", "Owner");
        eq("targeted remove restores Player", store.view(player.id).rank(), Rank.PLAYER);
        eq("targeted remove confirmation", op.last(), "Removed Owner from Alice.");
        run(command, op, "set", "OfflineUser", "Contributor", "30s");
        eq("known offline player is assigned", store.view(offlineId).rank(), Rank.CONTRIBUTOR);
        eq("offline confirmation uses target name", op.last(), "Added or updated Contributor for OfflineUser for 30s.");
        run(command, op, "set", "Alice", "Admin", "9223372036854775807");
        check("huge numeric time does not become permanent", op.last().contains("positive time") && store.view(player.id).rank() == Rank.PLAYER);
        run(command, op, "set", "Alice", "AdMin", "perm");
        eq("rank and permanent keyword are accepted", store.view(player.id).rank(), Rank.ADMIN);
        run(command, op, "set", "Alice", "Player", "1h");
        eq("Player immediately removes assignment", store.view(player.id).rank(), Rank.PLAYER);
        eq("reset reports no misleading duration", op.last(), "Cleared Alice's assigned ranks; Player is the fallback.");
        check("op completes rank names on real API", command.onTabComplete(op.player, null, "rank", new String[]{"set", "Alice", "mo"})
                .equals(List.of("Moderator")));
        check("non-op sees no set completion", command.onTabComplete(player.player, null, "rank", new String[]{""}).isEmpty());
        store.close();
        run(command, player);
        check("unavailable data does not silently claim Player", player.last().contains("Ranks are unavailable"));
    }

    private static Messages realMessages() throws Exception {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/messages.yml").toFile());
        Map<String, String> templates = new HashMap<>();
        for (String key : List.of("rank.self", "rank.self-temporary", "rank.set-permanent", "rank.set-temporary",
                "rank.usage", "rank.invalid-rank", "rank.invalid-rank-list", "rank.invalid-duration", "rank.unavailable",
                "rank.self-multiple", "rank.added", "rank.added-temporary", "rank.removed", "rank.cleared",
                "rank.full", "rank.not-assigned", "rank.multi-usage",
                "general.no-permission", "general.players-only", "general.player-not-found")) {
            String value = yaml.getString(key);
            check("real YAML contains " + key, value != null);
            templates.put(key, value);
        }
        Messages messages = new Messages(null);
        Field field = Messages.class.getDeclaredField("templates");
        field.setAccessible(true);
        field.set(messages, templates);
        return messages;
    }
    private static void run(RankCommand command, PlayerState sender, String... args) {
        check("real API command handled", command.onCommand(sender.player, null, "rank", args));
    }
    private static String plain(Component component) { return PLAIN.serialize(component); }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }
    private static void eq(String name, Object actual, Object expected) {
        check(name + ": expected=" + expected + " actual=" + actual, Objects.equals(actual, expected));
    }
    private static Object defaultValue(Class<?> type) {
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
    private static final class PlayerState implements InvocationHandler {
        final UUID id = UUID.randomUUID();
        final String name;
        final boolean op, permission;
        final Player player;
        final List<String> messages = new ArrayList<>();
        int mutatorCalls;
        PlayerState(String name, boolean op, boolean permission) {
            this.name = name; this.op = op; this.permission = permission;
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> name;
                case "isOnline", "hasPlayedBefore" -> true;
                case "isOp" -> op;
                case "hasPermission" -> permission;
                case "sendMessage" -> {
                    for (Object arg : args) if (arg instanceof Component component) messages.add(plain(component));
                    yield null;
                }
                case "setOp", "addAttachment", "removeAttachment", "recalculatePermissions" -> { mutatorCalls++; yield defaultValue(method.getReturnType()); }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
    }
}
