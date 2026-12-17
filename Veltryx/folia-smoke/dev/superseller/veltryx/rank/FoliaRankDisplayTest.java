package dev.superseller.veltryx.rank;

import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Concurrent Folia scheduler/region doubles; this is not a live Folia server. */
public final class FoliaRankDisplayTest {
    private static final Logger LOG = Logger.getLogger("folia-rank-display-test");
    private static final ThreadLocal<UUID> OWNER = new ThreadLocal<>();
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("folia-rank-display-");
        var pool = Executors.newFixedThreadPool(2);
        try {
            Global global = new Global();
            Bukkit.testGlobal = global;
            PlatformScheduler.init(new PluginDouble());
            AtomicLong clock = new AtomicLong(100_000L);
            RankStore ranks = new RankStore(dir.resolve("ranks.properties"), LOG, clock::get);
            ranks.load();
            Packets packets = new Packets();
            RankDisplayService display = new RankDisplayService(ranks, packets, PlatformScheduler::runForPlayer, LOG, () -> clock.get() * 1_000_000L);
            Session a = new Session("RegionA"), b = new Session("RegionB");
            Bukkit.testPlayers = List.of(a.player, b.player);
            display.start();
            check("global start queues only entity tasks", a.region.queue.size() == 1 && b.region.queue.size() == 1);
            drain(pool, a.region, b.region);
            check("both viewers see both Player head tags", packets.client(a).teams.get(RankGroup.single(Rank.PLAYER)).equals(Set.of("RegionA", "RegionB"))
                    && packets.client(b).teams.get(RankGroup.single(Rank.PLAYER)).equals(Set.of("RegionA", "RegionB")));
            eq("default tab on the other region", text(packets.client(a).tabs.get(b.id)), badge(Rank.PLAYER) + "RegionB");

            CountDownLatch go = new CountDownLatch(1);
            var first = pool.submit(() -> { go.await(); ranks.set(a.id, Rank.ADMIN, 2); display.rankChanged(a.id); return null; });
            var second = pool.submit(() -> { go.await(); ranks.set(b.id, Rank.CONTRIBUTOR, 2); display.rankChanged(b.id); return null; });
            go.countDown(); first.get(10, TimeUnit.SECONDS); second.get(10, TimeUnit.SECONDS);
            drain(pool, a.region, b.region);
            for (Session viewer : List.of(a, b)) {
                check("concurrent assignment updates both viewers", packets.client(viewer).teams.get(RankGroup.single(Rank.ADMIN)).contains("RegionA")
                        && packets.client(viewer).teams.get(RankGroup.single(Rank.CONTRIBUTOR)).contains("RegionB"));
                eq("concurrent admin tab", text(packets.client(viewer).tabs.get(a.id)), badge(Rank.ADMIN) + "RegionA");
                eq("concurrent contributor tab", text(packets.client(viewer).tabs.get(b.id)), badge(Rank.CONTRIBUTOR) + "RegionB");
            }
            clock.addAndGet(2_000L);
            global.timer.fire(); // on the global thread, not a player region
            drain(pool, a.region, b.region);
            check("global expiry tick schedules both player regions", packets.client(a).teams.get(RankGroup.single(Rank.PLAYER)).containsAll(Set.of("RegionA", "RegionB"))
                    && packets.client(b).teams.get(RankGroup.single(Rank.PLAYER)).containsAll(Set.of("RegionA", "RegionB")));
            eq("expired tab is Player", text(packets.client(b).tabs.get(a.id)), badge(Rank.PLAYER) + "RegionA");

            ranks.set(a.id, Rank.ADMIN, RankStore.PERMANENT); ranks.set(a.id, Rank.OG, RankStore.PERMANENT);
            ranks.set(b.id, Rank.CONTRIBUTOR, RankStore.PERMANENT); ranks.set(b.id, Rank.MODERATOR, RankStore.PERMANENT);
            display.rankChanged(a.id); display.rankChanged(b.id); drain(pool, a.region, b.region);
            for (Session viewer : List.of(a, b)) {
                check("two regions start with the first assigned badges",
                        packets.client(viewer).teams.get(RankGroup.single(Rank.ADMIN)).contains("RegionA")
                        && packets.client(viewer).teams.get(RankGroup.single(Rank.CONTRIBUTOR)).contains("RegionB"));
            }
            clock.addAndGet(3_000L); global.timer.fire(); drain(pool, a.region, b.region);
            for (Session viewer : List.of(a, b)) {
                Client client = packets.client(viewer);
                check("concurrent region rotations select one head team each",
                        client.teams.get(RankGroup.single(Rank.OG)).contains("RegionA")
                        && client.teams.get(RankGroup.single(Rank.MODERATOR)).contains("RegionB")
                        && client.teams.values().stream().filter(names -> names.contains("RegionA")).count() == 1
                        && client.teams.values().stream().filter(names -> names.contains("RegionB")).count() == 1);
                eq("rotated Tab A matches head", text(client.tabs.get(a.id)), badge(Rank.OG) + "RegionA");
                eq("rotated Tab B matches head", text(client.tabs.get(b.id)), badge(Rank.MODERATOR) + "RegionB");
            }
            clock.addAndGet(3_000L);
            CountDownLatch chatGate = new CountDownLatch(1);
            var chatA = pool.submit(() -> { chatGate.await(); return chat(display, a); });
            var chatB = pool.submit(() -> { chatGate.await(); return chat(display, b); });
            chatGate.countDown();
            eq("async chat A uses the published badge", chatA.get(10, TimeUnit.SECONDS), badge(Rank.OG) + "RegionA: hello");
            eq("async chat B uses the published badge", chatB.get(10, TimeUnit.SECONDS), badge(Rank.MODERATOR) + "RegionB: hello");
            drain(pool, a.region, b.region);
            for (Session viewer : List.of(a, b)) {
                check("async chat requests rotations on the correct regions",
                        packets.client(viewer).teams.get(RankGroup.single(Rank.ADMIN)).contains("RegionA")
                        && packets.client(viewer).teams.get(RankGroup.single(Rank.CONTRIBUTOR)).contains("RegionB"));
            }
            ranks.set(a.id, Rank.PLAYER, RankStore.PERMANENT); ranks.set(b.id, Rank.PLAYER, RankStore.PERMANENT);
            display.rankChanged(a.id); display.rankChanged(b.id); drain(pool, a.region, b.region);

            display.rankChanged(a.id); // queue a task for the old session
            a.online = false;
            withOwner(a.id, () -> display.onQuit(new PlayerQuitEvent() { @Override public Player getPlayer() { return a.player; } }));
            Session replacement = new Session("RegionA", a.id);
            Bukkit.testPlayers = List.of(replacement.player, b.player);
            display.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return replacement.player; } });
            drain(pool, a.region, b.region, replacement.region);
            check("stale queued task did not resurrect the old session", packets.client(b).teams.get(RankGroup.single(Rank.PLAYER)).contains("RegionA")
                    && packets.client(replacement).teams.get(RankGroup.single(Rank.PLAYER)).containsAll(Set.of("RegionA", "RegionB")));
            check("all player and packet operations use viewer regions", a.wrongOwner == 0 && b.wrongOwner == 0
                    && replacement.wrongOwner == 0 && packets.wrongOwner == 0);
            packets.stopping = true;
            display.shutdown();
            check("timer is cancelled during shutdown", global.timer.cancelled);
            check("shutdown sends client-only team removal for remaining viewers", packets.client(b).teams.isEmpty()
                    && packets.client(replacement).teams.isEmpty());
            int count = packets.count;
            global.timer.fire(); drain(pool, a.region, b.region, replacement.region);
            eq("cancelled timer cannot send after shutdown", packets.count, count);
            System.out.println("Folia rank display scheduler doubles: " + passed + " passed.");
        } finally {
            pool.shutdownNow(); OWNER.remove(); Bukkit.testPlayers = List.of();
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
    }
    private static void drain(java.util.concurrent.ExecutorService pool, Region... regions) throws Exception {
        for (int n = 0; n < 1_000; n++) {
            boolean any = false;
            for (Region region : regions) any |= !region.queue.isEmpty();
            if (!any) return;
            List<java.util.concurrent.Future<?>> jobs = new ArrayList<>();
            for (Region region : regions) jobs.add(pool.submit(region::drain));
            for (var job : jobs) job.get(10, TimeUnit.SECONDS);
        }
        throw new AssertionError("unbounded region scheduling");
    }
    private static void withOwner(UUID id, Runnable task) {
        UUID before = OWNER.get(); OWNER.set(id);
        try { task.run(); } finally { if (before == null) OWNER.remove(); else OWNER.set(before); }
    }
    private static String chat(RankDisplayService display, Session session) {
        AsyncChatEvent event = new AsyncChatEvent() { @Override public Player getPlayer() { return session.player; } };
        event.renderer((source, name, message, audience) -> name.append(Component.text(": ")).append(message));
        display.onChat(event);
        return text(event.renderer().render(session.player, Component.text(session.name), Component.text("hello"), null));
    }
    private static String badge(Rank rank) {
        String star = rank.name().equals("PLAYER") ? "✧" : "✦";
        return star + " [" + rank.displayName() + "] " + star + " ";
    }
    private static String text(Component c) { return c == null ? null : ((StubComponent) c).content; }
    private static void check(String name, boolean value) { if (!value) throw new AssertionError(name); passed++; }
    private static void eq(String name, Object actual, Object expected) {
        check(name + " expected=" + expected + " actual=" + actual, java.util.Objects.equals(actual, expected));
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
    private static final class PluginDouble extends JavaPlugin { @Override public Logger getLogger() { return LOG; } }
    private static final class Task implements ScheduledTask {
        final Consumer<ScheduledTask> action;
        volatile boolean cancelled;
        Task(Consumer<ScheduledTask> action) { this.action = action; }
        public CancelledState cancel() { cancelled = true; return CancelledState.CANCELLED_BY_CALLER; }
        void fire() { if (!cancelled) action.accept(this); }
    }
    private static final class Global implements GlobalRegionScheduler {
        Task timer;
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task) { return new Task(task); }
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delay) { return new Task(task); }
        public ScheduledTask runAtFixedRate(Plugin plugin, Consumer<ScheduledTask> task, long delay, long period) {
            return timer = new Task(task);
        }
    }
    private static final class Region implements EntityScheduler {
        final UUID owner;
        final Queue<Task> queue = new ConcurrentLinkedQueue<>();
        Region(UUID owner) { this.owner = owner; }
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> action, Runnable retired) {
            Task task = new Task(action); queue.add(task); return task;
        }
        void drain() { withOwner(owner, () -> { Task task; while ((task = queue.poll()) != null) task.fire(); }); }
    }
    private static final class Session implements InvocationHandler {
        final UUID id;
        final String name;
        final Player player;
        final Region region;
        volatile boolean online = true;
        int wrongOwner;
        Session(String name) { this(name, UUID.randomUUID()); }
        Session(String name, UUID id) {
            this.name = name; this.id = id; this.region = new Region(id);
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getScheduler" -> region;
                case "isOnline" -> online;
                case "getName" -> { verifyOwner(); yield name; }
                case "playerListName" -> { verifyOwner(); yield Component.text(name); }
                case "canSee" -> { verifyOwner(); yield true; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
        void verifyOwner() { if (!id.equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong region for " + name); } }
    }
    private static final class Client {
        final Map<RankGroup, Set<String>> teams = new HashMap<>();
        final Map<UUID, Component> tabs = new HashMap<>();
    }
    private static final class Packets implements RankPackets {
        final Map<Player, Client> clients = new ConcurrentHashMap<>();
        volatile boolean stopping;
        volatile int count, wrongOwner;
        Client client(Session session) { return client(session.player); }
        Client client(Player player) { return clients.computeIfAbsent(player, key -> new Client()); }
        synchronized void verify(Player player) {
            if (!stopping && !player.getUniqueId().equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("packet off viewer region"); }
            count++;
        }
        public void createTeam(Player viewer, RankGroup rank, Collection<String> entries) {
            verify(viewer); if (client(viewer).teams.putIfAbsent(rank, new HashSet<>(entries)) != null) throw new AssertionError("duplicate team");
        }
        public void removeTeam(Player viewer, RankGroup rank) { verify(viewer); client(viewer).teams.remove(rank); }
        public void addEntry(Player viewer, RankGroup rank, String entry) {
            verify(viewer); for (Set<String> team : client(viewer).teams.values()) team.remove(entry); client(viewer).teams.get(rank).add(entry);
        }
        public void removeEntry(Player viewer, RankGroup rank, String entry) { verify(viewer); client(viewer).teams.get(rank).remove(entry); }
        public void tabName(Player viewer, UUID id, Component name) { verify(viewer); client(viewer).tabs.put(id, name); }
    }
}
