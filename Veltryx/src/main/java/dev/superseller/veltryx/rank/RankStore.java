package dev.superseller.veltryx.rank;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * UUID-based, write-through rank labels independent of the economy backend.
 * Operations are serialized across Folia regions; a failed write never publishes
 * a new rank. Timed ranks expire by wall clock when read, including after a
 * restart, without a per-player timer or an online player requirement.
 */
public final class RankStore {
    /** Duration marker for a rank which does not expire. */
    public static final long PERMANENT = Long.MAX_VALUE;
    private static final long NO_EXPIRY = -1L;

    public enum Result { SAVED, INVALID_DURATION, UNAVAILABLE }

    /** Remaining seconds are rounded up; {@link #PERMANENT} means no expiry. */
    public record View(Rank rank, long remainingSeconds) { }

    private record Assignment(String rankId, long expiresAt) {
        boolean expired(long now) { return expiresAt != NO_EXPIRY && now >= expiresAt; }
    }

    private final Path file;
    private final Logger logger;
    private final LongSupplier clock;
    private final Map<UUID, Assignment> assignments = new HashMap<>();
    // Never replace an unreadable or malformed file with an incomplete snapshot.
    private boolean readable;
    private RankCatalog catalog = RankCatalog.defaults();

    public RankStore(Path file, Logger logger) {
        this(file, logger, System::currentTimeMillis);
    }

    /** The clock overload also permits deterministic expiration tests. */
    public RankStore(Path file, Logger logger, LongSupplier clock) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath();
        this.logger = Objects.requireNonNull(logger, "logger");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Load once before exposing the store to commands. */
    public synchronized void load() {
        assignments.clear();
        readable = false;
        Properties data = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            data.load(in);
            Map<UUID, Assignment> loaded = new HashMap<>();
            for (String key : data.stringPropertyNames()) {
                UUID id = UUID.fromString(key);
                if (!id.toString().equals(key)) throw new IllegalArgumentException("Invalid UUID: " + key);
                String[] parts = data.getProperty(key).split(",", -1);
                if (parts.length != 2) throw new IllegalArgumentException("Invalid rank entry: " + key);
                String rankId = parts[0];
                if (!Rank.validId(rankId) || !rankId.equals(rankId.toUpperCase(java.util.Locale.ROOT)))
                    throw new IllegalArgumentException("Invalid rank id: " + rankId);
                long expiresAt = Long.parseLong(parts[1]);
                if (rankId.equals("PLAYER") || (expiresAt != NO_EXPIRY && expiresAt <= 0)) {
                    throw new IllegalArgumentException("Invalid rank entry: " + key);
                }
                loaded.put(id, new Assignment(rankId, expiresAt));
            }
            assignments.putAll(loaded);
            readable = true;
        } catch (NoSuchFileException ex) {
            // Everyone starts as Player, even operators, until explicitly assigned.
            readable = true;
        } catch (IOException | IllegalArgumentException | SecurityException ex) {
            logger.log(Level.SEVERE, "Could not read or validate " + file
                    + "; ranks are unavailable until the file is repaired and Veltryx restarted", ex);
        }
    }

    /** Atomically replace the validated definitions; assignments remain intact. */
    public synchronized void setCatalog(RankCatalog catalog) {
        this.catalog = Objects.requireNonNull(catalog, "catalog");
    }

    public synchronized Rank findRank(String id) { return catalog.get(id); }
    public synchronized java.util.List<Rank> definitions() { return catalog.all(); }

    /** Wait for in-flight writes and reject new operations during plugin unload. */
    public synchronized void close() {
        readable = false;
    }

    /** Current rank, or {@code null} if the store is unavailable. */
    public synchronized View view(UUID player) {
        Objects.requireNonNull(player, "player");
        if (!readable) return null;
        Assignment assignment = assignments.get(player);
        if (assignment == null) return new View(catalog.player(), PERMANENT);
        long now = now();
        if (assignment.expired(now)) {
            // Once observed expired it cannot reappear within this process, even
            // if the system clock is later adjusted backwards.
            assignments.remove(player);
            return new View(catalog.player(), PERMANENT);
        }
        Rank rank = catalog.get(assignment.rankId());
        // Removed definitions never erase assignments; they can be restored later.
        if (rank == null) return new View(catalog.player(), PERMANENT);
        if (assignment.expiresAt() == NO_EXPIRY) return new View(rank, PERMANENT);
        long remaining = 1L + (assignment.expiresAt() - now - 1L) / 1000L;
        return new View(rank, remaining);
    }

    /**
     * Replace the current rank. Player removes it; temporary assignments always
     * expire to Player, not the previous rank. A permanent assignment uses
     * {@link #PERMANENT} seconds. A duration that overflows is rejected.
     */
    public synchronized Result set(UUID player, Rank rank, long durationSeconds) {
        Objects.requireNonNull(player, "player");
        Objects.requireNonNull(rank, "rank");
        if (!readable || !rank.equals(catalog.get(rank.name()))) return Result.UNAVAILABLE;

        long now = now();
        long expiresAt = NO_EXPIRY;
        if (durationSeconds != PERMANENT) {
            if (durationSeconds <= 0) return Result.INVALID_DURATION;
            try {
                expiresAt = Math.addExact(now, Math.multiplyExact(durationSeconds, 1000L));
                if (expiresAt <= 0) return Result.INVALID_DURATION;
            } catch (ArithmeticException ex) {
                return Result.INVALID_DURATION;
            }
        }

        Map<UUID, Assignment> next = new HashMap<>(assignments);
        next.entrySet().removeIf(entry -> entry.getValue().expired(now));
        if (rank.name().equals("PLAYER")) next.remove(player);
        else next.put(player, new Assignment(rank.name(), expiresAt));
        Properties data = new Properties();
        next.forEach((id, assignment) -> data.setProperty(id.toString(),
                assignment.rankId() + "," + assignment.expiresAt()));

        Path temp = null;
        try {
            Path directory = file.getParent();
            Files.createDirectories(directory);
            temp = Files.createTempFile(directory, ".ranks-", ".tmp");
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE);
                    OutputStream out = Channels.newOutputStream(channel)) {
                data.store(out, "Veltryx ranks; back up this file. UUID=RANK,expiryMillis (-1 = permanent)");
                out.flush();
                channel.force(true);
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            assignments.clear();
            assignments.putAll(next);
            return Result.SAVED;
        } catch (IOException | SecurityException ex) {
            logger.log(Level.SEVERE, "Could not save rank for " + player + " to " + file, ex);
            return Result.UNAVAILABLE;
        } finally {
            if (temp != null) {
                try { Files.deleteIfExists(temp); }
                catch (IOException | SecurityException ignored) { /* operation logged above */ }
            }
        }
    }

    private long now() {
        return Math.max(0L, clock.getAsLong());
    }
}
