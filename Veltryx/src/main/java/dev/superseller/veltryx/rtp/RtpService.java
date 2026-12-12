package dev.superseller.veltryx.rtp;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/** Random teleport with asynchronous chunk loads and region-owned block reads. */
public final class RtpService implements Listener {
    private static final Logger LOG = Logger.getLogger(RtpService.class.getName());
    private static final int MAX_ATTEMPTS = 256;
    private static final long SEARCH_SECONDS = 90;
    private static final long CHUNK_TIMEOUT_SECONDS = 15;

    private final VeltryxConfig config;
    private final Messages messages;
    private final Map<UUID, Cooldown> nextAllowed = new ConcurrentHashMap<>();
    private final Map<UUID, Search> active = new ConcurrentHashMap<>();
    private volatile boolean closed;

    public RtpService(VeltryxConfig config, Messages messages) {
        this.config = config;
        this.messages = messages;
    }

    /** Whether the player is still in the cooldown, in seconds (0 = ready). */
    public long cooldownLeft(Player player) {
        Cooldown cooldown = nextAllowed.get(player.getUniqueId());
        if (cooldown == null) return 0;
        long remaining = cooldown.readyAt - System.currentTimeMillis();
        return remaining <= 0 ? 0 : remaining / 1000L + (remaining % 1000L == 0 ? 0 : 1);
    }

    /** Called on the player's owning thread by the command or GUI. */
    public void start(Player player, String destination) {
        if (closed) return;
        UUID id = player.getUniqueId();
        if (active.containsKey(id)) {
            messages.send(player, "rtp.in-progress");
            return;
        }
        long now = System.currentTimeMillis();
        Cooldown previous = nextAllowed.get(id);
        if (previous != null && now < previous.readyAt) {
            messages.send(player, "rtp.cooldown", Map.of("seconds", String.valueOf(cooldownLeft(player))));
            return;
        }
        RtpColumnSearch.Mode mode = switch (destination) {
            case "overworld", "end" -> RtpColumnSearch.Mode.SURFACE;
            case "nether" -> RtpColumnSearch.Mode.NETHER;
            case "caves" -> RtpColumnSearch.Mode.CAVES;
            default -> null;
        };
        World world = mode == null ? null : pickWorld(destination);
        if (world == null) {
            String missing = "caves".equals(destination) ? "overworld" : destination;
            messages.send(player, "rtp.world-missing", Map.of("world", missing));
            return;
        }
        long divisor = mode == RtpColumnSearch.Mode.NETHER ? config.rtpNetherDivisor() : 1L;
        long radius = Math.max(1L, Math.min(RtpSearchArea.WORLD_LIMIT, config.rtpRadius() / divisor));
        long seconds = Math.min(config.rtpCooldownSeconds(), (Long.MAX_VALUE - now) / 1000L);
        Cooldown cooldown = new Cooldown(now + seconds * 1000L);
        Search search = new Search(id, player, world, mode, radius, config.rtpMinDistance(),
                Math.min(MAX_ATTEMPTS, config.rtpMaxAttempts()), config.rtpCountdownSeconds(), cooldown);
        if (active.putIfAbsent(id, search) != null) {
            messages.send(player, "rtp.in-progress");
            return;
        }
        nextAllowed.put(id, cooldown);
        messages.send(player, "rtp.searching", Map.of("world", destination));
        requestNext(search);
    }

    private World pickWorld(String destination) {
        World.Environment wanted = switch (destination) {
            case "overworld", "caves" -> World.Environment.NORMAL;
            case "nether" -> World.Environment.NETHER;
            case "end" -> World.Environment.THE_END;
            default -> null;
        };
        for (World world : Bukkit.getWorlds()) {
            if (world.getEnvironment() == wanted) return world;
        }
        return null;
    }

    /** Runs on the player owner; at most one planned chunk request is outstanding. */
    private void requestNext(Search search) {
        if (!isCurrent(search)) return;
        if (search.attempts >= search.maxAttempts || System.nanoTime() - search.deadline >= 0) {
            finish(search, false, null);
            return;
        }
        // On Folia the world border is global data, not owned by the player
        // or target region. Take a fresh snapshot before every chunk request.
        if (PlatformScheduler.tryRunGlobalCancellable(() -> planOnGlobal(search)) == null) {
            finish(search, false, null);
        }
    }

