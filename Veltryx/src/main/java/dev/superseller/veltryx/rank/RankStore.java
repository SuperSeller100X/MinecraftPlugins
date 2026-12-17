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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * UUID-based, write-through rank labels independent of the economy backend.
 * Up to three non-default labels are stored in assignment order. Each has its
 * own expiry; Player is an implicit fallback and does not consume a slot.
 * All operations are serialized across Folia regions. A failed write never
 * publishes a mutation. The former UUID=RANK,expiry format remains readable.
 */
public final class RankStore {
    public static final long PERMANENT = Long.MAX_VALUE;
    public static final int MAX_ASSIGNED = 3;
    private static final long NO_EXPIRY = -1L;

    public enum Result { SAVED, INVALID_DURATION, FULL, NOT_ASSIGNED, UNAVAILABLE }

    /** Remaining seconds are rounded up; {@link #PERMANENT} means no expiry. */
    public record View(Rank rank, long remainingSeconds) { }

    private record Assignment(String rankId, long expiresAt) {
        boolean expired(long now) { return expiresAt != NO_EXPIRY && now >= expiresAt; }
    }

    private final Path file;
    private final Logger logger;
    private final LongSupplier clock;
    private final Map<UUID, List<Assignment>> assignments = new HashMap<>();
    private boolean readable;
    private RankCatalog catalog = RankCatalog.defaults();

