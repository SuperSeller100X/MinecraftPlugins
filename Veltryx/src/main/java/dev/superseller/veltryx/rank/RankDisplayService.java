package dev.superseller.veltryx.rank;

import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerHideEntityEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerShowEntityEvent;

/** Rank labels in chat, above heads and in Tab, independently of stats boards. */
public final class RankDisplayService implements Listener {
    private final RankStore ranks;
    private final RankPackets packets;
    private final BiConsumer<Player, Runnable> onPlayer;
    private final Logger logger;
    private final Map<UUID, Target> targets = new ConcurrentHashMap<>();
    private final Map<UUID, Viewer> viewers = new ConcurrentHashMap<>();
    private final AtomicBoolean packetFailureLogged = new AtomicBoolean();
    private volatile boolean active = true;
    private PlatformScheduler.Cancellable timer;

    public RankDisplayService(RankStore ranks, Logger logger) {
        this(ranks, createPackets(logger), PlatformScheduler::runForPlayer, logger);
    }

    RankDisplayService(RankStore ranks, RankPackets packets,
            BiConsumer<Player, Runnable> onPlayer, Logger logger) {
        this.ranks = ranks;
        this.packets = packets;
        this.onPlayer = onPlayer;
        this.logger = logger;
    }

    private static RankPackets createPackets(Logger logger) {
        try {
            return new MinecraftRankPackets();
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            logger.log(Level.SEVERE, "Rank name tags and Tab labels could not be initialized on this server; "
                    + "chat ranks still work. Veltryx requires a compatible Paper/Purpur/Folia 26.3 runtime.", ex);
            return null;
        }
    }

    /** Start after listener registration, including players already online on enable. */
    public void start() {
        if (packets == null || !active) return;
        timer = PlatformScheduler.tryRunTimerCancellable(this::tick, 20L);
        if (timer == null) logger.severe("Could not start the rank display refresh timer; timed labels may not update.");
        for (Player player : Bukkit.getOnlinePlayers()) schedule(player, () -> registerPlayer(player));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (packets != null) schedule(player, () -> registerPlayer(player));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        Viewer viewer = viewers.get(id);
        if (viewer == null || viewer.player != player) return;
        synchronized (viewer) {
            if (!viewers.remove(id, viewer)) return;
            targets.computeIfPresent(id, (key, target) -> target.player == player ? null : target);
        }
        // The disconnected client discards its own teams; other clients must forget this entry.
        refreshViewers();
    }

