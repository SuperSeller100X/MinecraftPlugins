package dev.superseller.veltryx.countdown;

import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;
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

/** Server-wide countdowns with an independently owned bossbar for each viewer. */
public final class CountdownService implements Listener {
    public static final int MAX_ACTIVE = 8;
    public static final int MAX_TITLE_LENGTH = 100;
    public static final long FULL = 0L, UNAVAILABLE = -1L;
    private static final long NANOS_PER_SECOND = 1_000_000_000L;
    // Invisible component metadata lets a newly enabled instance remove our own
    // bars after a hot unload; it never identifies other plugins' bossbars.
    private static final String MARKER = "dev.superseller.veltryx:countdown:v1";
    private static final Logger LOG = Logger.getLogger(CountdownService.class.getName());

    private record Countdown(long id, String title, BossBar.Color color, long started, long duration, String command) { }
    public record Snapshot(long id, String title, BossBar.Color color, long remainingSeconds, float progress) { }
    private static final class Viewer {
        final Player player;
        final UUID id;
        final Map<Long, BossBar> bars = new HashMap<>();
        volatile boolean retired, swept, hasBars;
        Viewer(Player player) { this.player = player; this.id = player.getUniqueId(); }
    }

    private final Object lock = new Object();
    private final Map<Long, Countdown> countdowns = new LinkedHashMap<>();
    private final Map<UUID, Viewer> viewers = new ConcurrentHashMap<>();
    private final LongSupplier nanoClock;
    private final java.util.function.Consumer<String> dispatch;
    private long lastId;
    private boolean started;
    private volatile boolean closed;
    private PlatformScheduler.Cancellable ticker;

    public CountdownService() { this(System::nanoTime); }

