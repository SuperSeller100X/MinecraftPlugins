package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rank.Rank;
import dev.superseller.veltryx.rank.RankCatalog;
import dev.superseller.veltryx.rank.RankCommand;
import dev.superseller.veltryx.rank.RankStore;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Stateful offline doubles; no live server or client is started. */
public final class RankTest {
    private static final Logger LOG = Logger.getLogger("rank-test");
    private static final Path RESOURCES = Path.of("src/main/resources");
    private static int passed, failed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("veltryx-ranks-");
        try {
            basicStorage(dir.resolve("basic"));
            catalogCases(dir.resolve("catalog"));
            failureCases(dir.resolve("failures"));
            concurrency(dir.resolve("concurrent"));
            commandCases(dir.resolve("commands"));
        } finally {
            Bukkit.testOnlinePlayers = List.of();
            Bukkit.testOfflinePlayerLookup = null;
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("Ranks: " + passed + " passed, " + failed + " failed.");
        if (failed != 0) System.exit(1);
    }

    private static void basicStorage(Path root) throws Exception {
        AtomicLong clock = new AtomicLong(1_000_000L);
        Path file = root.resolve("ranks.properties");
        RankStore ranks = new RankStore(file, LOG, clock::get); ranks.load();
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        eq("default Player", ranks.view(a).rank(), Rank.PLAYER);
        for (Rank rank : Rank.values()) {
            eq("parse rank " + rank, Rank.parse(rank.displayName().toLowerCase(Locale.ROOT)), rank);
        }
        check("unknown rank is rejected", Rank.parse("adminn") == null && Rank.parse(null) == null);
        eq("assign first rank", ranks.set(a, Rank.CONTRIBUTOR, RankStore.PERMANENT), RankStore.Result.SAVED);
        eq("assign temporary second rank", ranks.set(a, Rank.MODERATOR, 2), RankStore.Result.SAVED);
        eq("assign third rank", ranks.set(a, Rank.OG, RankStore.PERMANENT), RankStore.Result.SAVED);
        eq("three ranks preserve order", ranks.views(a).stream().map(RankStore.View::rank).toList(), List.of(Rank.CONTRIBUTOR, Rank.MODERATOR, Rank.OG));
        byte[] beforeFull = Files.readAllBytes(file);
        eq("fourth rank refused", ranks.set(a, Rank.ADMIN, RankStore.PERMANENT), RankStore.Result.FULL);
        check("full rejection does not rewrite file", java.util.Arrays.equals(beforeFull, Files.readAllBytes(file)));
        eq("updating existing rank at capacity works", ranks.set(a, Rank.OG, RankStore.PERMANENT), RankStore.Result.SAVED);
        eq("other player independent", ranks.set(b, Rank.OWNER, RankStore.PERMANENT), RankStore.Result.SAVED);
        RankStore rebooted = new RankStore(file, LOG, clock::get); rebooted.load();
        eq("all labels survive restart", rebooted.views(a).stream().map(RankStore.View::rank).toList(), List.of(Rank.CONTRIBUTOR, Rank.MODERATOR, Rank.OG));
        eq("other player survives restart", rebooted.view(b).rank(), Rank.OWNER);
        eq("unassigned Player survives restart", rebooted.view(c).rank(), Rank.PLAYER);
        eq("temporary rank remaining seconds", rebooted.views(a).get(1).remainingSeconds(), 2L);
        clock.addAndGet(1_001L);
        eq("fractional last second rounds up", rebooted.views(a).get(1).remainingSeconds(), 1L);
        clock.addAndGet(999L);
        eq("one rank expires without removing others", rebooted.views(a).stream().map(RankStore.View::rank).toList(), List.of(Rank.CONTRIBUTOR, Rank.OG));
        clock.addAndGet(-1_000L);
        eq("observed expiry cannot revive on clock rollback", rebooted.views(a).size(), 2);
        clock.addAndGet(1_001L);
        eq("remove just OG", rebooted.remove(a, "og"), RankStore.Result.SAVED);
        eq("remaining rank retained", rebooted.view(a).rank(), Rank.CONTRIBUTOR);
        eq("remove absent rank reports not assigned", rebooted.remove(a, "og"), RankStore.Result.NOT_ASSIGNED);
        eq("update same rank to timed", rebooted.set(a, Rank.CONTRIBUTOR, 3), RankStore.Result.SAVED);
        eq("update same rank to permanent", rebooted.set(a, Rank.CONTRIBUTOR, RankStore.PERMANENT), RankStore.Result.SAVED);
        clock.addAndGet(10_000L);
        eq("old deadline cannot expire renewed rank", rebooted.view(a).rank(), Rank.CONTRIBUTOR);
        eq("setting Player clears assigned labels", rebooted.set(a, Rank.PLAYER, 30), RankStore.Result.SAVED);
        eq("Player is default", rebooted.view(a).rank(), Rank.PLAYER);
        RankStore cleared = new RankStore(file, LOG, clock::get); cleared.load();
        eq("clear survives restart", cleared.view(a).rank(), Rank.PLAYER);
        check("default Player has no stored entry", !Files.readString(file).contains(a.toString()));
        byte[] before = Files.readAllBytes(file);
        eq("zero duration rejected", cleared.set(a, Rank.OWNER, 0), RankStore.Result.INVALID_DURATION);
        eq("negative duration rejected", cleared.set(a, Rank.OWNER, -5), RankStore.Result.INVALID_DURATION);
        eq("duration overflow rejected", cleared.set(a, Rank.OWNER, Long.MAX_VALUE / 1000L + 1), RankStore.Result.INVALID_DURATION);
        check("invalid duration does not rewrite", java.util.Arrays.equals(before, Files.readAllBytes(file)));
        // A pre-upgrade single-rank file is read unchanged and expands only on a write.
        Files.writeString(file, c + "=OG,-1\n", StandardCharsets.ISO_8859_1);
        RankStore legacy = new RankStore(file, LOG, clock::get); legacy.load();
        eq("legacy single-rank file loads", legacy.view(c).rank(), Rank.OG);
        eq("legacy entry accepts another rank", legacy.set(c, Rank.ADMIN, RankStore.PERMANENT), RankStore.Result.SAVED);
        RankStore migrated = new RankStore(file, LOG, clock::get); migrated.load();
        eq("migrated ranks both survive", migrated.views(c).stream().map(RankStore.View::rank).toList(), List.of(Rank.OG, Rank.ADMIN));
    }

