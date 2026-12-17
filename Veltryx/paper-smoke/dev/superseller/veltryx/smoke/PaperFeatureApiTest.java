package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.anticheat.listener.AntiCheatListener;
import dev.superseller.veltryx.anticheat.xray.OreObfuscator;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.countdown.CountdownCommand;
import dev.superseller.veltryx.countdown.CountdownService;
import dev.superseller.veltryx.rank.Rank;
import dev.superseller.veltryx.rank.RankCatalog;
import dev.superseller.veltryx.vote.VoteCommand;
import dev.superseller.veltryx.vote.VoteService;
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
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.PluginDescriptionFile;

/** Real Paper YAML/descriptor and Adventure components; no server is started. */
public final class PaperFeatureApiTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final long SECOND = 1_000_000_000L;
    private static int passed;
    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("paper-features-");
        try { descriptor(); ranks(dir); commands(); }
        finally { try (var paths = Files.walk(dir)) { paths.sorted(Comparator.reverseOrder()).forEach(path -> {
            try { Files.deleteIfExists(path); } catch (Exception ignored) { }
        }); } }
        System.out.println("Real Paper YAML, permissions and feature commands: " + passed + " passed.");
    }
    private static void descriptor() throws Exception {
        PluginDescriptionFile descriptor;
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/plugin.yml"))) { descriptor = new PluginDescriptionFile(reader); }
        for (String key : List.of("pay", "balance", "baltop", "vote", "tpa", "tpahere", "tphere", "tpaccept")) {
            check("descriptor registers " + key, descriptor.getCommands().containsKey(key));
        }
        Object aliases = descriptor.getCommands().get("balance").get("aliases");
        check("bal is a real balance-command alias", aliases instanceof List<?> list && list.contains("bal"));
        for (String key : List.of("veltryx.tpa", "veltryx.eco.pay", "veltryx.eco.balance", "veltryx.eco.top", "veltryx.vote")) {
            Permission permission = descriptor.getPermissions().stream().filter(p -> p.getName().equals(key)).findFirst().orElse(null);
            check("ordinary players receive " + key + " by default", permission != null && permission.getDefault() == PermissionDefault.TRUE);
        }
        for (String key : List.of("tpa", "tpahere", "tphere", "tpaccept")) {
            eq(key + " uses the same default-true request node", descriptor.getCommands().get(key).get("permission"), "veltryx.tpa");
        }
        Map<String, Class<?>> exposure = Map.of(
                "onBreakExposure", org.bukkit.event.block.BlockBreakEvent.class,
                "onPlaceExposure", org.bukkit.event.block.BlockPlaceEvent.class,
                "onEntityExplosionExposure", org.bukkit.event.entity.EntityExplodeEvent.class,
                "onBlockExplosionExposure", org.bukkit.event.block.BlockExplodeEvent.class,
                "onPistonExtendExposure", org.bukkit.event.block.BlockPistonExtendEvent.class,
                "onPistonRetractExposure", org.bukkit.event.block.BlockPistonRetractEvent.class,
                "onEntityBlockChangeExposure", org.bukkit.event.entity.EntityChangeBlockEvent.class,
                "onBlockFadeExposure", org.bukkit.event.block.BlockFadeEvent.class,
                "onBlockBurnExposure", org.bukkit.event.block.BlockBurnEvent.class);
        for (var entry : exposure.entrySet()) {
            var annotation = AntiCheatListener.class.getMethod(entry.getKey(), entry.getValue())
                    .getAnnotation(org.bukkit.event.EventHandler.class);
            check(entry.getKey() + " observes only successful real Paper events", annotation != null
                    && annotation.ignoreCancelled() && annotation.priority() == org.bukkit.event.EventPriority.MONITOR);
        }
        check("real Paper exposes chunk unload listener", AntiCheatListener.class.getMethod("onPlayerChunkUnload",
                io.papermc.paper.event.packet.PlayerChunkUnloadEvent.class).getAnnotation(org.bukkit.event.EventHandler.class) != null);
        check("real Paper diamond ore is recognized", OreObfuscator.isOre(org.bukkit.Material.DIAMOND_ORE));
        check("real Paper stone is not treated as ore", !OreObfuscator.isOre(org.bukkit.Material.STONE));
        eq("real Paper deepslate ore uses deepslate", OreObfuscator.fakeFor(org.bukkit.Material.DEEPSLATE_DIAMOND_ORE), org.bukkit.Material.DEEPSLATE);
        eq("real Paper ancient debris uses netherrack", OreObfuscator.fakeFor(org.bukkit.Material.ANCIENT_DEBRIS), org.bukkit.Material.NETHERRACK);
    }
    private static void ranks(Path dir) throws Exception {
        Path path = dir.resolve("ranks.yml"); Files.copy(Path.of("src/main/resources/ranks.yml"), path);
        RankCatalog catalog = RankCatalog.load(path);
        eq("real YAML reads the shipped OG rank", catalog.get("og"), Rank.OG);
        Files.writeString(path, "ranks:\n  player: 'Player'\n  og: 'Original'\n  vip_plus: 'VIP Plus'\n");
        catalog = RankCatalog.load(path);
        eq("real YAML reads an added label", catalog.get("ViP_PlUs").displayName(), "VIP Plus");
        eq("edited label applies", catalog.get("OG").displayName(), "Original");
        Files.writeString(path, "ranks:\n  og: 'OG'\n");
        boolean rejected = false;
        try { RankCatalog.load(path); } catch (IllegalArgumentException expected) { rejected = true; }
        check("real YAML requires a player rank", rejected);
    }
    private static void commands() throws Exception {
        Messages messages = realMessages();
        String safe = plain(messages.render("vote.finished", Map.of("id", "3", "question", "<red>Question</red>",
                "results", "Yes: 2 | No: 1", "total", "3")));
        check("vote results render all placeholders and keep input unparsed", safe.contains("<red>Question</red>")
                && safe.contains("Yes: 2 | No: 1") && safe.contains("3 votes"));
        String usage = plain(messages.render("vote.usage"));
        check("vote usage is readable with real MiniMessage", usage.contains("/vote create")
                && usage.contains("<id>") && usage.contains("<option>") && usage.contains("--time"));
        String payUsage = plain(messages.render("economy.usage-pay"));
        check("pay usage retains its literal argument names", payUsage.contains("<player>") && payUsage.contains("<amount>"));
        AtomicLong clock = new AtomicLong(100 * SECOND);
        VoteService votes = new VoteService(messages, clock::get); setStarted(votes);
        VoteCommand voting = new VoteCommand(votes, messages);
        Sender op = new Sender(true, false), alice = new Sender(false, true);
        voting.onCommand(op.sender, null, "vote", new String[]{"create", "\"Map", "Vote?\"", "Yes", "\"No", "thanks\"", "--time", "5s"});
        check("real API can create timed quoted vote", votes.list().size() == 1 && votes.list().get(0).question().equals("Map Vote?"));
        check("creation response contains numeric ID", op.last().contains("#1"));
        voting.onCommand(alice.sender, null, "vote", new String[]{"1", "\"No", "thanks\""});
        eq("real API player can cast a ballot", votes.get("1").options().get(1).count(), 1);
        check("ballot confirmation names option", alice.last().contains("No thanks"));
        clock.addAndGet(5 * SECOND);
        check("real API vote expires", votes.list().isEmpty());

        List<String> commands = new ArrayList<>();
        CountdownService countdowns = new CountdownService(clock::get, commands::add); setStarted(countdowns);
        CountdownCommand countdown = new CountdownCommand(countdowns, messages);
        countdown.onCommand(op.sender, null, "countdown", new String[]{"create", "2s", "Title", "--command", "/say", "Go"});
        eq("real API countdown parses its title", countdowns.list().get(0).title(), "Title");
        clock.addAndGet(2 * SECOND); countdowns.list();
        eq("real API countdown completion command", commands, List.of("say Go"));
    }
    private static Messages realMessages() throws Exception {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/messages.yml").toFile());
        Map<String, String> templates = new HashMap<>();
        for (String key : yaml.getKeys(true)) if (yaml.isString(key)) templates.put(key, yaml.getString(key));
        Messages messages = new Messages(null);
        Field field = Messages.class.getDeclaredField("templates"); field.setAccessible(true); field.set(messages, templates);
        return messages;
    }
    private static void setStarted(Object service) throws Exception {
        Field field = service.getClass().getDeclaredField("started"); field.setAccessible(true); field.setBoolean(service, true);
    }
    private static String plain(Component component) { return PLAIN.serialize(component); }
    private static void check(String name, boolean value) { if (!value) throw new AssertionError(name); passed++; }
    private static void eq(String name, Object actual, Object expected) { check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected)); }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false; if (type == long.class) return 0L;
        if (type == double.class) return 0d; if (type == float.class) return 0f;
        if (type == short.class) return (short) 0; if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0'; return 0;
    }
    private static final class Sender implements InvocationHandler {
        final boolean op; final UUID id = UUID.randomUUID(); final CommandSender sender; final List<String> messages = new ArrayList<>();
        Sender(boolean op, boolean player) {
            this.op = op;
            Class<?> type = player ? Player.class : CommandSender.class;
            sender = (CommandSender) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, this);
        }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "isOp" -> op; case "hasPermission" -> true; case "getUniqueId" -> id; case "getName" -> "Test";
                case "sendMessage" -> { if (args != null && args.length > 0 && args[0] instanceof Component c) messages.add(plain(c)); yield null; }
                case "equals" -> proxy == args[0]; case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
}
