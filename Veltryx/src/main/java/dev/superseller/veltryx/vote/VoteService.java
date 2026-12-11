package dev.superseller.veltryx.vote;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.countdown.CountdownService;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/** In-memory, server-wide votes and per-viewer bossbars. */
public final class VoteService implements Listener {
    public static final int MAX_ACTIVE = 8, MAX_OPTIONS = 8, MAX_QUESTION = 48, MAX_OPTION = 20;
    private static final long SECOND = 1_000_000_000L;
    private static final String MARKER = "dev.superseller.veltryx:vote:v1";
    private static final Logger LOG = Logger.getLogger(VoteService.class.getName());

    public enum CreateStatus { CREATED, DUPLICATE, FULL, UNAVAILABLE, INVALID }
    public enum CastStatus { RECORDED, CHANGED, ALREADY, NOT_FOUND, INVALID_OPTION, UNAVAILABLE }
    public record Creation(CreateStatus status, long id) { }
    public record Option(String name, int count) { }
    /** remainingSeconds is zero for a vote with no deadline. */
    public record Snapshot(long id, String question, List<Option> options, int total,
                           long remainingSeconds, float progress) { }

    private static final class Vote {
        final long id, started, duration;
        final String question;
        final List<String> options;
        final Map<UUID, Integer> ballots = new HashMap<>();
        Vote(long id, String question, List<String> options, long started, long duration) {
            this.id = id; this.question = question; this.options = List.copyOf(options);
            this.started = started; this.duration = duration;
        }
    }
    private static final class Viewer {
        final Player player;
        final UUID id;
        final Map<Long, BossBar> bars = new HashMap<>();
        final AtomicBoolean queued = new AtomicBoolean();
        volatile boolean retired, swept, hasBars;
        Viewer(Player player) { this.player = player; this.id = player.getUniqueId(); }
    }

    private final Object lock = new Object();
    private final Map<Long, Vote> votes = new LinkedHashMap<>();
    private final Map<UUID, Viewer> viewers = new ConcurrentHashMap<>();
    private final Messages messages;
    private final LongSupplier clock;
    private long lastId;
    private boolean started;
    private volatile boolean closed;
    private PlatformScheduler.Cancellable ticker;

    public VoteService(Messages messages) { this(messages, System::nanoTime); }
    public VoteService(Messages messages, LongSupplier clock) {
        this.messages = java.util.Objects.requireNonNull(messages, "messages");
        this.clock = java.util.Objects.requireNonNull(clock, "clock");
    }

    /** Start after listener registration; include players already online. */
    public void start() {
        synchronized (lock) {
            if (started || closed) return;
            ticker = PlatformScheduler.tryRunTimerCancellable(this::tick, 20L);
            if (ticker == null) LOG.severe("Votes are unavailable: could not start their update timer.");
            else started = true;
        }
        for (Player player : Bukkit.getOnlinePlayers()) attach(player);
    }

    /** A duration of zero means manual close; otherwise seconds are bounded. */
    public Creation create(String question, List<String> options, long seconds) {
        if (!validText(question, MAX_QUESTION) || options == null || options.size() < 2
                || options.size() > MAX_OPTIONS || seconds < 0
                || seconds > dev.superseller.veltryx.countdown.CountdownDuration.MAX_SECONDS) {
            return new Creation(CreateStatus.INVALID, 0);
        }
        List<String> clean = new ArrayList<>();
        Set<String> distinct = new HashSet<>();
        for (String option : options) {
            if (!validText(option, MAX_OPTION)) return new Creation(CreateStatus.INVALID, 0);
            String value = option.trim();
            if (!distinct.add(value.toLowerCase(Locale.ROOT))) return new Creation(CreateStatus.INVALID, 0);
            clean.add(value);
        }
        String title = question.trim();
        long now = clock.getAsLong();
        List<Snapshot> finished;
        Creation result;
        synchronized (lock) {
            if (closed || !started) return new Creation(CreateStatus.UNAVAILABLE, 0);
            finished = expireLocked(now);
            if (votes.values().stream().anyMatch(vote -> vote.question.equalsIgnoreCase(title)))
                result = new Creation(CreateStatus.DUPLICATE, 0);
            else if (votes.size() >= MAX_ACTIVE) result = new Creation(CreateStatus.FULL, 0);
            else {
                do { lastId = lastId == Long.MAX_VALUE ? 1L : lastId + 1L; }
                while (votes.containsKey(lastId));
                votes.put(lastId, new Vote(lastId, title, clean, now, seconds * SECOND));
                result = new Creation(CreateStatus.CREATED, lastId);
            }
        }
        announceFinished(finished);
        if (result.status() == CreateStatus.CREATED || !finished.isEmpty()) refreshAll();
        return result;
    }

