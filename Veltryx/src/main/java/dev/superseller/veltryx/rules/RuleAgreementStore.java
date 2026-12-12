package dev.superseller.veltryx.rules;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.HashSet;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Write-through agreement records, independent of the configured economy backend.
 * A UUID is published in memory only after the complete replacement file is saved.
 */
public final class RuleAgreementStore {
    public enum Result { SAVED, ALREADY_AGREED, FAILED }

    private final Path file;
    private final Logger logger;
    private final Set<UUID> agreed = ConcurrentHashMap.newKeySet();
    // Do not overwrite a file we could not read or validate at startup.
    private boolean readable;

    public RuleAgreementStore(Path file, Logger logger) {
        this.file = Objects.requireNonNull(file, "file").toAbsolutePath();
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    /** Call once before exposing the store to listeners and commands. */
    public synchronized void load() {
        agreed.clear();
        readable = false;
        Properties data = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            data.load(in);
            Set<UUID> loaded = new HashSet<>();
            for (String key : data.stringPropertyNames()) {
                UUID id = UUID.fromString(key);
                if (!id.toString().equals(key) || !"true".equals(data.getProperty(key))) {
                    throw new IllegalArgumentException("Invalid agreement entry: " + key);
                }
                loaded.add(id);
            }
            agreed.addAll(loaded);
            readable = true;
        } catch (NoSuchFileException e) {
            // A new installation starts with no accepted players, including existing players.
            readable = true;
        } catch (IOException | IllegalArgumentException | SecurityException e) {
            logger.log(Level.SEVERE, "Could not read or validate " + file
                    + "; rules agreements are locked until the file is repaired and Veltryx restarted", e);
        }
    }

    /** Wait for in-flight writes and reject new ones before a hot unload/re-enable. */
    public synchronized void close() {
        readable = false;
    }

    /** Thread-safe for event handlers, including asynchronous chat. */
    public boolean hasAgreed(UUID player) {
        return agreed.contains(player);
    }

    /**
     * Save on the calling player's thread. Serializing writes prevents concurrent
     * Folia regions from replacing one another's records. Failure leaves this
     * player gated and does not disturb previously published agreements.
     */
    public synchronized Result agree(UUID player) {
        Objects.requireNonNull(player, "player");
        if (!readable) return Result.FAILED;
        if (agreed.contains(player)) return Result.ALREADY_AGREED;

        Properties data = new Properties();
        agreed.forEach(id -> data.setProperty(id.toString(), "true"));
        data.setProperty(player.toString(), "true");
        Path temp = null;
        try {
            Path directory = file.getParent();
            Files.createDirectories(directory);
            temp = Files.createTempFile(directory, ".rules-agreements-", ".tmp");
            try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE);
                    OutputStream out = java.nio.channels.Channels.newOutputStream(channel)) {
                data.store(out, "Veltryx rules agreements; keep this file in server backups");
                out.flush();
                channel.force(true);
            }
            try {
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                // If interrupted on a filesystem without atomic replacement, a missing or
                // malformed file fails closed on the next startup rather than granting access.
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
            agreed.add(player);
            return Result.SAVED;
        } catch (IOException | SecurityException e) {
            logger.log(Level.SEVERE, "Could not save rules agreement for " + player + " to " + file, e);
            return Result.FAILED;
        } finally {
            if (temp != null) {
                try { Files.deleteIfExists(temp); }
                catch (IOException | SecurityException ignored) { /* logged by the failing operation */ }
            }
        }
    }
}
