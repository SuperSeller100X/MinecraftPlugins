package dev.superseller.veltryx.storage;

import dev.superseller.veltryx.model.Account;
import dev.superseller.veltryx.model.Bounty;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

/** Fail-closed, write-through economy file and its previous-state recovery copy. */
final class EconomyFile {
    private final Path folder, target, pending, backup, backupPending;
    private final Logger logger;
    private final Replacer replacer;
    private byte[] expectedDigest; // null only when the primary did not exist at load/commit
    private byte[] expectedBackupDigest;
    private boolean loaded, unsafe, warnedDirectorySync;

    @FunctionalInterface
    interface Replacer { void replace(Path from, Path to) throws IOException; }

    EconomyFile(Path folder, Logger logger) {
        this(folder, logger, (from, to) -> Files.move(from, to,
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING));
    }

    // Inject the rename operation in tests, including a move which reports an
    // error after taking effect. Production always requires an atomic rename.
    EconomyFile(Path folder, Logger logger, Replacer replacer) {
        this.folder = folder;
        this.logger = logger;
        this.replacer = replacer;
        target = folder.resolve("economy.yml");
        pending = folder.resolve("economy.yml.tmp");
        backup = folder.resolve("economy.yml.vx-backup");
        backupPending = folder.resolve("economy.yml.vx-backup.tmp");
    }

    EconomyYamlCodec.Snapshot load() {
        loaded = false;
        unsafe = false;
        try {
            Files.createDirectories(folder);
            byte[] bytes = readRegularOrNull(target);
            if (bytes == null) {
                List<String> candidates = candidates();
                if (!candidates.isEmpty()) throw new IllegalStateException(
                        "economy.yml is missing, but possible recovery files exist: " + candidates);
                expectedDigest = null;
                expectedBackupDigest = null;
                loaded = true;
                return new EconomyYamlCodec.Snapshot(Map.of(), Map.of());
            }
            EconomyYamlCodec.Snapshot snapshot = EconomyYamlCodec.parse(bytes);
            byte[] backupBytes = readRegularOrNull(backup);
            if (backupBytes != null) {
                try { EconomyYamlCodec.parse(backupBytes); }
                catch (RuntimeException ex) { throw new IllegalStateException("Invalid economy.yml.vx-backup; "
                        + "preserve it and review both economy files while stopped", ex); }
            }
            expectedDigest = digest(bytes);
            expectedBackupDigest = backupBytes == null ? null : digest(backupBytes);
            loaded = true;
            if (exists(pending) || exists(backupPending)) {
                logger.severe("An economy temporary file already exists. It was NOT replayed or overwritten; "
                        + "economy writes will fail until an administrator stops the server and reviews it. "
                        + "A temporary file may contain an uncommitted transaction.");
            } else if (backupBytes == null) {
                // Protect an existing pre-0.8.2 economy immediately, even if
                // no account changes occur before the next restart.
                seedFirstBackup(verifiedPrimary());
            }
            return snapshot;
        } catch (IOException | RuntimeException ex) {
            reportRecovery();
            throw new IllegalStateException("Could not read economy.yml safely. Stop the server, back up the "
                    + "entire Veltryx data folder, and review a known-good backup before restoring; no balances "
                    + "were reset. See the Veltryx storage recovery instructions.", ex);
        }
    }

    void requireSafe() {
        if (!loaded || unsafe) throw new IllegalStateException("Economy data is unavailable or its disk state "
                + "is uncertain. Stop the server, back up the Veltryx folder, and reconcile the files.");
    }