    private static void catalogCases(Path root) throws Exception {
        Files.createDirectories(root);
        Path yml = root.resolve("ranks.yml"), file = root.resolve("ranks.properties");
        Files.copy(RESOURCES.resolve("ranks.yml"), yml);
        RankCatalog defaults = RankCatalog.load(yml);
        eq("shipped YAML includes OG", defaults.get("og"), Rank.OG);
        eq("shipped YAML has six ranks", defaults.all().size(), 6);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RankStore store = new RankStore(file, LOG, clock::get); store.load(); store.setCatalog(defaults);
        UUID player = UUID.randomUUID();
        eq("OG can be assigned", store.set(player, store.findRank("oG"), RankStore.PERMANENT), RankStore.Result.SAVED);
        eq("OG is displayed", store.view(player).rank(), Rank.OG);
        Files.writeString(yml, "ranks:\n  player: 'Player'\n  og: 'Original Gangster'\n  vip_plus: 'VIP Plus'\n");
        RankCatalog custom = RankCatalog.load(yml); store.setCatalog(custom);
        eq("existing id uses reloaded label", store.view(player).rank().displayName(), "Original Gangster");
        Rank vip = store.findRank("VIP_PLUS");
        check("new ID is case-insensitive", vip != null && vip.displayName().equals("VIP Plus"));
        eq("remove OG before isolated custom-rank checks", store.remove(player, "OG"), RankStore.Result.SAVED);
        eq("custom rank can be assigned", store.set(player, vip, 10), RankStore.Result.SAVED);
        RankStore restarted = new RankStore(file, LOG, clock::get); restarted.load(); restarted.setCatalog(custom);
        eq("custom rank survives restart", restarted.view(player).rank(), vip);
        restarted.setCatalog(defaults);
        eq("removed ID displays Player", restarted.view(player).rank(), Rank.PLAYER);
        check("unknown assignment is retained on disk", Files.readString(file).contains("VIP_PLUS"));
        restarted.setCatalog(custom);
        eq("re-added ID restores assignment", restarted.view(player).rank(), vip);
        clock.addAndGet(10_000L);
        eq("custom temporary rank expires to Player", restarted.view(player).rank(), Rank.PLAYER);
        for (String invalid : List.of("ranks:\n  og: OG\n", "ranks:\n  player: Player\n  Player: Other\n",
                "ranks:\n  player: Player\n  id-too-long-for-team: Nope\n", "ranks:\n  player: Player\n  bad: ''\n")) {
            Files.writeString(yml, invalid);
            boolean rejected = false;
            try { RankCatalog.load(yml); } catch (IllegalArgumentException | org.bukkit.configuration.InvalidConfigurationException ex) { rejected = true; }
            check("invalid catalog rejected without rewrite", rejected && Files.readString(yml).equals(invalid));
        }
    }

