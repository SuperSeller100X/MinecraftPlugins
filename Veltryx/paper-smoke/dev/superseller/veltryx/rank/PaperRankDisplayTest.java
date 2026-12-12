package dev.superseller.veltryx.rank;

import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerJoinEvent;

/** Real Paper/Adventure event and component tests with client packet doubles, not a running server. */
public final class PaperRankDisplayTest {
    private static final Logger LOG = Logger.getLogger("paper-rank-display-test");
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("paper-rank-display-");
        try {
            AtomicLong clock = new AtomicLong(1_000_000L);
            RankStore store = new RankStore(dir.resolve("ranks.properties"), LOG, clock::get);
            store.load();
            FakePackets packets = new FakePackets();
            RankDisplayService service = new RankDisplayService(store, packets, (player, task) -> task.run(), LOG, () -> clock.get() * 1_000_000L);
            State alice = new State("Alice"), bob = new State("Bob");
            alice.listName = Component.text("Sir ", NamedTextColor.GOLD).append(Component.text("Alice", NamedTextColor.RED));
            service.onJoin(new PlayerJoinEvent(alice.player, (Component) null));
            service.onJoin(new PlayerJoinEvent(bob.player, (Component) null));
            Component actual = packets.tab(bob.id, alice.id);
            eq("real Adventure preserves styled custom tab base", actual,
                    RankGroup.single(Rank.PLAYER).prefix().append(alice.listName));
            eq("default rank appears once in tab", plain(actual), badge(Rank.PLAYER) + "Sir Alice");
            eq("ordinary player gets explicit Player tab label", plain(packets.tab(alice.id, bob.id)), badge(Rank.PLAYER) + "Bob");
            check("display names are not globally modified", alice.displayNameWrites == 0 && bob.displayNameWrites == 0);

            ChatRenderer renderer = (source, name, body, viewer) -> Component.text("<").append(name)
                    .append(Component.text("> ")).append(body);
            for (Rank rank : Rank.values()) {
                store.set(alice.id, Rank.PLAYER, RankStore.PERMANENT);
                store.set(alice.id, rank, RankStore.PERMANENT);
                AsyncChatEvent event = event(alice, renderer);
                service.onChat(event);
                eq("chat label " + rank, render(event, alice), badge(rank) + "<Alice> hello");
                check("message and audience remain untouched", plain(event.message()).equals("hello") && event.viewers().isEmpty());
                check("chat is not cancelled", !event.isCancelled());
            }
            store.set(alice.id, Rank.PLAYER, RankStore.PERMANENT);
            store.set(alice.id, Rank.MODERATOR, 2);
            service.rankChanged(alice.id);
            eq("styled tab base gets current rank only once", plain(packets.tab(bob.id, alice.id)), badge(Rank.MODERATOR) + "Sir Alice");
            eq("styled component remains intact after rank change", packets.tab(bob.id, alice.id),
                    RankGroup.single(Rank.MODERATOR).prefix().append(alice.listName));
            ChatRenderer legacyStyle = (source, ignoredName, body, viewer) -> Component.text("[world] Alice: ").append(body);
            AsyncChatEvent legacy = event(alice, legacyStyle);
            service.onChat(legacy);
            eq("renderer which ignores the supplied display name still gets a rank", render(legacy, alice),
                    badge(Rank.MODERATOR) + "[world] Alice: hello");
            AsyncChatEvent cancelled = event(alice, renderer);
            cancelled.setCancelled(true);
            service.onChat(cancelled);
            check("previous moderation/rules cancellation is preserved", cancelled.isCancelled() && cancelled.renderer() == renderer);
            EventHandler handler = RankDisplayService.class.getMethod("onChat", AsyncChatEvent.class).getAnnotation(EventHandler.class);
            check("chat handler runs after normal moderation and skips cancelled messages",
                    handler != null && handler.priority() == EventPriority.HIGHEST && handler.ignoreCancelled());
            clock.addAndGet(2_000L);
            AsyncChatEvent expired = event(alice, renderer);
            service.onChat(expired);
            eq("chat expiry immediately returns to Player", render(expired, alice), badge(Rank.PLAYER) + "<Alice> hello");
            service.tick();
            eq("periodic refresh also expires Tab", plain(packets.tab(bob.id, alice.id)), badge(Rank.PLAYER) + "Sir Alice");
            check("rank changes do not grant op or permissions", alice.permissionMutations == 0 && !alice.player.isOp());
            store.set(alice.id, Rank.CONTRIBUTOR, RankStore.PERMANENT);
            store.set(alice.id, Rank.MODERATOR, RankStore.PERMANENT);
            store.set(alice.id, Rank.OG, RankStore.PERMANENT);
            service.rankChanged(alice.id);
            assertShown(service, packets, renderer, alice, bob, Rank.CONTRIBUTOR);
            clock.addAndGet(2_999L); service.tick();
            assertShown(service, packets, renderer, alice, bob, Rank.CONTRIBUTOR);
            clock.incrementAndGet(); service.tick();
            assertShown(service, packets, renderer, alice, bob, Rank.MODERATOR);
            clock.addAndGet(3_000L); service.tick();
            assertShown(service, packets, renderer, alice, bob, Rank.OG);
            clock.addAndGet(3_000L); service.tick();
            assertShown(service, packets, renderer, alice, bob, Rank.CONTRIBUTOR);
            store.remove(alice.id, "MODERATOR"); service.rankChanged(alice.id);
            assertShown(service, packets, renderer, alice, bob, Rank.CONTRIBUTOR);
            clock.addAndGet(3_000L); service.tick();
            assertShown(service, packets, renderer, alice, bob, Rank.OG);
            store.remove(alice.id, "OG"); service.rankChanged(alice.id);
            assertShown(service, packets, renderer, alice, bob, Rank.CONTRIBUTOR);

            Component rich = RankGroup.single(Rank.CONTRIBUTOR).prefix();
            List<Component> pieces = new ArrayList<>(); collect(rich, pieces);
            check("rank badge has a true multicolor gradient", pieces.stream().filter(part -> part.color() != null)
                    .map(part -> part.color().value()).distinct().count() >= 3);
            check("rank label is bold", pieces.stream().filter(part -> part.decoration(TextDecoration.BOLD) == TextDecoration.State.TRUE).count()
                    == Rank.CONTRIBUTOR.displayName().codePointCount(0, Rank.CONTRIBUTOR.displayName().length()));
            check("badge does not impose color or bold on appended names", rich.color() == null
                    && rich.decoration(TextDecoration.BOLD) != TextDecoration.State.TRUE);
            Set<List<Integer>> palettes = new HashSet<>();
            for (Rank rank : Rank.values()) {
                List<Component> parts = new ArrayList<>(); collect(RankGroup.single(rank).prefix(), parts);
                List<Integer> colors = parts.stream().filter(part -> part.color() != null)
                        .map(part -> part.color().value()).distinct().toList();
                check("each built-in rank has a multicolor badge: " + rank.name(), colors.size() >= 3);
                palettes.add(colors);
            }
            eq("built-in ranks have distinct color palettes", palettes.size(), Rank.values().length);
            Rank custom = new Rank("VIP", "<red>VIP 😀");
            eq("custom labels are literal text, including Unicode and MiniMessage-like characters",
                    plain(RankGroup.single(custom).prefix()), badge(custom));
            List<Component> customParts = new ArrayList<>(); collect(RankGroup.single(custom).prefix(), customParts);
            List<Component> renamedParts = new ArrayList<>(); collect(RankGroup.single(new Rank("VIP", "VIP Plus")).prefix(), renamedParts);
            eq("custom rank keeps its palette after a label rename", customParts.stream().filter(c -> c.color() != null).findFirst().orElseThrow().color(),
                    renamedParts.stream().filter(c -> c.color() != null).findFirst().orElseThrow().color());

            service.shutdown();
            eq("shutdown restores custom styled tab base", packets.tab(bob.id, alice.id), alice.listName);
            check("shutdown restores normal vanilla tab for default names", packets.tab(alice.id, bob.id) == null);
            check("no server tab/display names were changed", alice.displayNameWrites == 0 && alice.tabNameWrites == 0);
            AsyncChatEvent afterShutdown = event(alice, renderer);
            service.onChat(afterShutdown);
            check("chat rendering is not modified after disable", afterShutdown.renderer() == renderer);
            System.out.println("Real Paper/Adventure rank display: " + passed + " passed.");
        } finally {
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
    }
    private static void assertShown(RankDisplayService service, FakePackets packets, ChatRenderer renderer,
            State target, State viewer, Rank rank) {
        Map<RankGroup, Set<String>> teams = packets.teams.get(viewer.id);
        check("real API head has exactly one rank", teams.values().stream().filter(names -> names.contains(target.name)).count() == 1
                && teams.get(RankGroup.single(rank)).contains(target.name));
        eq("real Adventure Tab has one matching badge", plain(packets.tab(viewer.id, target.id)), badge(rank) + "Sir Alice");
        AsyncChatEvent chat = event(target, renderer); service.onChat(chat);
        eq("real Adventure chat has the same badge", render(chat, target), badge(rank) + "<Alice> hello");
    }
    private static void collect(Component component, List<Component> out) {
        out.add(component);
        for (Component child : component.children()) collect(child, out);
    }
    private static String badge(Rank rank) {
        String star = rank.name().equals("PLAYER") ? "✧" : "✦";
        return star + " [" + rank.displayName() + "] " + star + " ";
    }
    private static AsyncChatEvent event(State player, ChatRenderer renderer) {
        Component message = Component.text("hello");
        return new AsyncChatEvent(true, player.player, Set.of(), renderer, message, message,
                SignedMessage.system("hello", message));
    }
    private static String render(AsyncChatEvent event, State source) {
        return plain(event.renderer().render(source.player, Component.text(source.name), event.message(), source.player));
    }
    private static String plain(Component component) { return PLAIN.serialize(component); }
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
    private static final class State implements InvocationHandler {
        final UUID id = UUID.randomUUID();
        final String name;
        final Player player;
        Component listName;
        int displayNameWrites, tabNameWrites, permissionMutations;
        State(String name) {
            this.name = name; listName = Component.text(name);
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> name;
                case "isOnline", "canSee" -> true;
                case "playerListName" -> {
                    if (args == null || args.length == 0) yield listName;
                    tabNameWrites++; yield null;
                }
                case "displayName" -> {
                    if (args == null || args.length == 0) yield Component.text(name);
                    displayNameWrites++; yield null;
                }
                case "setOp", "addAttachment", "removeAttachment", "recalculatePermissions" -> { permissionMutations++; yield defaultValue(method.getReturnType()); }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
    }
    private static final class FakePackets implements RankPackets {
        final Map<UUID, Map<UUID, Component>> tabs = new HashMap<>();
        final Map<UUID, Map<RankGroup, Set<String>>> teams = new HashMap<>();
        Component tab(UUID viewer, UUID target) { return tabs.getOrDefault(viewer, Map.of()).get(target); }
        Map<RankGroup, Set<String>> teams(Player viewer) { return teams.computeIfAbsent(viewer.getUniqueId(), id -> new HashMap<>()); }
        public void createTeam(Player viewer, RankGroup rank, Collection<String> entries) {
            for (Set<String> names : teams(viewer).values()) names.removeAll(entries);
            teams(viewer).put(rank, new HashSet<>(entries));
        }
        public void removeTeam(Player viewer, RankGroup rank) { teams(viewer).remove(rank); }
        public void addEntry(Player viewer, RankGroup rank, String entry) {
            for (Set<String> names : teams(viewer).values()) names.remove(entry);
            teams(viewer).get(rank).add(entry);
        }
        public void removeEntry(Player viewer, RankGroup rank, String entry) { teams(viewer).get(rank).remove(entry); }
        public void tabName(Player viewer, UUID target, Component name) {
            tabs.computeIfAbsent(viewer.getUniqueId(), id -> new HashMap<>()).put(target, name);
        }
    }
}