    void save(Map<UUID, Account> accounts, Map<UUID, Bounty> bounties) {
        requireSafe();
        try {
            byte[] before = verifiedPrimary();
            // Never truncate a leftover staging file: it may be the only
            // surviving evidence of an interrupted or uncommitted write.
            if (exists(pending) || exists(backupPending)) throw new IOException(
                    "Existing economy temporary file requires administrator review");
            byte[] next = serialize(accounts, bounties);
            if (Arrays.equals(before, next)) return;
            if (before != null) requireReplaceableBackup();
            writeNewForced(pending, next);
            if (before != null) {
                writeNewForced(backupPending, before);
                // Check again immediately before rotation, preserving a backup
                // that was externally changed while the new file was staged.
                requireReplaceableBackup();
                replacer.replace(backupPending, backup);
                expectedBackupDigest = digest(before);
                syncDirectory();
            }
            // Don't replace an externally changed or damaged primary. This
            // detects unexpected edits while the server is running; it cannot
            // make concurrent use by multiple server processes safe.
            verifiedPrimary();
            try {
                replacer.replace(pending, target);
            } catch (IOException | RuntimeException moveFailure) {
                resolveMoveFailure(before, next, moveFailure);
                return;
            }
            expectedDigest = digest(next);
            syncDirectory();
            if (before == null) seedFirstBackup(next);
        } catch (IOException ex) {
            throw new IllegalStateException("Could not persist economy atomically. Existing economy and "
                    + "temporary files were not reset; stop the server and inspect the storage files.", ex);
        }
    }

    /** A rename may have succeeded even if the filesystem reported an error. */
    private void resolveMoveFailure(byte[] before, byte[] next, Exception failure) {
        final byte[] actual;
        try { actual = readRegularOrNull(target); }
        catch (IOException | RuntimeException inspectFailure) {
            failure.addSuppressed(inspectFailure);
            throw uncertain(failure);
        }
        if (Arrays.equals(actual, next)) {
            expectedDigest = digest(next);
            logger.log(Level.SEVERE, "Economy rename reported an error but the primary contains the new "
                    + "complete snapshot. Treat durability as uncertain; stop and back up/reconcile before "
                    + "continuing if storage errors persist.", failure);
            syncDirectory();
            if (before == null) seedFirstBackup(next);
            return;
        }
        if (Arrays.equals(actual, before)) throw new IllegalStateException(
                "Economy rename failed before publishing the update; pending files were preserved", failure);
        throw uncertain(failure);
    }

    private IllegalStateException uncertain(Exception failure) {
        unsafe = true;
        logger.log(Level.SEVERE, "Economy rename outcome is uncertain; further economy access is blocked. "
                + "Stop the server, back up the data folder, and reconcile the files before restarting.", failure);
        return new IllegalStateException("Economy rename outcome is uncertain. Further economy access is "
                + "blocked; stop the server, back up all files, and reconcile them before restarting.", failure);
    }

    private byte[] verifiedPrimary() {
        try {
            byte[] actual = readRegularOrNull(target);
            if ((expectedDigest == null && actual == null)
                    || (expectedDigest != null && actual != null && Arrays.equals(expectedDigest, digest(actual)))) {
                return actual;
            }
        } catch (IOException | RuntimeException ex) {
            unsafe = true;
            logger.log(Level.SEVERE, "Cannot verify economy.yml on disk; further economy access is blocked. "
                    + "Stop the server and back up the data folder.", ex);
            throw new IllegalStateException("Cannot verify economy.yml on disk; further economy access is "
                    + "blocked. Stop the server and back up the data folder.", ex);
        }
        unsafe = true;
        logger.severe("economy.yml changed or disappeared while the server was running; further economy "
                + "access is blocked. Stop the server and back up the data folder.");
        throw new IllegalStateException("economy.yml changed or disappeared while the server was running; "
                + "further economy access is blocked. Stop the server and back up the data folder.");
    }

    private byte[] serialize(Map<UUID, Account> accounts, Map<UUID, Bounty> bounties) {
        YamlConfiguration yaml = new YamlConfiguration();
        accounts.values().stream().sorted(Comparator.comparing(a -> a.uuid().toString())).forEach(account -> {
            String path = account.uuid().toString();
            yaml.set(path + ".name", account.name() == null ? "?" : account.name());
            yaml.set(path + ".balance", account.balanceExact().toString());
        });
        bounties.values().stream().sorted(Comparator.comparing(b -> b.target().toString())).forEach(bounty -> {
            String path = "_bounties." + bounty.target();
            yaml.set(path + ".name", bounty.targetName());
            yaml.set(path + ".amount", bounty.amount().toString());
        });
        String text = yaml.saveToString();
        if (text.isBlank()) text = "{}\n";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        EconomyYamlCodec.Snapshot roundTrip = EconomyYamlCodec.parse(bytes);
        if (roundTrip.accounts().size() != accounts.size() || !roundTrip.bounties().equals(bounties))
            throw new IllegalStateException("Refusing an economy serialization that does not round-trip");
        for (Account account : accounts.values()) {
            Account normalized = new Account(account.uuid(), account.name() == null ? "?" : account.name(), account.balanceExact());
            if (!normalized.equals(roundTrip.accounts().get(account.uuid())))
                throw new IllegalStateException("Refusing an economy account that does not round-trip: " + account.uuid());
        }
        return bytes;
    }