    private static void failureCases(Path root) throws Exception {
        AtomicLong clock = new AtomicLong(10_000L);
        Path file = root.resolve("ranks.properties");
        RankStore ranks = new RankStore(file, LOG, clock::get);
        ranks.load();
        UUID a = UUID.randomUUID();
        ranks.set(a, Rank.OWNER, RankStore.PERMANENT);
        Path backup = root.resolve("backup.properties");
        Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING);
        Files.createDirectory(file);
        eq("failed replacement reports failure", ranks.set(a, Rank.ADMIN, RankStore.PERMANENT), RankStore.Result.UNAVAILABLE);
        eq("failed replacement does not publish rank", ranks.view(a).rank(), Rank.OWNER);
        try (var entries = Files.list(root)) {
            check("failed replacement cleans temporary files", entries.noneMatch(path -> path.getFileName().toString().startsWith(".ranks-")));
        }
        Files.delete(file);
        Files.move(backup, file);
        eq("retry after repair succeeds", ranks.set(a, Rank.ADMIN, RankStore.PERMANENT), RankStore.Result.SAVED);
        ranks.close();
        check("closed store does not serve possibly stale data", ranks.view(a) == null);
        eq("closed store rejects later writes", ranks.set(a, Rank.OWNER, RankStore.PERMANENT), RankStore.Result.UNAVAILABLE);
        RankStore reenabled = new RankStore(file, LOG, clock::get);
        reenabled.load();
        eq("new instance sees both ranks after successful save", reenabled.views(a).stream().map(RankStore.View::rank).toList(), List.of(Rank.OWNER, Rank.ADMIN));