    /** Clock injection permits deterministic elapsed-time tests. */
    public CountdownService(LongSupplier nanoClock) {
        this(nanoClock, command -> PlatformScheduler.runGlobal(() -> {
            try {
                if (!Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command)) {
                    LOG.warning("Countdown command was not handled: " + command);
                }
            } catch (RuntimeException ex) {
                LOG.log(Level.SEVERE, "Countdown command failed: " + command, ex);
            }
        }));
    }

    /** Injectable dispatch is useful for testing exactly-once expiration. */
    public CountdownService(LongSupplier nanoClock, java.util.function.Consumer<String> dispatch) {
        this.nanoClock = java.util.Objects.requireNonNull(nanoClock, "nanoClock");
        this.dispatch = java.util.Objects.requireNonNull(dispatch, "dispatch");
    }

    /** Start after registering the join/quit listener. Existing players are included. */
    public void start() {
        synchronized (lock) {
            if (started || closed) return;
            ticker = PlatformScheduler.tryRunTimerCancellable(this::tick, 20L);
            if (ticker == null) LOG.severe("Countdowns are unavailable: could not start the update timer.");
            else started = true;
        }
        // Even if the timer failed, sweep stale marked bars for online players.
        for (Player player : Bukkit.getOnlinePlayers()) attach(player);
    }

    /** Returns a positive ID, FULL when at capacity, or UNAVAILABLE without a running timer. */
    public long create(long seconds, String title, BossBar.Color color) {
        return create(seconds, title, color, null);
    }

    /** The optional command executes as console only on natural expiration. */
    public long create(long seconds, String title, BossBar.Color color, String command) {
        if (seconds <= 0 || seconds > CountdownDuration.MAX_SECONDS || title == null
                || title.isBlank() || title.length() > MAX_TITLE_LENGTH
                || title.codePoints().anyMatch(Character::isISOControl) || color == null
                || (command != null && (command.isBlank() || command.length() > 512
                    || command.codePoints().anyMatch(Character::isISOControl)))) {
            throw new IllegalArgumentException("Invalid countdown");
        }
        if (command != null) {
            command = command.trim();
            if (command.startsWith("/")) command = command.substring(1).trim();
            if (command.isEmpty() || command.startsWith("/")) throw new IllegalArgumentException("Invalid command");
        }
        long now = nanoClock.getAsLong(), id;
        List<String> finished;
        synchronized (lock) {
            if (closed || !started) return UNAVAILABLE;
            finished = removeExpired(now);
            if (countdowns.size() >= MAX_ACTIVE) id = FULL;
            else {
                do { lastId = lastId == Long.MAX_VALUE ? 1L : lastId + 1L; }
                while (countdowns.containsKey(lastId));
                id = lastId;
                countdowns.put(id, new Countdown(id, title.trim(), color, now, seconds * NANOS_PER_SECOND, command));
            }
        }
        dispatchFinished(finished);
        refreshAll();
        return id;
    }

    /** Remove one live countdown; an expired ID is not reported as stopped. */
    public boolean stop(long id) {
        boolean removed;
        List<String> finished;
        synchronized (lock) {
            finished = removeExpired(nanoClock.getAsLong());
            removed = countdowns.remove(id) != null;
        }
        dispatchFinished(finished);
        refreshAll();
        return removed;
    }

    /** Remove every live countdown and return the number removed. */
    public int stopAll() {
        int count;
        List<String> finished;
        synchronized (lock) {
            finished = removeExpired(nanoClock.getAsLong());
            count = countdowns.size();
            countdowns.clear();
        }
        dispatchFinished(finished);
        refreshAll();
        return count;
    }

    public List<Snapshot> list() {
        return snapshots(nanoClock.getAsLong());
    }

    /** Global timer: use elapsed monotonic time, not an assumed server TPS. */
    public void tick() {
        if (closed) return;
        boolean active = !snapshots(nanoClock.getAsLong()).isEmpty();
        for (Viewer viewer : viewers.values()) {
            if (active || viewer.hasBars || !viewer.swept) request(viewer);
        }
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) { attach(event.getPlayer()); }

    @EventHandler public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        Viewer viewer = viewers.get(player.getUniqueId());
        if (viewer == null || viewer.player != player || !viewers.remove(viewer.id, viewer)) return;
        retire(viewer, true); // PlayerQuitEvent runs on the player's owning region.
    }

    private void attach(Player player) {
        if (player == null || closed) return;
        Viewer viewer = viewers.compute(player.getUniqueId(), (id, old) -> {
            if (old != null && old.player == player && !old.retired) return old;
            if (old != null) retire(old, false); // a different connection; never touch it from this region
            return new Viewer(player);
        });
        if (closed) {
            if (viewers.remove(viewer.id, viewer)) retire(viewer, false);
            return;
        }
        request(viewer);
    }

    private void refreshAll() {
        if (closed) return;
        for (Viewer viewer : viewers.values()) request(viewer);
    }

    private void request(Viewer viewer) {
        if (!closed && !viewer.retired) PlatformScheduler.runForPlayer(viewer.player, () -> render(viewer));
    }

    /** Runs only on this viewer's entity scheduler. */
    private void render(Viewer viewer) {
        synchronized (viewer) {
            if (closed || viewer.retired || viewers.get(viewer.id) != viewer || !viewer.player.isOnline()) return;
            try {
                if (!viewer.swept) {
                    removeStaleBars(viewer.player);
                    viewer.swept = true;
                }
                List<Snapshot> active = snapshots(nanoClock.getAsLong());
                Set<Long> live = new HashSet<>();
                for (Snapshot snapshot : active) live.add(snapshot.id());
                for (Iterator<Map.Entry<Long, BossBar>> it = viewer.bars.entrySet().iterator(); it.hasNext();) {
                    Map.Entry<Long, BossBar> entry = it.next();
                    if (!live.contains(entry.getKey())) {
                        viewer.player.hideBossBar(entry.getValue());
                        it.remove();
                    }
                }
                for (Snapshot snapshot : active) {
                    Component name = barName(snapshot);
                    BossBar bar = viewer.bars.get(snapshot.id());
                    if (bar == null) {
                        bar = BossBar.bossBar(name, snapshot.progress(), snapshot.color(), BossBar.Overlay.PROGRESS);
                        viewer.player.showBossBar(bar);
                        viewer.bars.put(snapshot.id(), bar);
                    } else {
                        bar.name(name);
                        bar.progress(snapshot.progress());
                    }
                }
            } catch (RuntimeException ex) {
                LOG.log(Level.WARNING, "Could not update a countdown bossbar for " + viewer.id, ex);
            } finally {
                viewer.hasBars = !viewer.bars.isEmpty();
            }
        }
    }

    private static void removeStaleBars(Player player) {
        List<BossBar> stale = new ArrayList<>();
        for (BossBar bar : player.activeBossBars()) {
            if (MARKER.equals(bar.name().insertion())) stale.add(bar);
        }
        for (BossBar bar : stale) player.hideBossBar(bar);
    }

    private List<Snapshot> snapshots(long now) {
        List<Snapshot> result = new ArrayList<>();
        List<String> finished;
        synchronized (lock) {
            finished = removeExpired(now);
            for (Countdown countdown : countdowns.values()) {
                long elapsed = Math.max(0L, now - countdown.started());
                long remaining = countdown.duration() - elapsed;
                long seconds = (remaining + NANOS_PER_SECOND - 1L) / NANOS_PER_SECOND;
                float progress = (float) ((double) remaining / (double) countdown.duration());
                result.add(new Snapshot(countdown.id(), countdown.title(), countdown.color(), seconds,
                        Math.max(0f, Math.min(1f, progress))));
            }
        }
        dispatchFinished(finished);
        return List.copyOf(result);
    }

    /** Called only with lock held. Removal claims each command exactly once. */
    private List<String> removeExpired(long now) {
        List<String> finished = new ArrayList<>();
        for (Iterator<Countdown> it = countdowns.values().iterator(); it.hasNext();) {
            Countdown countdown = it.next();
            if (Math.max(0L, now - countdown.started()) >= countdown.duration()) {
                it.remove();
                if (countdown.command() != null) finished.add(countdown.command());
            }
        }
        return finished;
    }

    private void dispatchFinished(List<String> commands) {
        for (String command : commands) {
            try { dispatch.accept(command); }
            catch (RuntimeException ex) { LOG.log(Level.SEVERE, "Could not schedule countdown command: " + command, ex); }
        }
    }

    private static Component barName(Snapshot snapshot) {
        return Txt.legacy(legacyColors(snapshot.title()) + " §r§8| §f" + formatTime(snapshot.remainingSeconds()))
                .insertion(MARKER);
    }

    /** Convert common ampersand color/format codes without treating titles as MiniMessage. */
    private static String legacyColors(String value) {
        StringBuilder result = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '&' && i + 1 < value.length()) {
                char code = Character.toLowerCase(value.charAt(i + 1));
                if ("0123456789abcdefklmnor".indexOf(code) >= 0) {
                    result.append('§').append(code);
                    i++;
                    continue;
                }
            }
            result.append(c);
        }
        return result.toString();
    }

    public static String formatTime(long seconds) {
        long safe = Math.max(0L, seconds);
        long hours = safe / 3_600L, minutes = (safe / 60L) % 60L, remainder = safe % 60L;
        return hours > 0 ? String.format(Locale.ROOT, "%02d:%02d:%02d", hours, minutes, remainder)
                : String.format(Locale.ROOT, "%02d:%02d", minutes, remainder);
    }

    private static boolean retire(Viewer viewer, boolean hide) {
        synchronized (viewer) {
            viewer.retired = true;
            boolean hadBars = !viewer.bars.isEmpty();
            if (hide) for (BossBar bar : viewer.bars.values()) {
                try { viewer.player.hideBossBar(bar); }
                catch (RuntimeException ex) { LOG.log(Level.WARNING, "Could not remove a countdown bossbar", ex); }
            }
            viewer.bars.clear();
            viewer.hasBars = false;
            return hadBars;
        }
    }

    /**
     * Stop the timer and remove bars when on their owning thread. On Folia a
     * hot-unloaded plugin cannot safely schedule more entity work; its marked
     * bars are removed on the next enable or player reconnect instead.
     */
    public void shutdown() {
        synchronized (lock) {
            if (closed) return;
            closed = true;
            countdowns.clear();
        }
        if (ticker != null) ticker.cancel();
        boolean deferred = false;
        for (Viewer viewer : viewers.values()) {
            boolean owned;
            try { owned = Bukkit.isOwnedByCurrentRegion(viewer.player); }
            catch (RuntimeException ex) { owned = false; }
            boolean hadBars = retire(viewer, owned);
            if (!owned && hadBars) deferred = true;
        }
        viewers.clear();
        if (deferred) LOG.warning("Some countdown bars await plugin re-enable or player reconnect; use /countdown stop all before hot-unloading on Folia.");
    }
}