    public RankStore(Path file, Logger logger) { this(file, logger, System::currentTimeMillis); }
    public RankStore(Path file, Logger logger, LongSupplier clock) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath();
        this.logger = Objects.requireNonNull(logger, "logger");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Load once before exposing the store to commands; malformed data fails closed. */
    public synchronized void load() {
        assignments.clear();
        readable = false;
        Properties data = new Properties() {
            @Override public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) throw new IllegalArgumentException("Duplicate rank owner: " + key);
                return super.put(key, value);
            }
        };
        try (InputStream in = Files.newInputStream(file)) {
            data.load(in);
            Map<UUID, List<Assignment>> loaded = new HashMap<>();
            for (String key : data.stringPropertyNames()) {
                UUID id = UUID.fromString(key);
                if (!id.toString().equals(key)) throw new IllegalArgumentException("Invalid UUID: " + key);
                String[] entries = data.getProperty(key).split(";", -1);
                if (entries.length < 1 || entries.length > MAX_ASSIGNED)
                    throw new IllegalArgumentException("Invalid number of ranks: " + key);
                List<Assignment> playerRanks = new ArrayList<>();
                HashSet<String> seen = new HashSet<>();
                for (String entry : entries) {
                    String[] parts = entry.split(",", -1);
                    if (parts.length != 2) throw new IllegalArgumentException("Invalid rank entry: " + key);
                    String rankId = parts[0];
                    if (!Rank.validId(rankId) || !rankId.equals(rankId.toUpperCase(Locale.ROOT))
                            || rankId.equals("PLAYER") || !seen.add(rankId))
                        throw new IllegalArgumentException("Invalid or duplicate rank id: " + rankId);
                    long expiresAt = Long.parseLong(parts[1]);
                    if (expiresAt != NO_EXPIRY && expiresAt <= 0) throw new IllegalArgumentException("Invalid rank expiry");
                    playerRanks.add(new Assignment(rankId, expiresAt));
                }
                loaded.put(id, List.copyOf(playerRanks));
            }
            assignments.putAll(loaded);
            readable = true;
        } catch (NoSuchFileException ex) {
            readable = true;
        } catch (IOException | IllegalArgumentException | SecurityException ex) {
            logger.log(Level.SEVERE, "Could not read or validate " + file
                    + "; ranks are unavailable until the file is repaired and Veltryx restarted", ex);
        }
    }

    public synchronized void setCatalog(RankCatalog catalog) { this.catalog = Objects.requireNonNull(catalog, "catalog"); }
    public synchronized Rank findRank(String id) { return catalog.get(id); }
    public synchronized List<Rank> definitions() { return catalog.all(); }
    public synchronized void close() { readable = false; }

    /** All active, defined labels in assignment order, or null when unavailable. */
    public synchronized List<View> views(UUID player) {
        Objects.requireNonNull(player, "player");
        if (!readable) return null;
        long now = now();
        List<Assignment> stored = assignments.getOrDefault(player, List.of());
        List<Assignment> live = stored.stream().filter(a -> !a.expired(now)).toList();
        // Once observed expired, it cannot revive if the system clock goes backwards.
        if (live.size() != stored.size()) {
            if (live.isEmpty()) assignments.remove(player); else assignments.put(player, live);
        }
        List<View> result = new ArrayList<>();
        for (Assignment assignment : live) {
            Rank rank = catalog.get(assignment.rankId());
            // Missing catalog definitions retain their assignments and slot for
            // restoration; they cannot grant rank benefits until re-added.
            if (rank == null) continue;
            long remaining = assignment.expiresAt() == NO_EXPIRY ? PERMANENT
                    : 1L + (assignment.expiresAt() - now - 1L) / 1000L;
            result.add(new View(rank, remaining));
        }
        if (result.isEmpty()) result.add(new View(catalog.player(), PERMANENT));
        return List.copyOf(result);
    }

    /** Compatibility accessor for callers needing only the first active label. */
    public synchronized View view(UUID player) {
        List<View> result = views(player);
        return result == null ? null : result.get(0);
    }

    /** Fail closed if rank storage or the configured definition is unavailable. */
    public synchronized boolean hasRank(UUID player, String rankId) {
        if (catalog.get(rankId) == null) return false;
        List<View> result = views(player);
        return result != null && result.stream().anyMatch(v -> v.rank().name().equalsIgnoreCase(rankId));
    }

    /** Add a rank, or update that rank's duration. Setting Player clears all. */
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
            } catch (ArithmeticException ex) { return Result.INVALID_DURATION; }
        }
        Map<UUID, List<Assignment>> next = liveCopy(now);
        if (rank.name().equals("PLAYER")) {
            next.remove(player);
        } else {
            List<Assignment> playerRanks = new ArrayList<>(next.getOrDefault(player, List.of()));
            int existing = -1;
            for (int i = 0; i < playerRanks.size(); i++) if (playerRanks.get(i).rankId().equals(rank.name())) existing = i;
            if (existing < 0 && playerRanks.size() >= MAX_ASSIGNED) return Result.FULL;
            Assignment updated = new Assignment(rank.name(), expiresAt);
            if (existing >= 0) playerRanks.set(existing, updated); else playerRanks.add(updated);
            next.put(player, List.copyOf(playerRanks));
        }
        return persist(next, player);
    }

    /** Remove one label, including an unrecognised ID retained after a config edit. */
    public synchronized Result remove(UUID player, String rankId) {
        Objects.requireNonNull(player, "player");
        if (!readable) return Result.UNAVAILABLE;
        if (!Rank.validId(rankId) || rankId.equalsIgnoreCase("PLAYER")) return Result.NOT_ASSIGNED;
        Map<UUID, List<Assignment>> next = liveCopy(now());
        List<Assignment> playerRanks = new ArrayList<>(next.getOrDefault(player, List.of()));
        if (!playerRanks.removeIf(a -> a.rankId().equalsIgnoreCase(rankId))) return Result.NOT_ASSIGNED;
        if (playerRanks.isEmpty()) next.remove(player); else next.put(player, List.copyOf(playerRanks));
        return persist(next, player);
    }

    private Map<UUID, List<Assignment>> liveCopy(long now) {
        Map<UUID, List<Assignment>> next = new HashMap<>();
        assignments.forEach((id, list) -> {
            List<Assignment> live = list.stream().filter(a -> !a.expired(now)).toList();
            if (!live.isEmpty()) next.put(id, live);
        });
        return next;
    }

    private Result persist(Map<UUID, List<Assignment>> next, UUID player) {
        Properties data = new Properties();
        next.forEach((id, list) -> data.setProperty(id.toString(), list.stream()
                .map(a -> a.rankId() + "," + a.expiresAt()).collect(java.util.stream.Collectors.joining(";"))));
        Path temp = null;
        try {
            Path directory = file.getParent();
            Files.createDirectories(directory);
            temp = Files.createTempFile(directory, ".ranks-", ".tmp");
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE);
                    OutputStream out = Channels.newOutputStream(channel)) {
                data.store(out, "Veltryx ranks; UUID=RANK,expiryMillis[;RANK,expiryMillis] (-1 = permanent)");
                out.flush(); channel.force(true);
            }
            try { Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ex) { Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING); }
            assignments.clear(); assignments.putAll(next);
            return Result.SAVED;
        } catch (IOException | SecurityException ex) {
            logger.log(Level.SEVERE, "Could not save ranks for " + player + " to " + file, ex);
            return Result.UNAVAILABLE;
        } finally {
            if (temp != null) try { Files.deleteIfExists(temp); }
            catch (IOException | SecurityException ignored) { /* operation logged above */ }
        }
    }

    private long now() { return Math.max(0L, clock.getAsLong()); }
}
