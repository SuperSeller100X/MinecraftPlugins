package dev.superseller.veltryx.christmas;

import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

/**
 * Client-only December biome overlay: vanilla precipitation appears as snow,
 * except over desert cells. Saved biomes, world weather and blocks are untouched.
 * Chunk snapshots run on their owning regions; normal packet delivery runs on
 * the viewer. A captured connection can send an immutable restore on shutdown.
 */
public final class SnowViewService implements Listener {
    @FunctionalInterface interface PacketSink {
        /** Sends a prepared packet through the captured network connection. */
        void send(Object packet) throws ReflectiveOperationException;
    }
    interface PacketAdapter {
        Object capture(World world, Chunk chunk, boolean snowy) throws ReflectiveOperationException;
        void send(Player player, Object packet) throws ReflectiveOperationException;
        /** Capture the viewer's connection while on its owning region. */
        PacketSink sink(Player player) throws ReflectiveOperationException;
    }
    private static final int MAX_QUEUED = 8192, PER_TICK_BATCH = 32, MAX_OVERLAYS = 65_536;
    // Accepted tasks can be cancelled by the server without invoking callbacks.
    // Expire and cancel stuck work; scans then retry with a new ticket identity.
    private static final long TASK_TIMEOUT_NANOS = 60_000_000_000L;
    private static final int WAITING = 0, CAPTURING = 1, DELIVERING = 2, FINISHED = 3;
    private record Ref(UUID player, UUID world, long chunk) { }
    private record TicketKey(Ref ref, long revision, long generation, boolean snowy) { }
    private static final class Ticket {
        private final TicketKey key;
        private final Player player;
        private final World world;
        private final int minY;
        // Protected by lock. Stages distinguish a late capture-task handle from
        // the delivery handle if the capture runs before scheduling returns.
        private int stage = WAITING;
        private long started;
        private PlatformScheduler.Cancellable handle;
        Ticket(TicketKey key, Player player, World world, int minY) {
            this.key = key; this.player = player; this.world = world; this.minY = minY;
        }
        TicketKey key() { return key; }
        Player player() { return player; }
        World world() { return world; }
        int minY() { return minY; }
    }
    private record Overlay(long revision, PacketSink connection, Object original) { }
    private final ChristmasClock clock;
    private final Logger logger;
    private final java.util.function.BooleanSupplier enabled;
    private final LongSupplier nanos;
    private final SnowfallWeather weather;
    private final int maxQueued, perTickBatch;
    // The lock orders overlay sends against unload, calendar transitions and stop.
    private final Object lock = new Object();
    private final ConcurrentHashMap<Ref, Long> revisions = new ConcurrentHashMap<>();
    // Reservations include waiting, region capture and player delivery. The
    // limit therefore bounds in-flight work too, not just the waiting queue.
    private final Map<Ref, Ticket> reservations = new HashMap<>();
    private final LinkedHashMap<Ref, Ticket> queue = new LinkedHashMap<>();
    private final Map<UUID, Map<Ref, Overlay>> overlays = new HashMap<>();
    private final Map<UUID, Integer> refreshCursor = new HashMap<>();
    private int overlayCount;
    private final AtomicLong serial = new AtomicLong(), generation = new AtomicLong(1);
    private volatile boolean active, stopped, supported;
    private volatile boolean loggedFailure;
    private boolean loggedCapacity, loggedTimeout;
    private volatile PacketAdapter bridge;
    private int refreshTicks;