    public CastStatus cast(UUID player, String query, String selection) {
        java.util.Objects.requireNonNull(player, "player");
        List<Snapshot> finished;
        CastStatus result;
        synchronized (lock) {
            if (closed || !started) return CastStatus.UNAVAILABLE;
            finished = expireLocked(clock.getAsLong());
            Vote vote = findLocked(query);
            if (vote == null) result = CastStatus.NOT_FOUND;
            else {
                int index = optionIndex(vote, selection);
                if (index < 0) result = CastStatus.INVALID_OPTION;
                else {
                    Integer previous = vote.ballots.put(player, index);
                    result = previous == null ? CastStatus.RECORDED
                            : previous == index ? CastStatus.ALREADY : CastStatus.CHANGED;
                }
            }
        }
        announceFinished(finished);
        if (result == CastStatus.RECORDED || result == CastStatus.CHANGED || !finished.isEmpty()) refreshAll();
        return result;
    }

    /** Stop one vote and announce its final counts. A timed-out vote closes only once. */
    public boolean close(String query) {
        List<Snapshot> finished;
        boolean found;
        synchronized (lock) {
            long now = clock.getAsLong();
            finished = expireLocked(now);
            Vote vote = findLocked(query);
            found = vote != null;
            if (found) {
                votes.remove(vote.id);
                finished.add(snapshot(vote, now));
            }
        }
        announceFinished(finished);
        if (found || !finished.isEmpty()) refreshAll();
        return found;
    }

    public List<Snapshot> list() {
        List<Snapshot> finished, active = new ArrayList<>();
        synchronized (lock) {
            long now = clock.getAsLong();
            finished = expireLocked(now);
            for (Vote vote : votes.values()) active.add(snapshot(vote, now));
        }
        announceFinished(finished);
        if (!finished.isEmpty()) refreshAll();
        return List.copyOf(active);
    }

    public Snapshot get(String query) {
        List<Snapshot> active = list();
        for (Snapshot snapshot : active) if (Long.toString(snapshot.id()).equals(query)) return snapshot;
        for (Snapshot snapshot : active) if (snapshot.question().equalsIgnoreCase(query)) return snapshot;
        return null;
    }

    /** The global timer only touches shared vote data, not live players. */
    public void tick() {
        if (closed) return;
        boolean active = !list().isEmpty();
        for (Viewer viewer : viewers.values()) if (active || viewer.hasBars || !viewer.swept) request(viewer);
    }