    private void planOnGlobal(Search search) {
        if (!isCurrent(search)) return;
        if (search.attempts >= search.maxAttempts || System.nanoTime() - search.deadline >= 0) {
            finish(search, false, null);
            return;
        }
        try {
            WorldBorder border = search.world.getWorldBorder();
            RtpSearchArea area = searchArea(search, border);
            if (area == null) {
                LOG.warning("RTP has no eligible coordinates in " + search.world.getName()
                        + "; check the world border, rtp.radius and rtp.min-distance.");
                finish(search, false, null);
                return;
            }
            search.attempts++;
            RtpSearchArea.Point point = area.choose(ThreadLocalRandom.current());
            Location anchor = new Location(search.world, point.x() + 0.5, 0, point.z() + 0.5);
            if (!border.isInside(anchor)) {
                retryOrFail(search, null);
                return;
            }
            onPlayer(search, () -> loadChunk(search, point.x(), point.z(), null, area));
        } catch (RuntimeException | LinkageError ex) {
            LOG.log(Level.WARNING, "Could not plan an RTP search inside the world border", ex);
            finish(search, false, null);
        }
    }

    /** Load without blocking. A callback never reads blocks or touches a player. */
    private void loadChunk(Search search, int x, int z, Location recheck, RtpSearchArea area) {
        if (!isCurrent(search)) return;
        try {
            CompletableFuture<Chunk> loading = search.world.getChunkAtAsync(x >> 4, z >> 4, true);
            if (loading == null) throw new IllegalStateException("Chunk request was not accepted");
            loading.orTimeout(CHUNK_TIMEOUT_SECONDS, TimeUnit.SECONDS).whenComplete((chunk, error) -> {
                if (!isCurrent(search)) return;
                if (error != null || chunk == null) {
                    retryOrFail(search, recheck);
                    return;
                }
                Location anchor = recheck != null ? recheck : new Location(search.world, x + 0.5, 0, z + 0.5);
                if (PlatformScheduler.tryRunForLocationCancellable(anchor,
                        () -> inspectOnRegion(search, x, z, recheck, area)) == null) {
                    finish(search, false, null);
                }
            });
        } catch (RuntimeException | LinkageError ex) {
            LOG.log(Level.WARNING, "Could not request an RTP chunk", ex);
            retryOrFail(search, recheck);
        }
    }

    /** Height and block access are confined to the already-loaded destination region. */
    private void inspectOnRegion(Search search, int x, int z, Location recheck, RtpSearchArea area) {
        if (!isCurrent(search)) return;
        try {
            if (!search.world.isChunkLoaded(x >> 4, z >> 4)) {
                retryOrFail(search, recheck);
                return;
            }
            if (recheck != null) {
                if (!RtpColumnSearch.stillValid(recheck, search.mode)) {
                    finish(search, false, null);
                    return;
                }
                insideBorder(search, recheck, false, () -> teleport(search, recheck));
                return;
            }
            Location spot = RtpColumnSearch.findInChunk(search.world, x, z, search.mode,
                    ThreadLocalRandom.current(), area);
            if (spot == null) retryOrFail(search, null);
            else insideBorder(search, spot, true, () -> countdown(search, spot, search.countdownSeconds));
        } catch (RuntimeException | LinkageError ex) {
            LOG.log(Level.WARNING, "Could not inspect an RTP column", ex);
            finish(search, false, null);
        }
    }

    private RtpSearchArea searchArea(Search search, WorldBorder border) {
        Location center = border.getCenter();
        return RtpSearchArea.create(search.radius, search.minDistance, center.getX(), center.getZ(), border.getSize());
    }

    /** Recheck the live border on its owner before countdown, reload and teleport. */
    private void insideBorder(Search search, Location spot, boolean retry, Runnable validOnPlayer) {
        if (!isCurrent(search)) return;
        if (PlatformScheduler.tryRunGlobalCancellable(() -> {
            if (!isCurrent(search)) return;
            try {
                WorldBorder border = search.world.getWorldBorder();
                RtpSearchArea current = searchArea(search, border);
                // isInside alone can accept a block that only overlaps a
                // moving border. Keep the whole destination block inside.
                if (current == null || !current.contains(spot.getBlockX(), spot.getBlockZ()) || !border.isInside(spot)) {
                    if (retry) retryOrFail(search, null);
                    else finish(search, false, null);
                } else onPlayer(search, validOnPlayer);
            } catch (RuntimeException | LinkageError ex) {
                LOG.log(Level.WARNING, "Could not recheck the RTP world border", ex);
                finish(search, false, null);
            }
        }) == null) finish(search, false, null);
    }

