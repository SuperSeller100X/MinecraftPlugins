package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rank.Rank;
import dev.superseller.veltryx.rank.RankCommand;
import dev.superseller.veltryx.rank.RankStore;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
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
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** Concurrent region-command doubles; no live Folia server is started. */
public final class FoliaRankTest {
    private static final ThreadLocal<UUID> OWNER = new ThreadLocal<>();
    private static final Logger LOG = Logger.getLogger("folia-rank-test");
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("folia-ranks-");
        try {
            AtomicLong clock = new AtomicLong(100_000L);
            RankStore store = new RankStore(dir.resolve("ranks.properties"), LOG, clock::get);
            store.load();
            Messages messages = new Messages(new PluginDouble(dir));
            messages.reload();
            RankCommand command = new RankCommand(store, messages);
            Viewer a = new Viewer("RegionA", true), b = new Viewer("RegionB", true);
            Viewer c = new Viewer("OwnerLabel", false);
            Bukkit.testPlayers = List.of(a.player, b.player, c.player);
            CountDownLatch go = new CountDownLatch(1);
            var pool = Executors.newFixedThreadPool(2);
            try {
                var first = pool.submit(() -> {
                    go.await();
                    withOwner(a.id, () -> command.onCommand(a.player, null, "rank", new String[]{"set", "RegionB", "Moderator", "1m"}));
                    return null;
                });
                var second = pool.submit(() -> {
                    go.await();
                    withOwner(b.id, () -> command.onCommand(b.player, null, "rank", new String[]{"set", "RegionA", "Contributor", "2m"}));
                    return null;
                });
                go.countDown();
                first.get(30, TimeUnit.SECONDS);
                second.get(30, TimeUnit.SECONDS);
            } finally {
                pool.shutdownNow();
            }
            check("both region commands save their separate assignments", store.view(a.id).rank() == Rank.CONTRIBUTOR
                    && store.view(b.id).rank() == Rank.MODERATOR);
            check("each sender receives its own confirmation", a.messages.size() == 1 && b.messages.size() == 1
                    && a.messages.get(0).contains("Added") && b.messages.get(0).contains("Added"));
            check("target regions are not sent unsolicited messages", c.messages.isEmpty());
            RankStore restarted = new RankStore(dir.resolve("ranks.properties"), LOG, clock::get);
            restarted.load();
            check("concurrent writes persist across restart", restarted.view(a.id).rank() == Rank.CONTRIBUTOR
                    && restarted.view(b.id).rank() == Rank.MODERATOR);
            withOwner(a.id, () -> command.onCommand(a.player, null, "rank", new String[]{"set", "OwnerLabel", "Owner"}));
            withOwner(c.id, () -> command.onCommand(c.player, null, "rank", new String[]{"set", "RegionA", "Admin"}));
            check("Owner label alone does not authorize commands", store.view(c.id).rank() == Rank.OWNER
                    && store.view(a.id).rank() == Rank.CONTRIBUTOR && c.messages.get(0).contains("permission"));
            withOwner(b.id, () -> command.onCommand(b.player, null, "rank", new String[]{}));
            check("a player can query their own rank on their region", b.messages.get(b.messages.size() - 1).contains("Your rank"));
            clock.addAndGet(60_000L);
            check("first temporary label expires independently", store.view(b.id).rank() == Rank.PLAYER
                    && store.view(a.id).rank() == Rank.CONTRIBUTOR);
            clock.addAndGet(60_000L);
            check("second temporary label expires to Player", store.view(a.id).rank() == Rank.PLAYER);
            check("no sender was messaged off its owner region", a.wrongOwner == 0 && b.wrongOwner == 0 && c.wrongOwner == 0);
            System.out.println("Folia rank command doubles: " + passed + " passed.");
        } finally {
            Bukkit.testPlayers = List.of();
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
    }
    private static void withOwner(UUID id, Runnable task) {
        UUID before = OWNER.get(); OWNER.set(id);
        try { task.run(); } finally { if (before == null) OWNER.remove(); else OWNER.set(before); }
    }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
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
    private static final class PluginDouble extends JavaPlugin {
        final Path dir;
        PluginDouble(Path dir) { this.dir = dir; }
        @Override public java.io.File getDataFolder() { return dir.toFile(); }
        @Override public Logger getLogger() { return LOG; }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); }
            catch (Exception ex) { return null; }
        }
    }
    private static final class Viewer implements InvocationHandler {
        final UUID id = UUID.randomUUID();
        final String name;
        final boolean op;
        final Player player;
        final List<String> messages = new ArrayList<>();
        int wrongOwner;
        Viewer(String name, boolean op) {
            this.name = name; this.op = op;
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> name;
                case "isOnline", "hasPlayedBefore" -> true;
                case "isOp", "hasPermission" -> op;
                case "sendMessage" -> {
                    if (!id.equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong region"); }
                    messages.add(((StubComponent) args[0]).content); yield null;
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
    }
}