    private static boolean validText(String text, int limit) {
        return text != null && !text.isBlank() && text.trim().length() <= limit
                && text.codePoints().noneMatch(Character::isISOControl);
    }
    private Vote findLocked(String query) {
        if (query == null) return null;
        for (Vote vote : votes.values()) if (Long.toString(vote.id).equals(query)) return vote;
        for (Vote vote : votes.values()) if (vote.question.equalsIgnoreCase(query)) return vote;
        return null;
    }
    private static int optionIndex(Vote vote, String selection) {
        if (selection == null) return -1;
        for (int i = 0; i < vote.options.size(); i++) {
            if (vote.options.get(i).equalsIgnoreCase(selection)) return i;
        }
        try {
            int index = Integer.parseInt(selection) - 1;
            return index >= 0 && index < vote.options.size() ? index : -1;
        } catch (NumberFormatException ex) { return -1; }
    }
    /** Called only with lock held. */
    private List<Snapshot> expireLocked(long now) {
        List<Snapshot> finished = new ArrayList<>();
        for (Iterator<Vote> it = votes.values().iterator(); it.hasNext();) {
            Vote vote = it.next();
            if (vote.duration > 0 && Math.max(0L, now - vote.started) >= vote.duration) {
                finished.add(snapshot(vote, now));
                it.remove();
            }
        }
        return finished;
    }
    /** Called only while holding lock. */
    private static Snapshot snapshot(Vote vote, long now) {
        int[] counts = new int[vote.options.size()];
        for (int index : vote.ballots.values()) counts[index]++;
        List<Option> options = new ArrayList<>();
        for (int i = 0; i < counts.length; i++) options.add(new Option(vote.options.get(i), counts[i]));
        if (vote.duration == 0) return new Snapshot(vote.id, vote.question, List.copyOf(options), vote.ballots.size(), 0, 1f);
        long remaining = Math.max(0, vote.duration - Math.max(0L, now - vote.started));
        return new Snapshot(vote.id, vote.question, List.copyOf(options), vote.ballots.size(),
                (remaining + SECOND - 1) / SECOND, (float) ((double) remaining / vote.duration));
    }
    public static String results(Snapshot snapshot) {
        List<String> options = new ArrayList<>();
        for (Option option : snapshot.options()) options.add(option.name() + ": " + option.count());
        return String.join("  |  ", options);
    }
    private void announceFinished(List<Snapshot> finished) {
        for (Snapshot vote : finished) {
            Map<String, String> values = Map.of("id", Long.toString(vote.id()), "question", vote.question(),
                    "results", results(vote), "total", Integer.toString(vote.total()));
            for (Viewer viewer : viewers.values()) {
                PlatformScheduler.runForPlayer(viewer.player, () -> {
                    if (!closed && !viewer.retired && viewers.get(viewer.id) == viewer) {
                        messages.send(viewer.player, "vote.finished", values);
                    }
                });
            }
        }
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) { attach(event.getPlayer()); }
    @EventHandler public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        Viewer viewer = viewers.get(player.getUniqueId());
        if (viewer != null && viewer.player == player && viewers.remove(viewer.id, viewer)) retire(viewer, true);
    }
    private void attach(Player player) {
        if (player == null || closed) return;
        Viewer viewer = viewers.compute(player.getUniqueId(), (id, old) -> {
            if (old != null && old.player == player && !old.retired) return old;
            if (old != null) retire(old, false);
            return new Viewer(player);
        });
        if (closed) { if (viewers.remove(viewer.id, viewer)) retire(viewer, false); return; }
        request(viewer);
    }
    private void refreshAll() { if (!closed) for (Viewer viewer : viewers.values()) request(viewer); }
    private void request(Viewer viewer) {
        // A burst of ballots needs only one pending redraw per player; render
        // reads the latest snapshot on that player's own region.
        if (closed || viewer.retired || !viewer.queued.compareAndSet(false, true)) return;
        boolean accepted = false;
        try {
            accepted = PlatformScheduler.tryRunForPlayer(viewer.player, () -> {
                viewer.queued.set(false);
                render(viewer);
            }, () -> viewer.queued.set(false));
        } finally {
            if (!accepted) viewer.queued.set(false);
        }
    }
    /** Called on the viewer's owning thread. */
    private void render(Viewer viewer) {
        synchronized (viewer) {
            if (closed || viewer.retired || viewers.get(viewer.id) != viewer || !viewer.player.isOnline()) return;
            try {
                if (!viewer.swept) {
                    List<BossBar> stale = new ArrayList<>();
                    for (BossBar bar : viewer.player.activeBossBars()) if (MARKER.equals(bar.name().insertion())) stale.add(bar);
                    for (BossBar bar : stale) viewer.player.hideBossBar(bar);
                    viewer.swept = true;
                }
                List<Snapshot> active = list();
                Set<Long> live = new HashSet<>();
                for (Snapshot vote : active) live.add(vote.id());
                for (Iterator<Map.Entry<Long, BossBar>> it = viewer.bars.entrySet().iterator(); it.hasNext();) {
                    Map.Entry<Long, BossBar> entry = it.next();
                    if (!live.contains(entry.getKey())) { viewer.player.hideBossBar(entry.getValue()); it.remove(); }
                }
                for (Snapshot vote : active) {
                    Component name = barName(vote);
                    BossBar bar = viewer.bars.get(vote.id());
                    if (bar == null) {
                        bar = BossBar.bossBar(name, vote.progress(), BossBar.Color.BLUE, BossBar.Overlay.PROGRESS);
                        viewer.player.showBossBar(bar);
                        viewer.bars.put(vote.id(), bar);
                    } else { bar.name(name); bar.progress(vote.progress()); }
                }
            } catch (RuntimeException ex) {
                LOG.log(Level.WARNING, "Could not update a vote bossbar for " + viewer.id, ex);
            } finally { viewer.hasBars = !viewer.bars.isEmpty(); }
        }
    }
    private static Component barName(Snapshot vote) {
        String time = vote.remainingSeconds() > 0 ? " | " + CountdownService.formatTime(vote.remainingSeconds()) : "";
        return Component.text("Vote #" + vote.id() + ": " + vote.question() + " | " + results(vote) + time)
                .insertion(MARKER);
    }
    private static boolean retire(Viewer viewer, boolean hide) {
        synchronized (viewer) {
            viewer.retired = true;
            boolean hadBars = !viewer.bars.isEmpty();
            if (hide) for (BossBar bar : viewer.bars.values()) {
                try { viewer.player.hideBossBar(bar); }
                catch (RuntimeException ex) { LOG.log(Level.WARNING, "Could not remove vote bossbar", ex); }
            }
            viewer.bars.clear(); viewer.hasBars = false;
            return hadBars;
        }
    }
    /** Votes are intentionally not persisted. Remove only our own bars. */
    public void shutdown() {
        synchronized (lock) { if (closed) return; closed = true; votes.clear(); }
        if (ticker != null) ticker.cancel();
        boolean deferred = false;
        for (Viewer viewer : viewers.values()) {
            boolean owned;
            try { owned = Bukkit.isOwnedByCurrentRegion(viewer.player); }
            catch (RuntimeException ex) { owned = false; }
            if (retire(viewer, owned) && !owned) deferred = true;
        }
        viewers.clear();
        if (deferred) LOG.warning("Some vote bars await plugin re-enable or player reconnect after Folia unload.");
    }
}
