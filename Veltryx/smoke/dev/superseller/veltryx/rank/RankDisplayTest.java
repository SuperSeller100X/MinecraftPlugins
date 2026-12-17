package dev.superseller.veltryx.rank;

import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerHideEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerShowEntityEvent;

/** Deterministic per-region scheduling and client scoreboard doubles, not a live server. */
public final class RankDisplayTest {
    private static final Logger LOG = Logger.getLogger("rank-display-test");
    private static final ThreadLocal<UUID> OWNER = new ThreadLocal<>();
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("rank-display-");
        try {
            AtomicLong clock = new AtomicLong(100_000L);
            RankStore store = new RankStore(dir.resolve("ranks.properties"), LOG, clock::get);
            store.load();
            Dispatcher scheduler = new Dispatcher();
            ClientPackets packets = new ClientPackets();
            RankDisplayService service = new RankDisplayService(store, packets, scheduler, LOG, () -> clock.get() * 1_000_000L);
            Session alice = new Session("Alice"), bob = new Session("Bob"), carol = new Session("Carol");
            join(service, alice); join(service, bob); join(service, carol); scheduler.drain();

            for (Session viewer : List.of(alice, bob, carol)) {
                Client client = packets.client(viewer);
                check("configured teams per viewer", client.teams.size() == Rank.values().length);
                check("default players are all on Player team", client.teams.get(RankGroup.single(Rank.PLAYER)).equals(Set.of("Alice", "Bob", "Carol")));
                for (Session target : List.of(alice, bob, carol)) {
                    eq("default tab label", text(client.tabs.get(target.id)), badge(Rank.PLAYER) + target.name);
                }
            }
            int firstPackets = packets.count;
            service.tick(); scheduler.drain();
            eq("unchanged refresh sends no packets", packets.count, firstPackets);
            // Simulate the server re-initializing Tab information as the client loads.
            packets.client(alice).tabs.put(bob.id, Component.text("Bob"));
            packets.client(bob).tabs.put(alice.id, Component.text("Alice"));
            service.onClientLoaded(new PlayerClientLoadedWorldEvent() {
                @Override public Player getPlayer() { return bob.player; }
            });
            scheduler.drain();
            eq("client-ready restores the joiner's label for existing viewers", text(packets.client(alice).tabs.get(bob.id)), badge(Rank.PLAYER) + "Bob");
            eq("client-ready restores existing labels for the joiner", text(packets.client(bob).tabs.get(alice.id)), badge(Rank.PLAYER) + "Alice");

            eq("temporary assignment persists", store.set(bob.id, Rank.MODERATOR, 2L), RankStore.Result.SAVED);
            int removesBeforeChange = packets.removes;
            service.rankChanged(bob.id); scheduler.drain();
            eq("rank changes transfer teams without stale removal packets", packets.removes, removesBeforeChange);
            for (Session viewer : List.of(alice, bob, carol)) {
                Client client = packets.client(viewer);
                check("old team no longer contains target", !client.teams.get(RankGroup.single(Rank.PLAYER)).contains("Bob"));
                check("all viewers see moderator team", client.teams.get(RankGroup.single(Rank.MODERATOR)).contains("Bob"));
                eq("all viewers see moderator tab", text(client.tabs.get(bob.id)), badge(Rank.MODERATOR) + "Bob");
            }
            clock.addAndGet(1_999L); service.tick(); scheduler.drain();
            eq("temporary label remains before deadline", text(packets.client(alice).tabs.get(bob.id)), badge(Rank.MODERATOR) + "Bob");
            clock.incrementAndGet(); service.tick(); scheduler.drain();
            for (Session viewer : List.of(alice, bob, carol)) {
                check("expiry returns head label to Player", packets.client(viewer).teams.get(RankGroup.single(Rank.PLAYER)).contains("Bob"));
                eq("expiry returns tab label to Player", text(packets.client(viewer).tabs.get(bob.id)), badge(Rank.PLAYER) + "Bob");
            }

            store.set(carol.id, Rank.OWNER, RankStore.PERMANENT);
            service.rankChanged(carol.id); scheduler.drain();
            check("owner is a label, not an op change", !carol.op && carol.privilegeMutations == 0);
            eq("owner appears on another viewer's tab", text(packets.client(bob).tabs.get(carol.id)), badge(Rank.OWNER) + "Carol");
            store.set(carol.id, Rank.MODERATOR, RankStore.PERMANENT);
            store.set(carol.id, Rank.OG, RankStore.PERMANENT);
            service.rankChanged(carol.id); scheduler.drain();
            assertShown(service, packets, carol, List.of(alice, bob, carol), Rank.OWNER);
            clock.addAndGet(2_999L); service.tick(); scheduler.drain();
            assertShown(service, packets, carol, List.of(alice, bob, carol), Rank.OWNER);
            clock.incrementAndGet();
            eq("chat matches the published badge while the next packet refresh is queued",
                    chat(service, carol), badge(Rank.OWNER) + "<Carol> hello");
            scheduler.drain(); service.tick(); scheduler.drain();
            assertShown(service, packets, carol, List.of(alice, bob, carol), Rank.MODERATOR);
            clock.addAndGet(3_000L); service.tick(); scheduler.drain();
            assertShown(service, packets, carol, List.of(alice, bob, carol), Rank.OG);
            clock.addAndGet(3_000L); service.tick(); scheduler.drain();
            assertShown(service, packets, carol, List.of(alice, bob, carol), Rank.OWNER);
            store.remove(carol.id, "MODERATOR"); service.rankChanged(carol.id); scheduler.drain();
            assertShown(service, packets, carol, List.of(alice, bob, carol), Rank.OWNER);
            clock.addAndGet(3_000L); service.tick(); scheduler.drain();
            assertShown(service, packets, carol, List.of(alice, bob, carol), Rank.OG);
            store.remove(carol.id, "OG"); service.rankChanged(carol.id); scheduler.drain();
            assertShown(service, packets, carol, List.of(alice, bob, carol), Rank.OWNER);
            carol.listName = Component.text("Custom Carol");
            int beforeRename = packets.count;
            service.tick(); scheduler.drain();
            check("external tab-name changes are observed", packets.count > beforeRename);
            eq("custom tab base still has exactly one rank prefix", text(packets.client(alice).tabs.get(carol.id)), badge(Rank.OWNER) + "Custom Carol");

            alice.hidden.add(bob.id);
            service.onHide(new PlayerHideEntityEvent() {
                @Override public Player getPlayer() { return alice.player; }
                @Override public Entity getEntity() { return bob.player; }
            });
            scheduler.drain();
            check("hidden target removed only for that viewer", !packets.client(alice).teams.get(RankGroup.single(Rank.PLAYER)).contains("Bob")
                    && packets.client(carol).teams.get(RankGroup.single(Rank.PLAYER)).contains("Bob"));
            alice.hidden.remove(bob.id);
            service.onShow(new PlayerShowEntityEvent() {
                @Override public Player getPlayer() { return alice.player; }
                @Override public Entity getEntity() { return bob.player; }
            });
            scheduler.drain();
            check("shown target returns to viewer team", packets.client(alice).teams.get(RankGroup.single(Rank.PLAYER)).contains("Bob"));
            eq("shown target receives a fresh tab update", text(packets.client(alice).tabs.get(bob.id)), badge(Rank.PLAYER) + "Bob");

            bob.online = false;
            quit(service, bob); scheduler.drain();
            check("quit removes member from other clients", !packets.client(alice).teams.get(RankGroup.single(Rank.PLAYER)).contains("Bob")
                    && !packets.client(carol).teams.get(RankGroup.single(Rank.PLAYER)).contains("Bob"));
            Session rejoined = new Session("Bob", bob.id);
            packets.forget(bob);
            join(service, rejoined); scheduler.drain();
            check("rejoined viewer receives all teams", packets.client(rejoined).teams.size() == Rank.values().length);
            check("existing viewers see rejoined target", packets.client(alice).teams.get(RankGroup.single(Rank.PLAYER)).contains("Bob"));
            eq("rejoined viewer sees persisted owner", text(packets.client(rejoined).tabs.get(carol.id)), badge(Rank.OWNER) + "Custom Carol");

            packets.shutdown = true;
            service.shutdown();
            for (Session viewer : List.of(alice, rejoined, carol)) {
                Client client = packets.client(viewer);
                check("shutdown removes all client-only teams", client.teams.isEmpty());
                check("default tab is restored to vanilla", client.restoredNull.contains(alice.id));
                eq("custom tab name is restored", text(client.tabs.get(carol.id)), "Custom Carol");
            }
            int stoppedPackets = packets.count;
            service.tick(); service.rankChanged(carol.id); scheduler.drain();
            eq("no queued updates after shutdown", packets.count, stoppedPackets);
            check("all live player reads and packet updates used the viewer's owner", scheduler.wrongOwner == 0 && packets.wrongOwner == 0);

            RankStore restarted = new RankStore(dir.resolve("ranks.properties"), LOG, clock::get);
            restarted.load();
            eq("labels survive a restart", restarted.view(carol.id).rank(), Rank.OWNER);
            eq("expired labels remain Player after restart", restarted.view(bob.id).rank(), Rank.PLAYER);
            ClientPackets afterRestart = new ClientPackets();
            RankDisplayService restartedDisplay = new RankDisplayService(restarted, afterRestart, scheduler, LOG);
            join(restartedDisplay, alice); join(restartedDisplay, carol); scheduler.drain();
            check("restarted display restores persisted head label", afterRestart.client(alice).teams.get(RankGroup.single(Rank.OWNER)).contains("Carol"));
            eq("restarted display restores persisted tab label", text(afterRestart.client(alice).tabs.get(carol.id)), badge(Rank.OWNER) + "Custom Carol");
            afterRestart.shutdown = true; restartedDisplay.shutdown();

            Path invalidFile = dir.resolve("broken-ranks.properties");
            Files.writeString(invalidFile, "not-a-uuid=OWNER,-1\n");
            RankStore invalid = new RankStore(invalidFile, LOG, clock::get); invalid.load();
            ClientPackets invalidPackets = new ClientPackets();
            RankDisplayService unavailable = new RankDisplayService(invalid, invalidPackets, scheduler, LOG);
            join(unavailable, alice); scheduler.drain();
            check("unreadable rank data does not falsely label everyone Player",
                    invalidPackets.client(alice).teams.values().stream().allMatch(Set::isEmpty)
                            && invalidPackets.client(alice).tabs.isEmpty());
            invalidPackets.shutdown = true; unavailable.shutdown();

            Path definitions = dir.resolve("ranks.yml");
            Files.writeString(definitions, "ranks:\n  player: Player\n  vip: VIP\n");
            RankStore custom = new RankStore(dir.resolve("custom.properties"), LOG, clock::get);
            custom.load(); custom.setCatalog(RankCatalog.load(definitions));
            Rank vip = custom.findRank("vip"); custom.set(carol.id, vip, RankStore.PERMANENT);
            ClientPackets dynamicPackets = new ClientPackets();
            RankDisplayService dynamic = new RankDisplayService(custom, dynamicPackets, scheduler, LOG);
            join(dynamic, alice); join(dynamic, carol); scheduler.drain();
            check("custom rank has a client team", dynamicPackets.client(alice).teams.get(RankGroup.single(vip)).contains("Carol"));
            eq("custom rank reaches Tab", text(dynamicPackets.client(alice).tabs.get(carol.id)), badge(vip) + "Custom Carol");
            Files.writeString(definitions, "ranks:\n  player: Player\n  vip: 'VIP Plus'\n");
            custom.setCatalog(RankCatalog.load(definitions)); dynamic.refreshDefinitions(); scheduler.drain();
            Rank renamed = custom.findRank("vip");
            check("changed label removes the old team before creating a replacement", !dynamicPackets.client(alice).teams.containsKey(RankGroup.single(vip))
                    && dynamicPackets.client(alice).teams.get(RankGroup.single(renamed)).contains("Carol"));
            eq("changed label reaches Tab", text(dynamicPackets.client(alice).tabs.get(carol.id)), badge(renamed) + "Custom Carol");
            Files.writeString(definitions, "ranks:\n  player: Player\n");
            custom.setCatalog(RankCatalog.load(definitions)); dynamic.refreshDefinitions(); scheduler.drain();
            check("removed rank returns to Player without erasing assignment", dynamicPackets.client(alice).teams.get(RankGroup.single(Rank.PLAYER)).contains("Carol"));
            eq("removed rank resets Tab", text(dynamicPackets.client(alice).tabs.get(carol.id)), badge(Rank.PLAYER) + "Custom Carol");
            check("removed definition retains the stored assignment", Files.readString(dir.resolve("custom.properties")).contains("VIP,-1"));
            Files.writeString(definitions, "ranks:\n  player: Player\n  vip: 'VIP Plus'\n");
            custom.setCatalog(RankCatalog.load(definitions)); dynamic.refreshDefinitions(); scheduler.drain();
            check("restored definition reappears without reassigning", dynamicPackets.client(alice).teams.get(RankGroup.single(renamed)).contains("Carol"));
            eq("restored label returns to Tab", text(dynamicPackets.client(alice).tabs.get(carol.id)), badge(renamed) + "Custom Carol");
            custom.close(); dynamic.refreshDefinitions(); scheduler.drain();
            eq("rank data becoming unavailable restores existing Tab label", text(dynamicPackets.client(alice).tabs.get(carol.id)), "Custom Carol");
            dynamicPackets.shutdown = true; dynamic.shutdown();

            Session retrying = new Session("Retrying");
            ClientPackets retryPackets = new ClientPackets(); retryPackets.failCreateOnce = Rank.ADMIN;
            RankDisplayService retryDisplay = new RankDisplayService(restarted, retryPackets, scheduler, LOG);
            join(retryDisplay, retrying); scheduler.drain(); retryDisplay.tick(); scheduler.drain();
            check("partial team initialization retries without duplicate creates", retryPackets.failedOnce
                    && retryPackets.client(retrying).teams.size() == Rank.values().length);
            eq("tab is eventually sent after a transient failure", text(retryPackets.client(retrying).tabs.get(retrying.id)), badge(Rank.PLAYER) + "Retrying");
            retryPackets.shutdown = true; retryDisplay.shutdown();

            RankStore expiring = new RankStore(dir.resolve("rotating-expiry.properties"), LOG, clock::get);
            expiring.load();
            Session temporary = new Session("Temporary"), watcher = new Session("Watcher");
            expiring.set(temporary.id, Rank.OWNER, RankStore.PERMANENT);
            expiring.set(temporary.id, Rank.MODERATOR, 4L);
            expiring.set(temporary.id, Rank.OG, RankStore.PERMANENT);
            ClientPackets expiryPackets = new ClientPackets();
            RankDisplayService expiryDisplay = new RankDisplayService(expiring, expiryPackets, scheduler, LOG,
                    () -> clock.get() * 1_000_000L);
            join(expiryDisplay, temporary); join(expiryDisplay, watcher); scheduler.drain();
            assertShown(expiryDisplay, expiryPackets, temporary, List.of(temporary, watcher), Rank.OWNER);
            clock.addAndGet(3_000L); expiryDisplay.tick(); scheduler.drain();
            assertShown(expiryDisplay, expiryPackets, temporary, List.of(temporary, watcher), Rank.MODERATOR);
            clock.addAndGet(1_000L); expiryDisplay.tick(); scheduler.drain();
            assertShown(expiryDisplay, expiryPackets, temporary, List.of(temporary, watcher), Rank.OG);
            eq("only the temporary assignment expired", expiring.views(temporary.id).stream().map(RankStore.View::rank).toList(),
                    List.of(Rank.OWNER, Rank.OG));
            temporary.online = false; quit(expiryDisplay, temporary); scheduler.drain();
            Session temporaryRejoined = new Session("Temporary", temporary.id);
            expiryPackets.forget(temporary);
            join(expiryDisplay, temporaryRejoined); scheduler.drain();
            assertShown(expiryDisplay, expiryPackets, temporaryRejoined, List.of(temporaryRejoined, watcher), Rank.OWNER);
            clock.addAndGet(3_000L); expiryDisplay.tick(); scheduler.drain();
            assertShown(expiryDisplay, expiryPackets, temporaryRejoined, List.of(temporaryRejoined, watcher), Rank.OG);
            expiryPackets.shutdown = true; expiryDisplay.shutdown();

            RankStore recovery = new RankStore(dir.resolve("recovery.properties"), LOG, clock::get);
            recovery.load();
            Session recover = new Session("Recover");
            recovery.set(recover.id, Rank.CONTRIBUTOR, RankStore.PERMANENT);
            recovery.set(recover.id, Rank.OG, RankStore.PERMANENT);
            ClientPackets recoveryPackets = new ClientPackets();
            RankDisplayService recoveryDisplay = new RankDisplayService(recovery, recoveryPackets, scheduler, LOG,
                    () -> clock.get() * 1_000_000L);
            join(recoveryDisplay, recover); scheduler.drain();
            clock.addAndGet(3_000L); scheduler.failNext = true;
            eq("failed player scheduling does not freeze chat rotation", chat(recoveryDisplay, recover), badge(Rank.OG) + "<Recover> hello");
            recoveryDisplay.tick(); scheduler.drain();
            assertShown(recoveryDisplay, recoveryPackets, recover, List.of(recover), Rank.OG);
            recoveryPackets.shutdown = true; recoveryDisplay.shutdown();

            RankStore chatStore = new RankStore(dir.resolve("chat-only.properties"), LOG, clock::get);
            chatStore.load();
            Session talker = new Session("Talker");
            chatStore.set(talker.id, Rank.CONTRIBUTOR, RankStore.PERMANENT);
            chatStore.set(talker.id, Rank.OG, RankStore.PERMANENT);
            RankDisplayService chatOnly = new RankDisplayService(chatStore, null, scheduler, LOG,
                    () -> clock.get() * 1_000_000L);
            eq("chat rotates even before a player task or packet bridge is available", chat(chatOnly, talker),
                    badge(Rank.CONTRIBUTOR) + "<Talker> hello");
            clock.addAndGet(3_000L);
            eq("chat-only fallback advances without a timer", chat(chatOnly, talker), badge(Rank.OG) + "<Talker> hello");
            join(chatOnly, talker); scheduler.drain();
            clock.addAndGet(3_000L); chatOnly.tick(); scheduler.drain();
            eq("chat still rotates with a missing packet bridge", chat(chatOnly, talker), badge(Rank.CONTRIBUTOR) + "<Talker> hello");
            quit(chatOnly, talker); scheduler.drain();
            Session talkerRejoined = new Session("Talker", talker.id);
            eq("reconnect starts at the first persisted assignment", chat(chatOnly, talkerRejoined),
                    badge(Rank.CONTRIBUTOR) + "<Talker> hello");
            chatOnly.shutdown();
            eq("chat is untouched after shutdown", chat(chatOnly, talkerRejoined), "<Talker> hello");
            System.out.println("Rank display scheduling/client doubles: " + passed + " passed.");
        } finally {
            OWNER.remove();
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
    }

