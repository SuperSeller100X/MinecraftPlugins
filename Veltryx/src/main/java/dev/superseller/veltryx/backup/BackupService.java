package dev.superseller.veltryx.backup;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.FileVisitResult;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Copies files under the server working directory to a ZIP on a dedicated
 * worker. This is a live file copy, not a filesystem or database snapshot.
 */
public final class BackupService implements AutoCloseable {
    public static final String ARCHIVE_NAME = "backup.zip";
    public static final String PREVIOUS_NAME = "backup.previous.zip";
    public static final long DEFAULT_MIN_FREE_BYTES = 512L * 1024 * 1024;
    private static final String LOCK_NAME = ".veltryx-backup.lock";
    private static final String TEMP_PREFIX = ".veltryx-backup-";
    private static final String TEMP_SUFFIX = ".tmp";
    private static final int BUFFER_SIZE = 64 * 1024;
    private static final long SPACE_CHECK_BYTES = 8L * 1024 * 1024;
    private static final int SPACE_CHECK_ENTRIES = 128;
    private static final int MAX_CHANGED_FILE_LOGS = 10;

    public enum Start { STARTED, BUSY, CLOSED }

    /** Changed files are a warning, not a guarantee that other files were consistent. */
    public record Result(Path archive, Path previous, long files, long changedFiles) { }

    /** The best-effort destination disk reserve was reached. */
    public static final class LowSpaceException extends IOException {
        private static final long serialVersionUID = 1L;
        private LowSpaceException(long usable, long minimum) {
            super("Backup destination reports " + usable + " usable bytes, below the configured minimum of "
                    + minimum + " bytes (or free space could not be determined). Choose another folder or adjust backup.min-free-mb.");
        }
    }

    @FunctionalInterface
    interface AtomicMover {
        void move(Path source, Path target) throws IOException;
    }

    @FunctionalInterface
    interface InputOpener {
        InputStream open(Path path) throws IOException;
    }

    @FunctionalInterface
    interface FreeSpace {
        long usableBytes(Path directory) throws IOException;
    }

    private final Path serverRoot;
    private final Path defaultFolder;
    private final Logger logger;
    private final ExecutorService worker;
    private final AtomicMover mover;
    private final InputOpener opener;
    private final FreeSpace freeSpace;
    private final Object gate = new Object();
    private volatile boolean closed;
    private boolean running;
    private Future<?> active;