    public SnowViewService(ChristmasClock clock, Logger logger) { this(clock, logger, () -> true); }
    public SnowViewService(ChristmasClock clock, Logger logger, java.util.function.BooleanSupplier enabled) {
        this(clock, logger, null, MAX_QUEUED, PER_TICK_BATCH, enabled);
    }
    SnowViewService(ChristmasClock clock, Logger logger, PacketAdapter adapter) {
        this(clock, logger, adapter, MAX_QUEUED, PER_TICK_BATCH, () -> true);
    }
    SnowViewService(ChristmasClock clock, Logger logger, PacketAdapter adapter, int maxQueued, int perTickBatch) {
        this(clock, logger, adapter, maxQueued, perTickBatch, () -> true);
    }
    SnowViewService(ChristmasClock clock, Logger logger, PacketAdapter adapter, int maxQueued, int perTickBatch,
                    java.util.function.BooleanSupplier enabled) {
        this(clock, logger, adapter, maxQueued, perTickBatch, enabled, System::nanoTime);
    }
    SnowViewService(ChristmasClock clock, Logger logger, PacketAdapter adapter, int maxQueued, int perTickBatch,
                    java.util.function.BooleanSupplier enabled, LongSupplier nanos) {
        if (maxQueued < 1 || perTickBatch < 1) throw new IllegalArgumentException("Invalid snow queue limits");
        this.clock = clock; this.logger = logger; this.bridge = adapter;
        this.enabled = java.util.Objects.requireNonNull(enabled, "enabled");
        this.nanos = java.util.Objects.requireNonNull(nanos, "nanos");
        this.weather = new SnowfallWeather(logger);
        this.maxQueued = maxQueued; this.perTickBatch = perTickBatch;
    }
    public void start() {
        // This also cleans up an unfinished weather lease after a hot reload,
        // even if the current server no longer supports biome overlays.
        weather.recoverOnline();
        if (bridge == null) {
            if (!SnowPacketBridge.supported()) {
                logger.warning("Christmas snow biome packets are unavailable on this server version; warm biomes will retain their normal precipitation.");
                return;
            }
            try { bridge = new SnowPacketBridge(); }
            catch (ReflectiveOperationException | LinkageError ex) {
                logger.log(Level.WARNING, "Christmas snow packet support could not start; warm biomes will retain normal precipitation", ex);
                return;
            }
        }
        supported = true; active = clock.eventActive() && enabled.getAsBoolean();
        if (active) PlatformScheduler.runGlobal(this::scanOnline);
        PlatformScheduler.runTimer(this::update, 20L);
        PlatformScheduler.runTimer(this::dispatch, 5L);
    }
    /**
     * Best-effort hot-disable restore using only cached packets and captured
     * network connections: scheduling new region tasks is not reliable during
     * plugin disable. The packets may be stale if a biome changed since the
     * last snapshot; reconnecting always reloads the current server biomes.
     */
    public void stop() {
        List<PlatformScheduler.Cancellable> cancel = new ArrayList<>();
        synchronized (lock) {
            if (stopped) return;
            stopped = true; generation.incrementAndGet();
            cancelAllLocked(cancel);
            for (Map<Ref, Overlay> player : overlays.values()) for (Overlay overlay : player.values()) {
                try { overlay.connection().send(overlay.original()); }
                catch (ReflectiveOperationException | RuntimeException | LinkageError ex) { report(ex); }
            }
            overlays.clear(); overlayCount = 0; revisions.clear(); refreshCursor.clear();
        }
        cancelTasks(cancel);
        weather.stop();
    }
    private void update() {
        boolean scan = false;
        List<PlatformScheduler.Cancellable> cancel = new ArrayList<>();
        boolean now = clock.eventActive() && enabled.getAsBoolean();
        synchronized (lock) {
            if (stopped || !supported) return;
            if (active != now) {
                active = now; generation.incrementAndGet(); refreshTicks = 0;
                cancelAllLocked(cancel);
                scan = true;
            } else if (active && ++refreshTicks >= 10) {
                refreshTicks = 0; scan = true; // also repairs other client-biome updates
            } else if (!active && !overlays.isEmpty()) {
                // If the queue was full or a capture failed, keep retrying the
                // remaining applied chunks until every connected viewer is restored.
                scan = true;
            }
        }
        cancelTasks(cancel);
        weather.tick(now);
        if (scan) scanOnline();
    }
    private void scanOnline() {
        for (Player player : Bukkit.getOnlinePlayers()) PlatformScheduler.runForPlayer(player, () -> scan(player));
    }
    private void scan(Player player) {
        if (stopped || !supported || !player.isOnline()) return;
        World world = player.getWorld(); UUID id = player.getUniqueId(), worldId = world.getUID();
        try {
            Set<Long> sent = world.getEnvironment() == World.Environment.NORMAL ? player.getSentChunkKeys() : Set.of();
            int minY = world.getMinHeight();
            synchronized (lock) {
                if (stopped || !supported) return;
                Map<Ref, Overlay> prior = overlays.get(id);
                if (prior != null) {
                    for (Iterator<Ref> it = prior.keySet().iterator(); it.hasNext();) {
                        Ref ref = it.next();
                        if (!ref.world().equals(worldId) || !sent.contains(ref.chunk())) { it.remove(); overlayCount--; }
                    }
                    if (prior.isEmpty()) { overlays.remove(id); prior = null; }
                }
                if (world.getEnvironment() != World.Environment.NORMAL) return;
                long epoch = generation.get(); boolean snowy = active;
                boolean missing = false;
                for (long chunk : sent) {
                    Ref ref = new Ref(id, worldId, chunk);
                    boolean applied = prior != null && prior.containsKey(ref);
                    if (snowy && applied || !snowy && !applied) continue;
                    if (snowy) missing = true;
                    long revision = revisions.computeIfAbsent(ref, ignored -> serial.incrementAndGet());
                    enqueue(new Ticket(new TicketKey(ref, revision, epoch, snowy), player, world, minY));
                }
                // Prioritize chunks that have never received the overlay. A
                // bounded, rotating refresh repairs later third-party updates
                // without repeatedly filling the queue with the same chunks.
                if (snowy && !missing && prior != null && !sent.isEmpty()) {
                    List<Long> chunks = new ArrayList<>(sent);
                    int start = Math.floorMod(refreshCursor.getOrDefault(id, 0), chunks.size());
                    int examined = 0, added = 0;
                    int quota = Math.max(1, Math.min(perTickBatch, maxQueued / 4));
                    int refreshCeiling = Math.max(1, maxQueued / 2);
                    while (examined < chunks.size() && added < quota && reservations.size() < refreshCeiling) {
                        Ref ref = new Ref(id, worldId, chunks.get((start + examined++) % chunks.size()));
                        if (!prior.containsKey(ref) || reservations.containsKey(ref)) continue;
                        long revision = revisions.computeIfAbsent(ref, ignored -> serial.incrementAndGet());
                        enqueue(new Ticket(new TicketKey(ref, revision, epoch, true), player, world, minY));
                        added++;
                    }
                    refreshCursor.put(id, (start + Math.max(1, examined)) % chunks.size());
                }
            }
        } catch (RuntimeException inTransition) {
            // Paper may reject sent-chunk queries during a world change.
        }
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkLoad(PlayerChunkLoadEvent event) {
        if (!supported || stopped) return;
        Chunk chunk = event.getChunk(); World world = chunk.getWorld(); Player player = event.getPlayer();
        if (world.getEnvironment() != World.Environment.NORMAL) return;
        Ref ref = new Ref(player.getUniqueId(), world.getUID(), key(chunk.getX(), chunk.getZ()));
        List<PlatformScheduler.Cancellable> cancel = new ArrayList<>();
        synchronized (lock) {
            if (stopped) return;
            cancelRefLocked(ref, cancel);
            removeOverlay(ref);
            long revision = serial.incrementAndGet(); revisions.put(ref, revision);
            if (active) enqueue(new Ticket(new TicketKey(ref, revision, generation.get(), true), player, world, world.getMinHeight()));
        }
        cancelTasks(cancel);
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(PlayerChunkUnloadEvent event) {
        if (!supported || stopped) return;
        Chunk chunk = event.getChunk();
        Ref ref = new Ref(event.getPlayer().getUniqueId(), chunk.getWorld().getUID(), key(chunk.getX(), chunk.getZ()));
        List<PlatformScheduler.Cancellable> cancel = new ArrayList<>();
        synchronized (lock) { revisions.remove(ref); cancelRefLocked(ref, cancel); removeOverlay(ref); }
        cancelTasks(cancel);
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!stopped) weather.onJoin(event.getPlayer());
        if (supported && active && !stopped) PlatformScheduler.runForPlayer(event.getPlayer(), () -> scan(event.getPlayer()));
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        weather.quit(event.getPlayer());
        UUID player = event.getPlayer().getUniqueId();
        List<PlatformScheduler.Cancellable> cancel = new ArrayList<>();
        synchronized (lock) {
            revisions.keySet().removeIf(ref -> ref.player().equals(player));
            refreshCursor.remove(player);
            for (Ref ref : new ArrayList<>(reservations.keySet()))
                if (ref.player().equals(player)) cancelRefLocked(ref, cancel);
            Map<Ref, Overlay> removed = overlays.remove(player);
            if (removed != null) overlayCount -= removed.size();
        }
        cancelTasks(cancel);
    }
    /** Called under lock. */
    private void removeOverlay(Ref ref) {
        Map<Ref, Overlay> player = overlays.get(ref.player());
        if (player != null && player.remove(ref) != null) {
            overlayCount--;
            if (player.isEmpty()) overlays.remove(ref.player());
        }
    }
    /** Called under lock; overflow is retried by a later scan. */
    private void enqueue(Ticket ticket) {
        Ref ref = ticket.key().ref();
        if (stopped || reservations.containsKey(ref) || reservations.size() >= maxQueued) return;
        reservations.put(ref, ticket); queue.put(ref, ticket);
    }
    /** Called under lock. */
    private boolean currentLocked(Ticket ticket) {
        TicketKey k = ticket.key();
        return reservations.get(k.ref()) == ticket && !stopped && generation.get() == k.generation()
                && active == k.snowy() && java.util.Objects.equals(revisions.get(k.ref()), k.revision());
    }
    private boolean currentStage(Ticket ticket, int stage) {
        synchronized (lock) { return ticket.stage == stage && currentLocked(ticket); }
    }
    /** Called under lock; do not let a late callback remove a newer ticket. */
    private void finishLocked(Ticket ticket) {
        Ref ref = ticket.key().ref();
        if (reservations.get(ref) != ticket) return;
        reservations.remove(ref); queue.remove(ref, ticket);
        ticket.stage = FINISHED; ticket.handle = null;
    }
    private void complete(Ticket ticket) { synchronized (lock) { finishLocked(ticket); } }
    private void completeStage(Ticket ticket, int stage) {
        synchronized (lock) { if (ticket.stage == stage) finishLocked(ticket); }
    }
    /** Called under lock; cancellation itself is deliberately performed outside it. */
    private void cancelRefLocked(Ref ref, List<PlatformScheduler.Cancellable> cancel) {
        Ticket ticket = reservations.get(ref);
        if (ticket == null) return;
        if (ticket.handle != null) cancel.add(ticket.handle);
        finishLocked(ticket);
    }
    private void cancelAllLocked(List<PlatformScheduler.Cancellable> cancel) {
        for (Ticket ticket : reservations.values()) {
            if (ticket.handle != null) cancel.add(ticket.handle);
            ticket.stage = FINISHED; ticket.handle = null;
        }
        reservations.clear(); queue.clear();
    }
    private void cancelTasks(List<PlatformScheduler.Cancellable> cancel) {
        for (PlatformScheduler.Cancellable handle : cancel) {
            try { handle.cancel(); }
            catch (RuntimeException | LinkageError ex) { report(ex); }
        }
    }
    /** Attach only if the task has not already run, retired or changed stage. */
    private void attach(Ticket ticket, int stage, PlatformScheduler.Cancellable handle) {
        if (handle == null) { completeStage(ticket, stage); return; }
        boolean cancel;
        synchronized (lock) {
            cancel = ticket.stage != stage || !currentLocked(ticket);
            if (!cancel) ticket.handle = handle;
            else if (ticket.stage == stage) finishLocked(ticket);
        }
        if (cancel) cancelTasks(List.of(handle));
    }
    private void dispatch() {
        List<PlatformScheduler.Cancellable> expired = new ArrayList<>();
        boolean timedOut = false;
        synchronized (lock) {
            if (stopped || !supported) return;
            long now = nanos.getAsLong();
            for (Ticket ticket : new ArrayList<>(reservations.values())) {
                if (ticket.stage != WAITING && now - ticket.started >= TASK_TIMEOUT_NANOS) {
                    cancelRefLocked(ticket.key().ref(), expired); timedOut = true;
                }
            }
        }
        cancelTasks(expired);
        if (timedOut && !loggedTimeout) {
            loggedTimeout = true;
            logger.warning("Christmas snow tasks timed out; cancelled work will be retried by the next scan.");
        }
        for (int i = 0; i < perTickBatch; i++) {
            Ticket ticket;
            synchronized (lock) {
                if (stopped || !supported || queue.isEmpty()) return;
                Iterator<Ticket> waiting = queue.values().iterator();
                ticket = waiting.next(); waiting.remove();
                if (!currentLocked(ticket)) { finishLocked(ticket); continue; }
                ticket.stage = CAPTURING; ticket.started = nanos.getAsLong();
            }
            int x = (int) ticket.key().ref().chunk(), z = (int) (ticket.key().ref().chunk() >> 32);
            try {
                Location location = new Location(ticket.world(), (x << 4) + 8, ticket.minY(), (z << 4) + 8);
                attach(ticket, CAPTURING, PlatformScheduler.tryRunForLocationCancellable(location, () -> capture(ticket, x, z)));
            } catch (RuntimeException | LinkageError ex) { completeStage(ticket, CAPTURING); report(ex); }
        }
    }
    private void capture(Ticket ticket, int x, int z) {
        try {
            if (!currentStage(ticket, CAPTURING) || !Bukkit.isOwnedByCurrentRegion(ticket.world(), x, z)
                    || !ticket.world().isChunkLoaded(x, z)) { complete(ticket); return; }
            Chunk chunk = ticket.world().getChunkAt(x, z);
            // Keep an immutable real-biome snapshot for a best-effort disable restore.
            Object original = ticket.key().snowy() ? bridge.capture(ticket.world(), chunk, false) : null;
            Object packet = bridge.capture(ticket.world(), chunk, ticket.key().snowy());
            synchronized (lock) {
                if (ticket.stage != CAPTURING || !currentLocked(ticket)) { finishLocked(ticket); return; }
                ticket.stage = DELIVERING; ticket.started = nanos.getAsLong(); ticket.handle = null;
            }
            PlatformScheduler.Cancellable handle = PlatformScheduler.tryRunForPlayerCancellable(ticket.player(),
                    () -> deliver(ticket, original, packet), () -> complete(ticket));
            attach(ticket, DELIVERING, handle);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            complete(ticket); report(ex);
        }
    }
    private void deliver(Ticket ticket, Object original, Object packet) {
        try {
            synchronized (lock) {
                if (ticket.stage != DELIVERING || !currentLocked(ticket)) return;
                try {
                    if (!ticket.player().isOnline() || !ticket.player().getWorld().getUID().equals(ticket.key().ref().world())
                            || !ticket.player().isChunkSent(ticket.key().ref().chunk())) return;
                    Ref ref = ticket.key().ref();
                    if (ticket.key().snowy()) {
                        Map<Ref, Overlay> player = overlays.get(ref.player());
                        boolean exists = player != null && player.containsKey(ref);
                        if (!exists && overlayCount >= MAX_OVERLAYS) {
                            if (!loggedCapacity) {
                                loggedCapacity = true;
                                logger.warning("Christmas snow overlay capacity reached; additional chunks keep normal biomes until capacity is available.");
                            }
                            return;
                        }
                        PacketSink connection = bridge.sink(ticket.player());
                        if (player == null) { player = new HashMap<>(); overlays.put(ref.player(), player); }
                        player.put(ref, new Overlay(ticket.key().revision(), connection, original));
                        if (!exists) overlayCount++;
                        // Record before sending, so an ambiguous send failure still gets a restore.
                        connection.send(packet);
                    } else {
                        Map<Ref, Overlay> player = overlays.get(ref.player());
                        Overlay previous = player == null ? null : player.get(ref);
                        if (previous == null || previous.revision() != ticket.key().revision()) return;
                        bridge.send(ticket.player(), packet);
                        removeOverlay(ref);
                    }
                } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) { report(ex); }
            }
        } finally { complete(ticket); }
    }
    private void report(Throwable ex) {
        if (loggedFailure) return;
        synchronized (this) {
            if (!loggedFailure) {
                loggedFailure = true;
                logger.log(Level.WARNING, "Could not send a Christmas snow biome packet; reconnecting reloads normal server biomes", ex);
            }
        }
    }
    private static long key(int x, int z) { return (x & 0xffffffffL) | ((long) z << 32); }
}