    private static void assertShown(RankDisplayService service, ClientPackets packets, Session target,
            List<Session> viewers, Rank rank) {
        for (Session viewer : viewers) {
            Client client = packets.client(viewer);
            check("exactly one head team contains " + target.name,
                    client.teams.values().stream().filter(names -> names.contains(target.name)).count() == 1);
            check("head badge uses selected rank", client.teams.get(RankGroup.single(rank)).contains(target.name));
            eq("Tab uses the same single badge", text(client.tabs.get(target.id)), badge(rank) + target.name);
        }
        eq("chat uses the same single badge", chat(service, target), badge(rank) + "<" + target.name + "> hello");
    }
    private static String chat(RankDisplayService service, Session session) {
        AsyncChatEvent event = new AsyncChatEvent() { @Override public Player getPlayer() { return session.player; } };
        event.renderer((source, name, body, viewer) -> Component.text("<").append(name).append(Component.text("> ")).append(body));
        service.onChat(event);
        return text(event.renderer().render(session.player, Component.text(session.name), Component.text("hello"), null));
    }
    private static String badge(Rank rank) {
        String star = rank.name().equals("PLAYER") ? "✧" : "✦";
        return star + " [" + rank.displayName() + "] " + star + " ";
    }
    private static void join(RankDisplayService service, Session session) {
        service.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return session.player; } });
    }
    private static void quit(RankDisplayService service, Session session) {
        service.onQuit(new PlayerQuitEvent() { @Override public Player getPlayer() { return session.player; } });
    }
    private static String text(Component value) { return value == null ? null : ((StubComponent) value).content; }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }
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
    private static final class Session implements InvocationHandler {
        final UUID id;
        final String name;
        final Player player;
        final Set<UUID> hidden = new HashSet<>();
        Component listName;
        boolean online = true, op;
        int privilegeMutations;
        Session(String name) { this(name, UUID.randomUUID()); }
        Session(String name, UUID id) {
            this.name = name; this.id = id; this.listName = Component.text(name);
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> { assertOwner(); yield name; }
                case "playerListName" -> { assertOwner(); yield listName; }
                case "isOnline" -> { assertOwner(); yield online; }
                case "canSee" -> { assertOwner(); yield !hidden.contains(((Entity) args[0]).getUniqueId()); }
                case "isOp" -> op;
                case "setOp", "addAttachment", "removeAttachment", "recalculatePermissions" -> { privilegeMutations++; yield null; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
        void assertOwner() {
            if (!id.equals(OWNER.get())) throw new IllegalStateException("wrong player region for " + name);
        }
    }
    private static final class Dispatcher implements BiConsumer<Player, Runnable> {
        final Deque<Runnable> tasks = new ArrayDeque<>();
        int wrongOwner;
        boolean failNext;
        public void accept(Player player, Runnable task) {
            if (failNext) { failNext = false; throw new IllegalStateException("simulated scheduler rejection"); }
            UUID id = player.getUniqueId();
            tasks.add(() -> {
                UUID before = OWNER.get(); OWNER.set(id);
                try { task.run(); } catch (IllegalStateException e) { wrongOwner++; throw e; }
                finally { if (before == null) OWNER.remove(); else OWNER.set(before); }
            });
        }
        void drain() {
            int budget = 20_000;
            while (!tasks.isEmpty() && --budget > 0) tasks.remove().run();
            if (budget <= 0) throw new AssertionError("unbounded display refresh");
        }
    }
    private static final class Client {
        final Map<RankGroup, Set<String>> teams = new HashMap<>();
        final Map<UUID, Component> tabs = new HashMap<>();
        final Set<UUID> restoredNull = new HashSet<>();
    }
    private static final class ClientPackets implements RankPackets {
        final Map<UUID, Client> clients = new HashMap<>();
        int count, wrongOwner, removes;
        boolean shutdown, failedOnce;
        Rank failCreateOnce;
        Client client(Session session) { return clients.computeIfAbsent(session.id, id -> new Client()); }
        Client client(Player player) { return clients.computeIfAbsent(player.getUniqueId(), id -> new Client()); }
        void forget(Session session) { clients.remove(session.id); }
        void checkOwner(Player viewer) {
            if (!shutdown && !viewer.getUniqueId().equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("packet sent on wrong viewer region"); }
            count++;
        }
        public void createTeam(Player viewer, RankGroup rank, Collection<String> names) {
            checkOwner(viewer);
            if (failCreateOnce != null && rank.equals(RankGroup.single(failCreateOnce)) && !failedOnce) { failedOnce = true; throw new IllegalStateException("transient connection failure"); }
            for (Set<String> existing : client(viewer).teams.values()) existing.removeAll(names);
            if (client(viewer).teams.putIfAbsent(rank, new HashSet<>(names)) != null) throw new AssertionError("duplicate team creation");
        }
        public void removeTeam(Player viewer, RankGroup rank) { checkOwner(viewer); client(viewer).teams.remove(rank); }
        public void addEntry(Player viewer, RankGroup rank, String name) {
            checkOwner(viewer);
            for (Set<String> names : client(viewer).teams.values()) names.remove(name);
            client(viewer).teams.get(rank).add(name);
        }
        public void removeEntry(Player viewer, RankGroup rank, String name) { checkOwner(viewer); removes++; client(viewer).teams.get(rank).remove(name); }
        public void tabName(Player viewer, UUID target, Component value) {
            checkOwner(viewer);
            if (value == null) { client(viewer).restoredNull.add(target); client(viewer).tabs.remove(target); }
            else client(viewer).tabs.put(target, value);
        }
    }
}
