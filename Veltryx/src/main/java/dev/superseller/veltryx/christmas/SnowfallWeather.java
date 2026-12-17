package dev.superseller.veltryx.christmas;

import dev.superseller.veltryx.util.PlatformScheduler;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.WeatherType;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;

/** Extends visible downfall without changing world weather or creating blocks. */
public final class SnowfallWeather {
    private static final NamespacedKey LEASE = java.util.Objects.requireNonNull(
            NamespacedKey.fromString("veltryx:christmas_weather_login"));

    /** Extend each observed storm by up to 90% of its observed duration. */
    public static final class Tracker {
        private boolean initialized, storm, extra;
        private long started, until;
        public void observe(boolean raining, long now) {
            if (!initialized) { initialized = true; storm = raining; if (raining) started = now; return; }
            if (raining == storm) return;
            if (raining) { started = now; extra = false; }
            else {
                long duration = Math.max(0L, now - started);
                long extension = (duration / 10L) * 9L + (duration % 10L) * 9L / 10L;
                until = now + extension; extra = extension > 0;
            }
            storm = raining;
        }
        public boolean active(long now) { return extra && !storm && now - until < 0; }
        public long deadline() { return until; }
    }
    private record Lease(Player player, UUID world, long login) { }
    private final Logger logger;
    private final LongSupplier nanos;
    // Prevent a player task from acquiring a new lease after disable takes its snapshot.
    private final Object lifecycle = new Object();
    private final Map<UUID, Tracker> worlds = new HashMap<>(); // global scheduler only
    private final ConcurrentHashMap<UUID, Lease> leases = new ConcurrentHashMap<>();
    private volatile Map<UUID, Long> windows = Map.of();
    private volatile boolean stopped;

    public SnowfallWeather(Logger logger) { this(logger, System::nanoTime); }
    SnowfallWeather(Logger logger, LongSupplier nanos) { this.logger = logger; this.nanos = nanos; }

    /** Called on the global scheduler once per second. */
    public void tick(boolean december) {
        if (stopped) return;
        long now = nanos.getAsLong(); Map<UUID, Long> current = new HashMap<>(); Set<UUID> loaded = new HashSet<>();
        if (december) {
            for (World world : Bukkit.getWorlds()) {
                if (world.getEnvironment() != World.Environment.NORMAL) continue;
                UUID id = world.getUID(); loaded.add(id);
                Tracker tracker = worlds.computeIfAbsent(id, ignored -> new Tracker());
                tracker.observe(world.hasStorm(), now);
                if (tracker.active(now)) current.put(id, tracker.deadline());
            }
            worlds.keySet().retainAll(loaded);
        } else worlds.clear();
        boolean syncPlayers;
        synchronized (lifecycle) {
            if (stopped) return;
            windows = Map.copyOf(current);
            syncPlayers = !windows.isEmpty() || !leases.isEmpty();
        }
        if (syncPlayers) for (Player player : Bukkit.getOnlinePlayers()) PlatformScheduler.runForPlayer(player, () -> sync(player));
    }
    /** Recover a personal-weather lease left by an earlier hot unload. */
    public void recoverOnline() {
        PlatformScheduler.runGlobal(() -> {
            for (Player player : Bukkit.getOnlinePlayers()) onJoin(player);
        });
    }
    public void onJoin(Player player) {
        PlatformScheduler.runForPlayer(player, () -> {
            synchronized (lifecycle) {
                Lease live = leases.get(player.getUniqueId());
                if (live == null || live.player() != player) clearOrphan(player);
            }
        });
    }

    /** All player and personal-weather access happens on the owning player region. */
    private void sync(Player player) {
        synchronized (lifecycle) {
            if (!player.isOnline()) return;
            UUID id = player.getUniqueId(), world = player.getWorld().getUID();
            Long deadline = windows.get(world);
            boolean desired = !stopped && deadline != null && nanos.getAsLong() - deadline < 0;
            Lease old = leases.get(id);
            if (old == null) clearOrphan(player);
            if (old != null && (old.player() != player || !old.world().equals(world) || !desired
                    || player.getPlayerWeather() != WeatherType.DOWNFALL)) {
                leases.remove(id, old);
                if (old.player() == player) release(player, old);
                else clearOrphan(player);
                old = null;
            }
            // Respect personal weather already owned by another plugin. Do not
            // overwrite its CLEAR or DOWNFALL setting merely for this event.
            if (desired && old == null && player.getPlayerWeather() == null) {
                long login = player.getLastLogin();
                player.getPersistentDataContainer().set(LEASE, PersistentDataType.LONG, login);
                try {
                    player.setPlayerWeather(WeatherType.DOWNFALL);
                    leases.put(id, new Lease(player, world, login));
                } catch (RuntimeException ex) {
                    player.getPersistentDataContainer().remove(LEASE);
                    logger.warning("Could not extend Christmas snowfall for " + id + ": " + ex.getMessage());
                }
            }
        }
    }
    private static void clearOrphan(Player player) {
        if (!player.isOnline()) return;
        var data = player.getPersistentDataContainer();
        Long login = data.get(LEASE, PersistentDataType.LONG);
        if (login != null) {
            // The same login timestamp means the same still-connected player
            // after a plugin reload. A reconnect resets personal weather itself.
            if (login > 0 && login == player.getLastLogin() && player.getPlayerWeather() == WeatherType.DOWNFALL)
                player.resetPlayerWeather();
            data.remove(LEASE);
        }
    }
    private static void release(Player player, Lease old) {
        if (player.getPlayerWeather() == WeatherType.DOWNFALL) player.resetPlayerWeather();
        var data = player.getPersistentDataContainer();
        Long login = data.get(LEASE, PersistentDataType.LONG);
        if (login != null && login == old.login()) data.remove(LEASE);
    }
    public void quit(Player player) {
        synchronized (lifecycle) {
            Lease old = leases.get(player.getUniqueId());
            if (old != null && old.player() == player) {
                leases.remove(player.getUniqueId(), old); release(player, old);
            } else clearOrphan(player);
        }
    }
    /** Best-effort on disable; a marker permits cleanup on the next enable. */
    public void stop() {
        java.util.List<Lease> snapshot;
        synchronized (lifecycle) {
            stopped = true; windows = Map.of(); snapshot = java.util.List.copyOf(leases.values());
        }
        boolean deferred = false;
        for (Lease lease : snapshot) {
            Player player = lease.player();
            Runnable restore = () -> {
                synchronized (lifecycle) {
                    if (leases.remove(player.getUniqueId(), lease) && player.isOnline()) release(player, lease);
                }
            };
            try {
                if (Bukkit.isOwnedByCurrentRegion(player)) restore.run();
                else { deferred = true; PlatformScheduler.tryRunForPlayer(player, restore); }
            } catch (RuntimeException | LinkageError ex) { deferred = true; }
        }
        if (deferred) logger.warning("Christmas personal-weather cleanup was deferred; reconnect or re-enable Veltryx if a client retains snowfall after unload.");
    }
}