    /** A fresh player-info packet can replace a previously sent Tab display name. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onClientLoaded(PlayerClientLoadedWorldEvent event) {
        if (packets == null || !active) return;
        UUID targetId = event.getPlayer().getUniqueId();
        for (Viewer viewer : viewers.values()) {
            schedule(viewer.player, () -> {
                synchronized (viewer) {
                    if (!isCurrent(viewer)) return;
                    if (viewer.id.equals(targetId)) viewer.tabs.clear();
                    else viewer.tabs.remove(targetId);
                }
                reconcile(viewer);
            });
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onHide(PlayerHideEntityEvent event) {
        if (event.getEntity() instanceof Player) refreshViewer(event.getPlayer(), null);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onShow(PlayerShowEntityEvent event) {
        if (event.getEntity() instanceof Player target) refreshViewer(event.getPlayer(), target.getUniqueId());
    }

    /** Preserve existing chat renderers and cancellation (including mutes, slowchat and the rules gate). */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent event) {
        if (!active || event.isCancelled()) return;
        List<RankStore.View> views = ranks.views(event.getPlayer().getUniqueId());
        if (views == null) return;
        Component prefix = RankGroup.fromViews(views).prefix();
        ChatRenderer previous = event.renderer();
        // Prefix the rendered message rather than changing displayName: legacy
        // format renderers may ignore the supplied sourceDisplayName entirely.
        event.renderer((source, displayName, message, viewer) ->
                prefix.append(previous.render(source, displayName, message, viewer)));
    }

    /** Called only after an assignment has actually been persisted. */
    public void rankChanged(UUID id) {
        Viewer state = viewers.get(id);
        if (state != null) schedule(state.player, () -> updateTarget(state));
    }

    /** Reconcile updated rank definitions on each player's own thread. */
    public void refreshDefinitions() { tick(); }

    /** Refresh snapshots on their owners' threads; expiry is checked at least once a second. */
    void tick() {
        if (!active) return;
        for (Viewer viewer : viewers.values()) {
            schedule(viewer.player, () -> {
                updateTarget(viewer);
                reconcile(viewer); // also catches visibility changes and retryable packet failures
            });
        }
    }

    private void registerPlayer(Player player) {
        if (!active || !player.isOnline()) return;
        UUID id = player.getUniqueId();
        Viewer viewer = viewers.get(id);
        if (viewer == null || viewer.player != player) {
            viewer = new Viewer(id, player);
            viewers.put(id, viewer);
        }
        updateTarget(viewer);
        // Even if no rank changed, this is a new viewer needing a full snapshot.
        refreshViewers();
    }

    private void updateTarget(Viewer viewer) {
        boolean changed;
        synchronized (viewer) {
            if (!isCurrent(viewer) || !viewer.player.isOnline()) return;
            List<RankStore.View> views = ranks.views(viewer.id);
            Component listName = viewer.player.playerListName();
            String name = viewer.player.getName();
            if (listName == null) listName = Component.text(name);
            Target next = new Target(viewer.id, name, viewer.player, views == null ? null : RankGroup.fromViews(views), listName);
            Target old = targets.put(viewer.id, next);
            changed = !next.equals(old);
        }
        if (changed) refreshViewers();
    }

    private void refreshViewers() {
        if (!active) return;
        for (Viewer viewer : viewers.values()) schedule(viewer.player, () -> reconcile(viewer));
    }

    private void refreshViewer(Player player, UUID resetTab) {
        Viewer viewer = viewers.get(player.getUniqueId());
        if (viewer == null || viewer.player != player) return;
        schedule(player, () -> {
            synchronized (viewer) {
                if (!isCurrent(viewer)) return;
                if (resetTab != null) viewer.tabs.remove(resetTab);
            }
            reconcile(viewer);
        });
    }

    private boolean isCurrent(Viewer viewer) {
        return active && viewers.get(viewer.id) == viewer;
    }

    private void schedule(Player player, Runnable task) {
        if (!active || packets == null) return;
        try {
            onPlayer.accept(player, task);
        } catch (RuntimeException ex) {
            if (packetFailureLogged.compareAndSet(false, true)) {
                logger.log(Level.WARNING, "Could not schedule a rank display refresh", ex);
            }
        }
    }

    /** All regular reconciliation for a viewer runs on that viewer's entity scheduler. */
    private void reconcile(Viewer viewer) {
        synchronized (viewer) {
            if (!isCurrent(viewer)) return;
            try {
                List<Rank> definitions = ranks.definitions();
                Set<Rank> configured = new HashSet<>(definitions);
                Set<RankGroup> defined = new HashSet<>();
                for (Rank rank : definitions) defined.add(RankGroup.single(rank));
                // A player can only be on one client team; make one team for
                // each active combination, not one team per assigned rank.
                for (Target target : targets.values()) {
                    if (target.group != null && configured.containsAll(target.group.ranks())) defined.add(target.group);
                }
                Map<UUID, Target> desired = new HashMap<>();
                for (Target target : targets.values()) {
                    if (target.group != null && defined.contains(target.group)
                            && viewer.player.canSee((Entity) target.player)) desired.put(target.id, target);
                }
                for (RankGroup old : new ArrayList<>(viewer.created)) {
                    if (!defined.contains(old)) {
                        packets.removeTeam(viewer.player, old);
                        viewer.created.remove(old);
                        viewer.members.entrySet().removeIf(entry -> entry.getValue().group.equals(old));
                    }
                }
                for (RankGroup group : defined) {
                    if (viewer.created.contains(group)) continue;
                    List<String> entries = new ArrayList<>();
                    for (Target target : desired.values()) if (group.equals(target.group)) entries.add(target.name);
                    packets.createTeam(viewer.player, group, entries);
                    viewer.created.add(group);
                    for (Target target : desired.values()) {
                        if (group.equals(target.group)) viewer.members.put(target.id, new Member(target.name, group));
                    }
                }
                for (var old : new ArrayList<>(viewer.members.entrySet())) {
                    Target target = desired.get(old.getKey());
                    Member expected = target == null ? null : new Member(target.name, target.group);
                    if (!old.getValue().equals(expected)) {
                        // A new team automatically moves an entry; do not send a
                        // stale removal after another plugin changes membership.
                        if (target == null || !old.getValue().name.equals(target.name)) {
                            packets.removeEntry(viewer.player, old.getValue().group, old.getValue().name);
                        }
                        viewer.members.remove(old.getKey());
                    }
                }
                for (Target target : desired.values()) {
                    if (!viewer.members.containsKey(target.id)) {
                        packets.addEntry(viewer.player, target.group, target.name);
                        viewer.members.put(target.id, new Member(target.name, target.group));
                    }
                }
                // A hidden or disconnected player is removed from Tab by the server.
                // If rank data is unavailable (or a catalog was reloaded), restore
                // any still-visible player's original Tab name instead of losing it.
                for (var entry : new ArrayList<>(viewer.tabs.entrySet())) {
                    if (desired.containsKey(entry.getKey())) continue;
                    Target target = targets.get(entry.getKey());
                    if (target != null && viewer.player.canSee((Entity) target.player)) {
                        Component original = target.listName.equals(Component.text(target.name)) ? null : target.listName;
                        packets.tabName(viewer.player, entry.getKey(), original);
                    }
                    viewer.tabs.remove(entry.getKey());
                }
                for (Target target : desired.values()) {
                    Tab tab = new Tab(target.name, target.group, target.listName);
                    if (!tab.equals(viewer.tabs.get(target.id))) {
                        packets.tabName(viewer.player, target.id, target.group.prefix().append(target.listName));
                        viewer.tabs.put(target.id, tab);
                    }
                }
            } catch (RuntimeException ex) {
                if (packetFailureLogged.compareAndSet(false, true)) {
                    logger.log(Level.SEVERE, "Could not update rank name tags/Tab; check server compatibility", ex);
                }
            }
        }
    }

    /**
     * Restore client-only changes without scheduling new plugin tasks during
     * disable. Network connection sends are thread-safe; no live player state
     * or world state is mutated here, including on Folia.
     */
    public void shutdown() {
        active = false;
        if (timer != null) timer.cancel();
        if (packets != null) {
            for (Viewer viewer : viewers.values()) {
                synchronized (viewer) {
                    for (var entry : viewer.tabs.entrySet()) {
                        Tab tab = entry.getValue();
                        // null means the original/default team-formatted Tab name.
                        Component original = tab.listName.equals(Component.text(tab.name)) ? null : tab.listName;
                        try { packets.tabName(viewer.player, entry.getKey(), original); }
                        catch (RuntimeException ignored) { /* disconnect during shutdown */ }
                    }
                    for (RankGroup group : viewer.created) {
                        try { packets.removeTeam(viewer.player, group); }
                        catch (RuntimeException ignored) { /* disconnect during shutdown */ }
                    }
                    viewer.tabs.clear(); viewer.members.clear(); viewer.created.clear();
                }
            }
        }
        viewers.clear();
        targets.clear();
    }

    private record Target(UUID id, String name, Player player, RankGroup group, Component listName) { }
    private record Member(String name, RankGroup group) { }
    private record Tab(String name, RankGroup group, Component listName) { }
    private static final class Viewer {
        final UUID id;
        final Player player;
        final Set<RankGroup> created = new HashSet<>();
        final Map<UUID, Member> members = new HashMap<>();
        final Map<UUID, Tab> tabs = new HashMap<>();
        Viewer(UUID id, Player player) { this.id = id; this.player = player; }
    }
}