        String[] bad = {
            "not-a-uuid=ADMIN,-1\n", a + "=INVALID!, -1\n", a + "=PLAYER,-1\n",
            a + "=ADMIN,0\n", a + "=ADMIN,-2\n", a + "=ADMIN,not-a-time\n",
            a + "=ADMIN,-1,extra\n", a + "=ADMIN\\u12xz\n",
            a + "=ADMIN,-1;ADMIN,-1\n", a + "=ADMIN,-1;OG,-1;OWNER,-1;MODERATOR,-1\n",
            a + "=ADMIN,-1\n" + a + "=OG,-1\n"
        };
        for (int i = 0; i < bad.length; i++) {
            Path corrupt = root.resolve("bad-" + i + ".properties");
            Files.writeString(corrupt, bad[i], StandardCharsets.ISO_8859_1);
            RankStore blocked = new RankStore(corrupt, LOG, clock::get);
            blocked.load();
            check("malformed file is not treated as Player " + i, blocked.view(a) == null);
            eq("malformed file is write-protected " + i, blocked.set(a, Rank.OWNER, RankStore.PERMANENT), RankStore.Result.UNAVAILABLE);
            eq("malformed file is preserved " + i, Files.readString(corrupt, StandardCharsets.ISO_8859_1), bad[i]);
        }
    }

    private static void concurrency(Path root) throws Exception {
        AtomicLong clock = new AtomicLong(20_000L);
        Path file = root.resolve("ranks.properties");
        RankStore ranks = new RankStore(file, LOG, clock::get);
        ranks.load();
        List<UUID> ids = java.util.stream.IntStream.range(0, 32).mapToObj(i -> UUID.randomUUID()).toList();
        CountDownLatch go = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(8);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<RankStore.Result>>();
            for (UUID id : ids) futures.add(executor.submit(() -> {
                go.await();
                return ranks.set(id, Rank.MODERATOR, 60);
            }));
            go.countDown();
            for (var future : futures) eq("concurrent write succeeds", future.get(30, TimeUnit.SECONDS), RankStore.Result.SAVED);
        } finally {
            executor.shutdownNow();
        }
        RankStore rebooted = new RankStore(file, LOG, clock::get);
        rebooted.load();
        for (UUID id : ids) eq("concurrent assignment survives restart", rebooted.view(id).rank(), Rank.MODERATOR);
        clock.addAndGet(60_000L);
        for (UUID id : ids) eq("concurrent assignment expires", rebooted.view(id).rank(), Rank.PLAYER);
    }

    private static void commandCases(Path root) throws Exception {
        Files.createDirectories(root);
        AtomicLong clock = new AtomicLong(500_000L);
        RankStore ranks = new RankStore(root.resolve("ranks.properties"), LOG, clock::get);
        ranks.load();
        Messages messages = new Messages(new FakePlugin(root));
        messages.reload();
        RankCommand command = new RankCommand(ranks, messages);
        PlayerState alice = new PlayerState("Alice", false, true);
        PlayerState op = new PlayerState("Operator", true, false);
        PlayerState bob = new PlayerState("Bob", false, false);
        UUID offlineId = UUID.randomUUID();
        OfflinePlayer offline = offline("OfflineUser", offlineId, true);
        OfflinePlayer stranger = offline("Stranger", UUID.randomUUID(), false);
        Bukkit.testOnlinePlayers = List.of(alice.player, op.player, bob.player);
        Bukkit.testOfflinePlayerLookup = input -> Map.of("offlineuser", offline, "stranger", stranger)
                .get(input.toLowerCase(Locale.ROOT));
        TestSender console = new TestSender(true);

        run(command, alice.player);
        check("every player may check their own rank", alice.last().contains("Your ranks:"));
        run(command, console);
        check("console cannot ask for its own rank", console.last().contains("Only players"));
        run(command, op.player, "set", "Alice", "oWnEr");
        eq("op may set a rank without an extra permission", ranks.view(alice.id).rank(), Rank.OWNER);
        check("successful permanent set is confirmed", op.last().contains("Added") && !op.last().contains("Missing message"));
        run(command, alice.player, "set", "Bob", "Admin");
        eq("non-op Owner with all permissions cannot set ranks", ranks.view(bob.id).rank(), Rank.PLAYER);
        check("non-op receives denial", alice.last().contains("don't have permission"));
        check("setting Owner did not grant OP", !alice.player.isOp() && alice.player.hasPermission("anything"));
        run(command, console, "set", "OfflineUser", "Moderator", "2h");
        eq("console can set a known offline player's rank", ranks.view(offlineId).rank(), Rank.MODERATOR);
        check("timed set is confirmed", console.last().contains(" for "));
        eq("timed offline rank has requested duration", ranks.view(offlineId).remainingSeconds(), 7200L);
        run(command, op.player, "set", "Stranger", "Admin");
        check("never-seen offline player is rejected", op.last().contains("Could not find a player"));
        run(command, op.player, "set", "Unknown", "Admin");
        check("unknown target is rejected", op.last().contains("Could not find a player"));

        for (String bad : List.of("0", "0s", "-1", "1.5h", "1h30m", "5x", "9223372036854775807", "999999999999999999999999999999h", "9223372036854776")) {
            run(command, op.player, "set", "Alice", "Admin", bad);
            eq("bad duration preserves rank " + bad, ranks.view(alice.id).rank(), Rank.OWNER);
            check("bad duration reports error " + bad, op.last().contains("positive time"));
        }
        run(command, op.player, "set", "Alice", "Invisible");
        eq("invalid rank leaves prior value", ranks.view(alice.id).rank(), Rank.OWNER);
        check("invalid rank explains available IDs", op.last().contains("Available rank IDs:"));
        run(command, op.player, "set", "Alice");
        check("missing arguments show usage", op.last().contains(" set "));
        run(command, op.player, "set", "Alice", "Admin", "1h", "extra");
        eq("extra arguments cannot change rank", ranks.view(alice.id).rank(), Rank.OWNER);
        run(command, op.player, "unknown");
        check("unknown operation shows usage", op.last().contains(" set "));

        run(command, op.player, "set", "Alice", "Moderator", "1h");
        run(command, op.player, "set", "Alice", "OG");
        eq("three command-assigned ranks", ranks.views(alice.id).stream().map(RankStore.View::rank).toList(), List.of(Rank.OWNER, Rank.MODERATOR, Rank.OG));
        run(command, op.player, "set", "Alice", "Admin");
        check("fourth rank tells operator to remove one", op.last().contains("three ranks"));
        run(command, alice.player);
        check("self view uses the multi-rank message", alice.last().contains("Your ranks:"));
        check("rank view retains the temporary duration", ranks.views(alice.id).get(1).remainingSeconds() == 3600L);
        run(command, alice.player, "remove", "Alice", "Owner");
        check("non-op cannot remove rank", ranks.hasRank(alice.id, "owner"));
        run(command, op.player, "remove", "Alice", "Owner");
        check("op removes only specified rank", !ranks.hasRank(alice.id, "owner") && ranks.hasRank(alice.id, "og"));
        clock.addAndGet(3_600_000L);
        eq("temporary rank expires while OG remains", ranks.view(alice.id).rank(), Rank.OG);
        run(command, op.player, "remove", "Alice", "OG");
        eq("last removal restores default", ranks.view(alice.id).rank(), Rank.PLAYER);
        run(command, op.player, "set", "Alice", "Admin", "PERMANENT");
        eq("explicit permanent keyword works", ranks.view(alice.id).rank(), Rank.ADMIN);
        clock.addAndGet(100_000_000L);
        eq("permanent rank does not expire", ranks.view(alice.id).rank(), Rank.ADMIN);
        run(command, op.player, "set", "Alice", "PLAYER", "1d");
        eq("Player resets even with a time argument", ranks.view(alice.id).rank(), Rank.PLAYER);
        check("reset is confirmed without a fictitious expiry", !op.last().contains(" for "));

        eq("op completion offers set", command.onTabComplete(op.player, null, "rank", new String[]{"S"}), List.of("set"));
        check("non-op completion does not expose administration", command.onTabComplete(alice.player, null, "rank", new String[]{""}).isEmpty());
        eq("online names are completed", command.onTabComplete(op.player, null, "rank", new String[]{"set", "a"}), List.of("Alice"));
        eq("rank names are completed case-insensitively", command.onTabComplete(op.player, null, "rank", new String[]{"set", "Alice", "m"}), List.of("Moderator"));
        check("duration suggestions include permanent", command.onTabComplete(op.player, null, "rank", new String[]{"set", "Alice", "Admin", "p"}).equals(List.of("perm")));
        check("no completion for extra arguments", command.onTabComplete(op.player, null, "rank", new String[]{"set", "Alice", "Admin", "1h", ""}).isEmpty());
        check("no suggestions for an unknown operation", command.onTabComplete(op.player, null, "rank", new String[]{"other", ""}).isEmpty());

        ranks.close();
        run(command, alice.player);
        check("unavailable store reports error rather than claiming Player", alice.last().contains("Ranks are unavailable"));
        run(command, op.player, "set", "Alice", "Admin");
        check("failed assignment reports error", op.last().contains("Ranks are unavailable"));
    }

    private static void run(RankCommand command, CommandSender sender, String... args) {
        check("command handled", command.onCommand(sender, null, "rank", args));
    }

    private static OfflinePlayer offline(String name, UUID id, boolean seen) {
        return (OfflinePlayer) Proxy.newProxyInstance(OfflinePlayer.class.getClassLoader(), new Class<?>[]{OfflinePlayer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName" -> name;
                    case "isOnline" -> false;
                    case "hasPlayedBefore" -> seen;
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static String text(Component component) { return ((StubComponent) component).content; }
    private static void check(String name, boolean value) {
        if (value) passed++; else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(String name, Object actual, Object expected) {
        check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected));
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

    private static final class FakePlugin extends JavaPlugin {
        final Path data;
        FakePlugin(Path data) { this.data = data; }
        @Override public java.io.File getDataFolder() { return data.toFile(); }
        @Override public Logger getLogger() { return LOG; }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(RESOURCES.resolve(name)); } catch (Exception ex) { return null; }
        }
    }
    private static final class TestSender implements CommandSender {
        final boolean op;
        final List<String> messages = new ArrayList<>();
        TestSender(boolean op) { this.op = op; }
        public void sendMessage(Component message) { messages.add(text(message)); }
        public boolean hasPermission(String permission) { return false; }
        public boolean isOp() { return op; }
        public String getName() { return "Console"; }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
    }
    private static final class PlayerState implements InvocationHandler {
        final UUID id = UUID.randomUUID();
        final String name;
        final boolean op, permission;
        final Player player;
        final List<String> messages = new ArrayList<>();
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
                case "sendMessage" -> { messages.add(text((Component) args[0])); yield null; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
    }
}