    private void retryOrFail(Search search, Location recheck) {
        if (recheck != null) finish(search, false, null);
        else onPlayer(search, () -> requestNext(search));
    }

    /** Schedule player interaction without ever falling back to a Folia global thread. */
    private void onPlayer(Search search, Runnable task) {
        if (!isCurrent(search)) return;
        if (PlatformScheduler.tryRunForPlayerCancellable(search.player, () -> {
            if (isCurrent(search)) task.run();
        }, () -> abandon(search)) == null) {
            abandon(search);
        }
    }

    private void countdown(Search search, Location spot, long seconds) {
        if (!isCurrent(search)) return;
        if (seconds <= 0) {
            // The border or ground may have changed during the countdown.
            // Check the border before requesting the chunk again, then recheck
            // both terrain and border once more immediately before teleport.
            insideBorder(search, spot, false,
                    () -> loadChunk(search, spot.getBlockX(), spot.getBlockZ(), spot, null));
            return;
        }
        search.player.sendActionBar(messages.render("rtp.countdown", Map.of("seconds", String.valueOf(seconds))));
        if (!PlatformScheduler.tryRunForPlayerLater(search.player,
                () -> countdown(search, spot, seconds - 1), () -> abandon(search), 20L)) {
            finish(search, false, null);
        }
    }

    private void teleport(Search search, Location spot) {
        if (!isCurrent(search)) return;
        try {
            CompletableFuture<Boolean> result = search.player.teleportAsync(spot);
            if (result == null) throw new IllegalStateException("Teleport was not accepted");
            result.whenComplete((success, error) -> finish(search, error == null && Boolean.TRUE.equals(success), spot));
        } catch (RuntimeException | LinkageError ex) {
            LOG.log(Level.WARNING, "Could not start RTP teleport", ex);
            finish(search, false, null);
        }
    }

    /** The future may complete on any thread; deliver messages on the player owner. */
    private void finish(Search search, boolean success, Location spot) {
        if (!active.remove(search.id, search)) return;
        if (!success) nextAllowed.remove(search.id, search.cooldown);
        PlatformScheduler.tryRunForPlayerCancellable(search.player, () -> {
            if (success && spot != null) {
                messages.send(search.player, "rtp.teleported", Map.of(
                        "world", search.world.getName(), "x", String.valueOf(spot.getBlockX()),
                        "y", String.valueOf(spot.getBlockY()), "z", String.valueOf(spot.getBlockZ())));
            } else messages.send(search.player, "rtp.failed");
        }, null);
    }

    private boolean isCurrent(Search search) {
        return !closed && active.get(search.id) == search;
    }

    private void abandon(Search search) {
        if (active.remove(search.id, search)) nextAllowed.remove(search.id, search.cooldown);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Search search = active.get(event.getPlayer().getUniqueId());
        if (search != null) abandon(search);
    }

    public void shutdown() {
        closed = true;
        active.clear();
        nextAllowed.clear();
    }

    /** Identity matters when an old failed search and a new search finish concurrently. */
    private static final class Cooldown {
        final long readyAt;
        Cooldown(long readyAt) { this.readyAt = readyAt; }
    }

    private static final class Search {
        final UUID id;
        final Player player;
        final World world;
        final RtpColumnSearch.Mode mode;
        final long radius, minDistance, countdownSeconds, deadline;
        final int maxAttempts;
        final Cooldown cooldown;
        volatile int attempts;
        Search(UUID id, Player player, World world, RtpColumnSearch.Mode mode, long radius,
               long minDistance, int maxAttempts, long countdownSeconds, Cooldown cooldown) {
            this.id = id;
            this.player = player;
            this.world = world;
            this.mode = mode;
            this.radius = radius;
            this.minDistance = minDistance;
            this.maxAttempts = maxAttempts;
            this.countdownSeconds = countdownSeconds;
            this.cooldown = cooldown;
            this.deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SEARCH_SECONDS);
        }
    }
}