    private void seedFirstBackup(byte[] bytes) {
        try {
            requireReplaceableBackup();
            writeNewForced(backupPending, bytes);
            requireReplaceableBackup();
            replacer.replace(backupPending, backup);
            expectedBackupDigest = digest(bytes);
            syncDirectory();
        } catch (IOException | RuntimeException ex) {
            // The primary has already been committed. Reporting a transaction
            // failure here would incorrectly roll back the in-memory balance.
            logger.log(Level.SEVERE, "The first economy snapshot was committed, but its recovery copy could "
                    + "not be made. Stop the server and back up the data folder; review any temporary file.", ex);
        }
    }

    private void requireReplaceableBackup() throws IOException {
        byte[] existing = readRegularOrNull(backup);
        // Reading also refuses directories and symbolic links. Never erase a
        // recovery copy that appeared, disappeared or changed while running.
        if ((expectedBackupDigest == null && existing != null)
                || (expectedBackupDigest != null && (existing == null
                    || !Arrays.equals(expectedBackupDigest, digest(existing))))) {
            throw new IOException("Economy recovery copy changed while the server was running; review it while stopped");
        }
    }

    private static byte[] readRegularOrNull(Path path) throws IOException {
        try {
            BasicFileAttributes attrs = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attrs.isRegularFile()) throw new IOException("Not a regular file: " + path);
            return Files.readAllBytes(path);
        } catch (NoSuchFileException ex) { return null; }
    }

    private static boolean exists(Path path) throws IOException {
        try { Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); return true; }
        catch (NoSuchFileException ex) { return false; }
    }

    private static void writeNewForced(Path path, byte[] bytes) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
            ByteBuffer data = ByteBuffer.wrap(bytes);
            while (data.hasRemaining()) channel.write(data);
            channel.force(true);
        }
    }

    private void syncDirectory() {
        try (FileChannel directory = FileChannel.open(folder, StandardOpenOption.READ)) { directory.force(true); }
        catch (IOException | UnsupportedOperationException | SecurityException ex) {
            if (!warnedDirectorySync) {
                warnedDirectorySync = true;
                logger.log(Level.WARNING, "Could not force the economy directory to disk. Atomic rename alone "
                        + "does not guarantee power-loss durability; maintain independent backups.", ex);
            }
        }
    }

    private List<String> candidates() throws IOException {
        try (var entries = Files.list(folder)) {
            return entries.map(path -> path.getFileName().toString())
                    .filter(name -> name.startsWith("economy.yml.")).sorted().limit(20).toList();
        }
    }

    private void reportRecovery() {
        logger.severe("Economy startup was stopped without overwriting the primary. Do not strip NUL bytes, "
                + "delete the file, or start with empty balances. Back up the ENTIRE Veltryx folder while stopped.");
        try {
            List<String> paths = candidates();
            if (paths.isEmpty()) logger.severe("No local economy.yml.* recovery candidate was found; "
                    + "look for an independent server backup. Recovery is not guaranteed.");
            else logger.severe("Possible local recovery files (NOT automatically trusted or restored): " + paths
                    + ". They may be stale, incomplete, or uncommitted; compare and reconcile before restoring.");
        } catch (IOException | SecurityException ex) {
            logger.log(Level.WARNING, "Could not list possible economy recovery files", ex);
        }
    }

    private static byte[] digest(byte[] data) {
        try { return MessageDigest.getInstance("SHA-256").digest(data); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