    public BackupService(Path serverRoot, Path defaultFolder, Logger logger) {
        this(serverRoot, defaultFolder, logger, Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "Veltryx-Backup");
            thread.setDaemon(true);
            return thread;
        }), BackupService::moveAtomically);
    }

    // The executor and mover can be controlled by deterministic offline tests.
    BackupService(Path serverRoot, Path defaultFolder, Logger logger,
                  ExecutorService worker, AtomicMover mover) {
        this(serverRoot, defaultFolder, logger, worker, mover,
                path -> Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS));
    }

    BackupService(Path serverRoot, Path defaultFolder, Logger logger,
                  ExecutorService worker, AtomicMover mover, InputOpener opener) {
        this(serverRoot, defaultFolder, logger, worker, mover, opener, path -> path.toFile().getUsableSpace());
    }

    BackupService(Path serverRoot, Path defaultFolder, Logger logger, ExecutorService worker,
                  AtomicMover mover, InputOpener opener, FreeSpace freeSpace) {
        this.serverRoot = Objects.requireNonNull(serverRoot, "serverRoot").toAbsolutePath().normalize();
        Path folder = Objects.requireNonNull(defaultFolder, "defaultFolder");
        this.defaultFolder = (folder.isAbsolute() ? folder : this.serverRoot.resolve(folder)).normalize();
        this.logger = Objects.requireNonNull(logger, "logger");
        this.worker = Objects.requireNonNull(worker, "worker");
        this.mover = Objects.requireNonNull(mover, "mover");
        this.opener = Objects.requireNonNull(opener, "opener");
        this.freeSpace = Objects.requireNonNull(freeSpace, "freeSpace");
    }

    /** The settings are snapshotted at invocation; completion runs on the backup worker. */
    public Start start(String configuredFolder, BiConsumer<Result, Throwable> completion) {
        return start(configuredFolder, DEFAULT_MIN_FREE_BYTES, completion);
    }

    public Start start(String configuredFolder, long minimumFreeBytes, BiConsumer<Result, Throwable> completion) {
        if (minimumFreeBytes < 0) throw new IllegalArgumentException("minimumFreeBytes must not be negative");
        Objects.requireNonNull(completion, "completion");
        synchronized (gate) {
            if (closed) return Start.CLOSED;
            if (running) return Start.BUSY;
            running = true;
            try {
                active = worker.submit(() -> runBackup(configuredFolder, minimumFreeBytes, completion));
                return Start.STARTED;
            } catch (RejectedExecutionException ex) {
                running = false;
                logger.log(Level.WARNING, "Could not start the backup worker", ex);
                return Start.CLOSED;
            }
        }
    }

    private void runBackup(String configuredFolder, long minimumFreeBytes, BiConsumer<Result, Throwable> completion) {
        Result result = null;
        Throwable failure = null;
        try {
            result = createBackup(configuredFolder, minimumFreeBytes);
            logger.info("Live backup created at " + result.archive() + " (" + result.files()
                    + " files; " + result.changedFiles() + " changed while being read)."
                    + " A live ZIP is not a consistent server snapshot.");
            if (result.previous() != null) logger.info("Previous backup retained at " + result.previous());
        } catch (Exception ex) {
            failure = ex;
            if (closed || Thread.currentThread().isInterrupted()) {
                logger.info("Backup cancelled because Veltryx is stopping.");
            } else {
                logger.log(Level.SEVERE, "Backup failed; inspect the archive and any retained temporary file", ex);
            }
        } finally {
            synchronized (gate) {
                running = false;
                active = null;
            }
        }
        if (!closed) {
            try { completion.accept(result, failure); }
            catch (RuntimeException ex) { logger.log(Level.WARNING, "Could not report backup result", ex); }
        }
    }

    private Result createBackup(String configuredFolder, long minimumFreeBytes) throws IOException {
        checkCancelled();
        Path root = serverRoot.toRealPath();
        if (!Files.isDirectory(root)) throw new IOException("Server working directory is not a directory: " + root);
        Path folder = configuredFolder == null || configuredFolder.isBlank()
                ? defaultFolder : Path.of(configuredFolder);
        if (!folder.isAbsolute()) folder = root.resolve(folder);
        Files.createDirectories(folder);
        Path directory = folder.toRealPath();
        if (!Files.isDirectory(directory)) throw new IOException("Backup destination is not a directory: " + directory);
        Path target = directory.resolve(ARCHIVE_NAME);
        Path previous = directory.resolve(PREVIOUS_NAME);
        Path lockPath = directory.resolve(LOCK_NAME);
        checkRegularOrAbsent(target);
        checkRegularOrAbsent(previous);
        checkRegularOrAbsent(lockPath);
        SpaceBudget space = new SpaceBudget(directory, minimumFreeBytes, freeSpace);
        space.checkNow();

        // A stable sidecar lock also prevents another Veltryx process using the
        // same destination while backup.zip is being replaced. Never delete the
        // lock file: deleting a locked inode can let a second process bypass it.
        try (FileChannel lockChannel = FileChannel.open(lockPath, StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             FileLock ignored = tryLock(lockChannel, lockPath)) {
            checkCancelled();
            Path temporary = Files.createTempFile(directory, TEMP_PREFIX, TEMP_SUFFIX);
            boolean complete = false;
            boolean published = false;
            try {
                Counts counts = writeArchive(root, directory, target, previous, lockPath, temporary, space);
                complete = true;
                Path prior = publish(temporary, target, previous);
                published = true;
                return new Result(target, prior, counts.files, counts.changed);
            } finally {
                if (!published && Files.exists(temporary, LinkOption.NOFOLLOW_LINKS)) {
                    if (complete && !closed && !Thread.currentThread().isInterrupted()) {
                        // It is a complete ZIP. Preserve it for manual recovery if
                        // a rename failed or had an indeterminate outcome.
                        logger.warning("Completed temporary backup retained at " + temporary);
                    } else {
                        try { Files.deleteIfExists(temporary); }
                        catch (IOException ex) { logger.log(Level.WARNING, "Could not remove incomplete backup " + temporary, ex); }
                    }
                }
            }
        }
    }

    private Counts writeArchive(Path root, Path directory, Path target, Path previous,
                                Path lockPath, Path temporary, SpaceBudget space) throws IOException {
        Counts counts = new Counts();
        byte[] buffer = new byte[BUFFER_SIZE];
        try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING, LinkOption.NOFOLLOW_LINKS);
             ZipOutputStream zip = new ZipOutputStream(Channels.newOutputStream(channel))) {
            zip.setLevel(Deflater.BEST_SPEED);
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                    checkCancelled();
                    if (!dir.equals(root)) {
                        space.entry();
                        ZipEntry entry = new ZipEntry(entryName(root, dir) + "/");
                        entry.setLastModifiedTime(attrs.lastModifiedTime());
                        zip.putNextEntry(entry);
                        zip.closeEntry();
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    checkCancelled();
                    if (excluded(file, directory, target, previous, lockPath, temporary)) return FileVisitResult.CONTINUE;
                    String name = entryName(root, file);
                    if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                        throw new IOException("Cannot back up a symbolic link or special file: " + name
                                + ". Back it up separately with an offline backup tool.");
                    }
                    // Minecraft holds a world session.lock while running. It is
                    // transient, not world data, and cannot be read on Windows
                    // with an exclusive lock. Other files named session.lock
                    // are still copied unless their directory looks like a world.
                    if (file.getFileName().toString().equals("session.lock")
                            && Files.isRegularFile(file.resolveSibling("level.dat"), LinkOption.NOFOLLOW_LINKS)) {
                        return FileVisitResult.CONTINUE;
                    }
                    space.entry();
                    ZipEntry entry = new ZipEntry(name);
                    entry.setLastModifiedTime(attrs.lastModifiedTime());
                    zip.putNextEntry(entry);
                    long remaining = attrs.size();
                    try (InputStream input = opener.open(file)) {
                        while (remaining > 0) {
                            checkCancelled();
                            int count = input.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                            if (count < 0) throw new IOException("File became shorter during backup: " + name);
                            if (count == 0) continue;
                            zip.write(buffer, 0, count);
                            space.bytes(count);
                            remaining -= count;
                        }
                    }
                    zip.closeEntry();
                    BasicFileAttributes after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!after.isRegularFile() || (attrs.fileKey() != null && after.fileKey() != null
                            && !attrs.fileKey().equals(after.fileKey()))) {
                        throw new IOException("File was replaced during backup: " + name);
                    }
                    if (attrs.size() != after.size() || !attrs.lastModifiedTime().equals(after.lastModifiedTime())) {
                        counts.changed++;
                        if (counts.changed <= MAX_CHANGED_FILE_LOGS) {
                            logger.warning("File changed while being read for the live backup: " + name);
                        }
                    }
                    counts.files++;
                    return FileVisitResult.CONTINUE;
                }

                @Override public FileVisitResult visitFileFailed(Path file, IOException failure) throws IOException {
                    throw new IOException("Could not read " + file + " during backup", failure);
                }
            });
            checkCancelled();
            zip.finish();
            zip.flush();
            space.checkNow();
            channel.force(true);
        }
        return counts;
    }

    private Path publish(Path temporary, Path target, Path previous) throws IOException {
        // close() cannot race the final publication. An interrupted backup
        // never deliberately replaces a completed archive during shutdown.
        synchronized (gate) {
            checkCancelled();
            checkRegularOrAbsent(target);
            checkRegularOrAbsent(previous);
            boolean rotated = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
            if (rotated) mover.move(target, previous);
            try {
                mover.move(temporary, target);
            } catch (IOException | RuntimeException failure) {
                if (rotated && !Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
                    try { mover.move(previous, target); }
                    catch (IOException | RuntimeException rollback) { failure.addSuppressed(rollback); }
                }
                throw failure;
            }
            forceDirectoryBestEffort(target.getParent());
            return Files.exists(previous, LinkOption.NOFOLLOW_LINKS) ? previous : null;
        }
    }

    private static void moveAtomically(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException ex) {
            throw new IOException("Backup destination must support atomic moves; choose another folder", ex);
        }
    }

    private static void forceDirectoryBestEffort(Path directory) {
        // Not every supported filesystem permits opening or syncing directories.
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) { channel.force(true); }
        catch (IOException | UnsupportedOperationException | SecurityException ignored) { }
    }

    private static FileLock tryLock(FileChannel channel, Path path) throws IOException {
        try {
            FileLock lock = channel.tryLock();
            if (lock == null) throw new IOException("Another backup is using " + path.getParent());
            return lock;
        } catch (OverlappingFileLockException ex) {
            throw new IOException("Another backup is using " + path.getParent(), ex);
        }
    }

    private static void checkRegularOrAbsent(Path path) throws IOException {
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Backup path is not a regular file: " + path);
        }
    }

    private static boolean excluded(Path file, Path directory, Path target, Path previous,
                                    Path lockPath, Path temporary) {
        if (file.equals(target) || file.equals(previous) || file.equals(lockPath) || file.equals(temporary)) return true;
        String name = file.getFileName().toString();
        return directory.equals(file.getParent()) && name.startsWith(TEMP_PREFIX) && name.endsWith(TEMP_SUFFIX);
    }

    private static String entryName(Path root, Path path) throws IOException {
        Path relative = root.relativize(path);
        for (Path part : relative) {
            String name = part.toString();
            if (name.equals(".") || name.equals("..") || name.indexOf('\\') >= 0) {
                throw new IOException("Cannot safely archive this path: " + relative);
            }
        }
        return relative.toString().replace(path.getFileSystem().getSeparator(), "/");
    }

    private void checkCancelled() throws InterruptedIOException {
        if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedIOException("Backup cancelled");
    }

    @Override public void close() {
        synchronized (gate) {
            closed = true;
            if (active != null) active.cancel(true);
            worker.shutdownNow();
        }
    }

    /** Best-effort guard against filling the destination disk while the server is running. */
    private static final class SpaceBudget {
        private final Path directory;
        private final long minimum;
        private final FreeSpace freeSpace;
        private long bytes;
        private int entries;
        SpaceBudget(Path directory, long minimum, FreeSpace freeSpace) {
            this.directory = directory;
            this.minimum = minimum;
            this.freeSpace = freeSpace;
        }
        void entry() throws IOException {
            if (++entries >= SPACE_CHECK_ENTRIES) checkNow();
        }
        void bytes(int count) throws IOException {
            bytes += count;
            if (bytes >= SPACE_CHECK_BYTES) checkNow();
        }
        void checkNow() throws IOException {
            if (minimum != 0) {
                // File.getUsableSpace uses the directory's filesystem directly;
                // Files.getFileStore can fail in otherwise usable chroots.
                // Zero also means the JVM could not determine the space.
                long usable = freeSpace.usableBytes(directory);
                if (usable < minimum) throw new LowSpaceException(usable, minimum);
            }
            bytes = 0;
            entries = 0;
        }
    }

    private static final class Counts { long files; long changed; }
}
