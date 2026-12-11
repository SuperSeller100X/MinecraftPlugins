package dev.superseller.veltryx.christmas;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Durable daily catch-up playtime and collectible give cooldowns. */
public final class ChristmasProgress {
    public static final long REQUIRED_MILLIS = 15 * 60_000L;
    public static final long GIVE_COOLDOWN_MILLIS = 10 * 60_000L;
    private record Day(LocalDate date, long millis) { }
    private record Key(UUID player, String collectible) { }
    private static final class Session {
        final Object connection;
        long nanos;
        Session(Object connection, long nanos) { this.connection = connection; this.nanos = nanos; }
    }
    private final Path path;
    private final ChristmasClock clock;
    private final LongSupplier nanos;
    private final Logger logger;
    private final Map<UUID, Day> days = new HashMap<>();
    private final Map<Key, Long> cooldowns = new HashMap<>();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private boolean readable, dirty;

    public ChristmasProgress(Path path, ChristmasClock clock, Logger logger) {
        this(path, clock, System::nanoTime, logger);
    }
    public ChristmasProgress(Path path, ChristmasClock clock, LongSupplier nanos, Logger logger) {
        this.path = path.toAbsolutePath(); this.clock = clock; this.nanos = nanos; this.logger = logger;
    }
    public synchronized void load() {
        readable = false; dirty = false; days.clear(); cooldowns.clear(); sessions.clear();
        Properties properties = new Properties() {
            @Override public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) throw new IllegalArgumentException("Duplicate progress key: " + key);
                return super.put(key, value);
            }
        };
        try (InputStream in = Files.newInputStream(path)) {
            properties.load(in);
            for (String key : properties.stringPropertyNames()) {
                String[] parts = key.split("\\.");
                if (parts.length == 2 && parts[0].equals("day")) {
                    UUID player = canonicalUuid(parts[1]); String[] value = properties.getProperty(key).split(",", -1);
                    if (value.length != 2) throw new IllegalArgumentException("Invalid daily playtime");
                    LocalDate date = LocalDate.parse(value[0]); long millis = Long.parseLong(value[1]);
                    if (millis < 0 || millis > REQUIRED_MILLIS) throw new IllegalArgumentException("Invalid daily duration");
                    days.put(player, new Day(date, millis));
                } else if (parts.length == 3 && parts[0].equals("cooldown") && parts[2].matches("[a-z0-9_]{1,32}")) {
                    UUID player = canonicalUuid(parts[1]); long until = Long.parseLong(properties.getProperty(key));
                    if (until < 0) throw new IllegalArgumentException("Invalid cooldown");
                    cooldowns.put(new Key(player, parts[2]), until);
                } else throw new IllegalArgumentException("Unexpected progress key: " + key);
            }
            readable = true;
        } catch (NoSuchFileException ex) { readable = true; }
        catch (Exception ex) { logger.log(Level.SEVERE, "Could not read Christmas progress; catch-up and collectible delivery are locked until repaired", ex); }
    }
    private static UUID canonicalUuid(String text) {
        UUID id = UUID.fromString(text);
        if (!id.toString().equals(text)) throw new IllegalArgumentException("Invalid UUID");
        return id;
    }
    public synchronized void joined(UUID player, Object connection) {
        if (!readable || player == null || connection == null) return;
        if (sessions.containsKey(player)) accrue(player);
        sessions.put(player, new Session(connection, nanos.getAsLong()));
    }
    public synchronized void quit(UUID player, Object connection) {
        Session session = sessions.get(player);
        if (session == null || session.connection != connection) return;
        accrue(player); sessions.remove(player); saveIfDirty();
    }
    /** Include only time actually online during today's Berlin calendar date. */
    public synchronized long todayMillis(UUID player) {
        if (!readable) return 0L;
        accrue(player);
        Day day = days.get(player);
        return day != null && day.date().equals(clock.today()) ? day.millis() : 0L;
    }
    private void accrue(UUID player) {
        Session session = sessions.get(player);
        if (session == null) return;
        long currentNanos = nanos.getAsLong(), elapsedNanos = currentNanos - session.nanos;
        session.nanos = currentNanos;
        if (elapsedNanos <= 0) return;
        Instant now = clock.instant(); LocalDate today = now.atZone(ChristmasClock.ZONE).toLocalDate();
        long sinceMidnight = Math.max(0L, Duration.between(today.atStartOfDay(ChristmasClock.ZONE).toInstant(), now).toMillis());
        long delta = Math.min(elapsedNanos / 1_000_000L, sinceMidnight);
        Day old = days.get(player);
        long before = old != null && old.date().equals(today) ? old.millis() : 0L;
        long after = Math.min(REQUIRED_MILLIS, before + Math.min(REQUIRED_MILLIS, delta));
        if (old == null || !old.date().equals(today) || after != before) {
            days.put(player, new Day(today, after)); dirty = true;
        }
    }
    public synchronized long cooldownLeft(UUID player, String id) {
        if (!readable) return Long.MAX_VALUE;
        long until = cooldowns.getOrDefault(new Key(player, id), 0L);
        return Math.max(0L, until - clock.instant().toEpochMilli());
    }
    /** Save the cooldown before issuing an item, so reconnects cannot bypass it. */
    public synchronized boolean beginGive(UUID player, String id) {
        if (!readable || player == null || id == null || !id.matches("[a-z0-9_]{1,32}") || cooldownLeft(player, id) > 0) return false;
        Key key = new Key(player, id); Long previous = cooldowns.get(key);
        long now = clock.instant().toEpochMilli();
        if (now < 0 || now > Long.MAX_VALUE - GIVE_COOLDOWN_MILLIS) return false;
        cooldowns.put(key, now + GIVE_COOLDOWN_MILLIS); dirty = true;
        if (saveIfDirty()) return true;
        if (previous == null) cooldowns.remove(key); else cooldowns.put(key, previous);
        return false;
    }
    /** Checkpoint live sessions; a crash can lose at most the most recent checkpoint interval. */
    public synchronized void checkpoint() {
        for (UUID id : sessions.keySet()) accrue(id);
        saveIfDirty();
    }
    public synchronized void close() {
        checkpoint(); sessions.clear(); readable = false;
    }
    public synchronized boolean available() { return readable; }
    private boolean saveIfDirty() {
        if (!readable) return false;
        if (!dirty) return true;
        Properties properties = new Properties();
        days.forEach((id, day) -> properties.setProperty("day." + id, day.date() + "," + day.millis()));
        cooldowns.forEach((key, until) -> properties.setProperty("cooldown." + key.player() + "." + key.collectible(), Long.toString(until)));
        Path temp = null;
        try {
            Files.createDirectories(path.getParent());
            temp = Files.createTempFile(path.getParent(), ".christmas-progress-", ".tmp");
            try (OutputStream out = Files.newOutputStream(temp)) { properties.store(out, "Veltryx Christmas playtime and collectible cooldowns"); }
            // Do not issue a new collectible if the cooldown cannot be atomically persisted.
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            dirty = false;
            return true;
        } catch (IOException | SecurityException ex) {
            logger.log(Level.SEVERE, "Could not save Christmas progress", ex);
            return false;
        } finally { if (temp != null) try { Files.deleteIfExists(temp); } catch (IOException ignored) { } }
    }
}
