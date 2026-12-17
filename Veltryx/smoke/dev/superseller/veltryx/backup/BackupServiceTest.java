package dev.superseller.veltryx.backup;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.YamlTextMerge;
import java.io.IOException;
import java.io.InputStream;
import java.io.FilterInputStream;
import java.io.InterruptedIOException;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.zip.ZipFile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** Real temporary-directory ZIP/rename tests and offline Bukkit command doubles. */
public final class BackupServiceTest {
    private static final Logger LOG = Logger.getLogger("backup-test");
    private static int passed;
    private record Outcome(BackupService.Result result, Throwable failure) { }

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path temp = Files.createTempDirectory("veltryx-backup-test-");
        try {
            defaultsAndRotation(temp.resolve("default-server"));
            worldSessionLocks(temp.resolve("world-lock-server"));
            configuredPaths(temp.resolve("path-server"), temp.resolve("outside"));
            failedInputAndLocks(temp.resolve("failure-server"));
            freeSpaceGuards(temp.resolve("space-server"));
            publicationFailures(temp.resolve("publish-server"), temp.resolve("rollback-server"));
            mutationAndInterrupt(temp.resolve("mutating-server"), temp.resolve("interrupt-server"));
            concurrentAndShutdown(temp.resolve("concurrent-server"));
            commandAccessAndFeedback(temp.resolve("command-server"));
            configurationDefaults();
        } finally {
            Bukkit.testScheduler = null;
            try (var paths = Files.walk(temp)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (IOException ex) { throw new RuntimeException(ex); }
                });
            }
        }
        System.out.println("Backup ZIP, safety and command tests: " + passed + " passed.");
    }

    private static void defaultsAndRotation(Path root) throws Exception {
        Path plugin = root.resolve("plugins/Veltryx");
        Files.createDirectories(plugin);
        Files.createDirectories(root.resolve("world/region"));
        Files.createDirectories(root.resolve("world/empty"));
        Files.createDirectories(root.resolve("plugins/another"));
        Files.writeString(root.resolve("server.properties"), "motd=first\n");
        byte[] world = new byte[]{0, 1, 2, 3, (byte) 255};
        Files.write(root.resolve("world/region/r.0.0.mca"), world);
        Files.writeString(plugin.resolve("config.yml"), "custom: yes\n");
        Files.writeString(root.resolve("plugins/another/backup.zip"), "unrelated archive");
        Path stale = plugin.resolve(".veltryx-backup-old.tmp");
        Files.writeString(stale, "recoverable previous temporary data");
        try (BackupService service = new BackupService(root, Path.of("plugins/Veltryx"), LOG)) {
            Outcome first = run(service, "");
            check("default backup succeeds", first.failure == null);
            Path target = plugin.resolve("backup.zip");
            eq("default destination is the actual plugin data directory", first.result.archive(), target.toRealPath());
            check("first backup has no previous archive", first.result.previous() == null);
            eq("all ordinary files are counted", first.result.files(), 4L);
            eq("static files report no changes", first.result.changedFiles(), 0L);
            check("stale reserved temporary file is retained", Files.readString(stale).startsWith("recoverable"));
            try (ZipFile zip = new ZipFile(target.toFile())) {
                eq("server properties are archived", entry(zip, "server.properties"), "motd=first\n");
                eq("Veltryx config is archived despite being beside the output", entry(zip, "plugins/Veltryx/config.yml"), "custom: yes\n");
                check("world bytes are archived exactly", Arrays.equals(bytes(zip, "world/region/r.0.0.mca"), world));
                check("empty directories are preserved", zip.getEntry("world/empty/") != null);
                eq("unrelated backup.zip elsewhere is included", entry(zip, "plugins/another/backup.zip"), "unrelated archive");
                check("archive does not include itself", zip.getEntry("plugins/Veltryx/backup.zip") == null);
                check("archive excludes the persistent lock file", zip.getEntry("plugins/Veltryx/.veltryx-backup.lock") == null);
                check("archive excludes reserved temporary files", zip.getEntry("plugins/Veltryx/.veltryx-backup-old.tmp") == null);
                check("archive has no staged file", zip.stream().noneMatch(e -> e.getName().contains(".veltryx-backup-")));
            }
            byte[] firstArchive = Files.readAllBytes(target);
            Files.writeString(root.resolve("server.properties"), "motd=second\n");
            Outcome second = run(service, "");
            check("second backup succeeds", second.failure == null);
            Path previous = plugin.resolve("backup.previous.zip");
            eq("previous archive is reported", second.result.previous(), previous);
            check("previous archive is retained byte for byte", Arrays.equals(firstArchive, Files.readAllBytes(previous)));
            try (ZipFile zip = new ZipFile(target.toFile())) {
                eq("replacement reflects new server contents", entry(zip, "server.properties"), "motd=second\n");
                check("new archive excludes the earlier ZIP", zip.getEntry("plugins/Veltryx/backup.previous.zip") == null);
                check("new archive excludes its own target", zip.getEntry("plugins/Veltryx/backup.zip") == null);
            }
            byte[] secondArchive = Files.readAllBytes(target);
            Files.writeString(root.resolve("server.properties"), "motd=third\n");
            Outcome third = run(service, "");
            check("third backup replaces an existing previous archive", third.failure == null);
            check("one previous archive is retained", Arrays.equals(secondArchive, Files.readAllBytes(previous)));
            try (ZipFile zip = new ZipFile(target.toFile())) {
                eq("third archive is the newest state", entry(zip, "server.properties"), "motd=third\n");
            }
        }
    }

    private static void worldSessionLocks(Path root) throws Exception {
        Path plugin = root.resolve("plugins/Veltryx"), world = root.resolve("world");
        Path worldLock = world.resolve("session.lock"), otherLock = root.resolve("plugins/other/session.lock");
        Files.createDirectories(plugin); Files.createDirectories(world); Files.createDirectories(otherLock.getParent());
        Files.writeString(world.resolve("level.dat"), "world data");
        Files.writeString(worldLock, "transient world lock");
        Files.writeString(otherLock, "ordinary plugin data");
        try (FileChannel channel = FileChannel.open(worldLock, StandardOpenOption.WRITE);
             FileLock ignored = channel.lock();
             BackupService service = new BackupService(root, plugin, LOG, Executors.newSingleThreadExecutor(),
                     BackupServiceTest::atomicMove, file -> {
                         if (file.equals(worldLock)) throw new IOException("world lock must not be opened");
                         return Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                     })) {
            Outcome outcome = run(service, "");
            check("a held Minecraft session lock does not prevent backup", outcome.failure == null);
            try (ZipFile zip = new ZipFile(outcome.result.archive().toFile())) {
                eq("world data is retained", entry(zip, "world/level.dat"), "world data");
                check("transient world session lock is omitted", zip.getEntry("world/session.lock") == null);
                eq("an unrelated session.lock is retained", entry(zip, "plugins/other/session.lock"), "ordinary plugin data");
            }
        }
        Files.delete(worldLock);
        boolean supportsSymlinks = true;
        try { Files.createSymbolicLink(worldLock, Path.of("level.dat")); }
        catch (IOException | UnsupportedOperationException | SecurityException ex) { supportsSymlinks = false; }
        if (supportsSymlinks) {
            byte[] before = Files.readAllBytes(plugin.resolve("backup.zip"));
            try (BackupService service = new BackupService(root, plugin, LOG)) {
                Outcome outcome = run(service, "");
                check("a session.lock symlink is rejected rather than silently skipped", outcome.failure != null);
                check("rejected world-lock symlink preserves the previous ZIP",
                        Arrays.equals(before, Files.readAllBytes(plugin.resolve("backup.zip"))));
            }
        }
    }

    private static void configuredPaths(Path root, Path outside) throws Exception {
        Files.createDirectories(root);
        Files.writeString(root.resolve("server.properties"), "motd=paths\n");
        try (BackupService service = new BackupService(root, root.resolve("plugins/Veltryx"), LOG)) {
            Outcome relative = run(service, "backups/nested");
            check("relative folder backup succeeds", relative.failure == null);
            eq("relative folder is resolved from server root", relative.result.archive(), root.resolve("backups/nested/backup.zip").toRealPath());
            try (ZipFile zip = new ZipFile(relative.result.archive().toFile())) {
                eq("relative destination ZIP contains server files", entry(zip, "server.properties"), "motd=paths\n");
                check("relative destination ZIP does not recurse", zip.getEntry("backups/nested/backup.zip") == null);
            }
            Outcome absolute = run(service, outside.toString());
            check("absolute destination succeeds", absolute.failure == null);
            eq("absolute folder is respected", absolute.result.archive(), outside.resolve("backup.zip").toRealPath());
            try (ZipFile zip = new ZipFile(absolute.result.archive().toFile())) {
                eq("external destination ZIP contains the server", entry(zip, "server.properties"), "motd=paths\n");
                check("other ZIPs under the server root are not silently omitted", zip.getEntry("backups/nested/backup.zip") != null);
            }
            byte[] existing = Files.readAllBytes(absolute.result.archive());
            Outcome invalid = run(service, "bad\u0000path");
            check("invalid folder is reported as failure", invalid.result == null && invalid.failure != null);
            check("failed folder does not change an existing backup", Arrays.equals(existing, Files.readAllBytes(absolute.result.archive())));
            Path notFolder = root.resolve("not-a-folder");
            Files.writeString(notFolder, "file");
            Outcome occupied = run(service, "not-a-folder");
            check("a file cannot be used as the destination folder", occupied.failure != null);
            eq("failed destination does not overwrite a file", Files.readString(notFolder), "file");
            check("a failure releases the in-flight guard", run(service, outside.toString()).failure == null);
        }
    }

    private static void failedInputAndLocks(Path root) throws Exception {
        Path plugin = root.resolve("plugins/Veltryx");
        Files.createDirectories(plugin);
        Files.writeString(root.resolve("server.properties"), "motd=old\n");
        try (BackupService service = new BackupService(root, plugin, LOG)) {
            Outcome good = run(service, "");
            check("precondition backup succeeds", good.failure == null);
            byte[] original = Files.readAllBytes(good.result.archive());
            Path link = root.resolve("linked-file");
            boolean supportsSymlinks = true;
            try { Files.createSymbolicLink(link, Path.of("server.properties")); }
            catch (IOException | UnsupportedOperationException | SecurityException ex) { supportsSymlinks = false; }
            if (supportsSymlinks) {
                Outcome rejected = run(service, "");
                check("symbolic links fail instead of being silently omitted", rejected.failure != null
                        && rejected.failure.getMessage().contains("symbolic link"));
                check("an incomplete ZIP never replaces the previous backup", Arrays.equals(original, Files.readAllBytes(good.result.archive())));
                check("failed traversal removes incomplete temporary ZIP", temporaries(plugin).isEmpty());
                Files.delete(link);
            }
            Path lockPath = plugin.resolve(".veltryx-backup.lock");
            try (FileChannel channel = FileChannel.open(lockPath, StandardOpenOption.WRITE);
                 FileLock ignored = channel.lock()) {
                Outcome locked = run(service, "");
                check("another backup holding the destination lock is rejected", locked.failure != null
                        && locked.failure.getMessage().contains("Another backup"));
                check("destination lock failure preserves prior backup", Arrays.equals(original, Files.readAllBytes(good.result.archive())));
            }
            check("backup works again after destination lock is released", run(service, "").failure == null);
        }
    }

    private static void freeSpaceGuards(Path root) throws Exception {
        Path plugin = root.resolve("plugins/Veltryx"); Files.createDirectories(plugin);
        Path source = root.resolve("large.bin"); Files.write(source, new byte[9 * 1024 * 1024]);
        byte[] previous = "previous backup".getBytes(StandardCharsets.UTF_8);
        Files.write(plugin.resolve("backup.zip"), previous);
        AtomicInteger checks = new AtomicInteger(), reads = new AtomicInteger();
        try (BackupService low = new BackupService(root, plugin, LOG, Executors.newSingleThreadExecutor(),
                BackupServiceTest::atomicMove, file -> { reads.incrementAndGet(); return Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS); },
                store -> { checks.incrementAndGet(); return 0L; })) {
            Outcome rejected = run(low, "", 1024L);
            check("low space is reported with a distinct error", rejected.failure instanceof BackupService.LowSpaceException);
            eq("free space is checked before reading files", reads.get(), 0);
            eq("initial free space is checked once", checks.get(), 1);
            check("low-space preflight preserves previous backup", Arrays.equals(previous, Files.readAllBytes(plugin.resolve("backup.zip"))));
            check("low-space preflight leaves no partial ZIP", temporaries(plugin).isEmpty());
        }
        checks.set(0); reads.set(0);
        try (BackupService fills = new BackupService(root, plugin, LOG, Executors.newSingleThreadExecutor(),
                BackupServiceTest::atomicMove, file -> { reads.incrementAndGet(); return Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS); },
                store -> checks.incrementAndGet() == 1 ? 10_000L : 0L)) {
            Outcome interrupted = run(fills, "", 1024L);
            check("falling free space interrupts an active ZIP", interrupted.failure instanceof BackupService.LowSpaceException && reads.get() > 0);
            eq("free space is rechecked during copying", checks.get(), 2);
            check("mid-copy space failure preserves prior backup", Arrays.equals(previous, Files.readAllBytes(plugin.resolve("backup.zip"))));
            check("mid-copy space failure removes incomplete staging", temporaries(plugin).isEmpty());
        }
        checks.set(0);
        try (BackupService disabled = new BackupService(root, plugin, LOG, Executors.newSingleThreadExecutor(),
                BackupServiceTest::atomicMove, file -> Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS),
                store -> { checks.incrementAndGet(); throw new IOException("probe must not be used"); })) {
            check("zero reserve permits a ZIP without a free-space probe", run(disabled, "", 0L).failure == null);
            eq("disabled free-space check is not called", checks.get(), 0);
        }
    }

    private static void publicationFailures(Path root, Path rollbackRoot) throws Exception {
        Path plugin = root.resolve("plugins/Veltryx");
        Files.createDirectories(plugin);
        Files.writeString(root.resolve("server.properties"), "old\n");
        byte[] old;
        try (BackupService normal = new BackupService(root, plugin, LOG)) {
            Outcome first = run(normal, "");
            check("publication fixture created", first.failure == null);
            old = Files.readAllBytes(first.result.archive());
        }
        Files.writeString(root.resolve("server.properties"), "new\n");
        AtomicInteger moves = new AtomicInteger();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (BackupService failing = new BackupService(root, plugin, LOG, executor, (from, to) -> {
            if (moves.incrementAndGet() == 2) throw new IOException("injected publication failure");
            atomicMove(from, to);
        })) {
            Outcome failure = run(failing, "");
            check("publication error is reported", failure.failure != null && failure.result == null);
            check("failed publish restores the previous primary", Arrays.equals(old, Files.readAllBytes(plugin.resolve("backup.zip"))));
            eq("rotation, failed publish and rollback were attempted", moves.get(), 3);
            List<Path> staged = temporaries(plugin);
            eq("complete staged ZIP is kept after publication failure", staged.size(), 1);
            try (ZipFile zip = new ZipFile(staged.get(0).toFile())) {
                eq("retained staged ZIP has the new content", entry(zip, "server.properties"), "new\n");
                check("retained staged ZIP did not include prior backup", zip.getEntry("plugins/Veltryx/backup.zip") == null);
            }
        }
        try (BackupService retry = new BackupService(root, plugin, LOG)) {
            Outcome recovered = run(retry, "");
            check("a later retry succeeds", recovered.failure == null);
            check("retry retains the previously successful archive", Arrays.equals(old, Files.readAllBytes(plugin.resolve("backup.previous.zip"))));
            try (ZipFile zip = new ZipFile(recovered.result.archive().toFile())) {
                check("retry excludes retained staging files", zip.stream().noneMatch(e -> e.getName().contains(".veltryx-backup-")));
            }
        }

        Path rollbackPlugin = rollbackRoot.resolve("plugins/Veltryx");
        Files.createDirectories(rollbackPlugin);
        Files.writeString(rollbackRoot.resolve("server.properties"), "content\n");
        byte[] prior = "irreplaceable prior backup".getBytes(StandardCharsets.UTF_8);
        Files.write(rollbackPlugin.resolve("backup.zip"), prior);
        AtomicInteger failMoves = new AtomicInteger();
        try (BackupService failing = new BackupService(rollbackRoot, rollbackPlugin, LOG,
                Executors.newSingleThreadExecutor(), (from, to) -> {
                    if (failMoves.incrementAndGet() >= 2) throw new IOException("injected rename/rollback failure");
                    atomicMove(from, to);
                })) {
            Outcome failure = run(failing, "");
            check("failed rollback is reported", failure.failure != null && failure.failure.getSuppressed().length == 1);
            check("old backup remains recoverable under previous name", Arrays.equals(prior, Files.readAllBytes(rollbackPlugin.resolve("backup.previous.zip"))));
            check("new complete staged ZIP remains recoverable too", temporaries(rollbackPlugin).size() == 1);
        }
    }

    private static void mutationAndInterrupt(Path root, Path interruptRoot) throws Exception {
        Path plugin = root.resolve("plugins/Veltryx");
        Files.createDirectories(plugin);
        Path source = root.resolve("live.txt");
        Files.writeString(source, "original");
        try (BackupService appending = new BackupService(root, plugin, LOG, Executors.newSingleThreadExecutor(),
                BackupServiceTest::atomicMove, file -> {
                    InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                    if (!file.equals(source)) return input;
                    return new FilterInputStream(input) {
                        boolean changed;
                        @Override public int read(byte[] buffer, int off, int len) throws IOException {
                            int read = super.read(buffer, off, len);
                            if (!changed) { changed = true; Files.writeString(source, "-appended", StandardOpenOption.APPEND); }
                            return read;
                        }
                    };
                })) {
            Outcome changed = run(appending, "");
            check("a live file growing during read produces a warning", changed.failure == null && changed.result.changedFiles() == 1);
            try (ZipFile zip = new ZipFile(changed.result.archive().toFile())) {
                eq("a growing file is bounded to its starting size", entry(zip, "live.txt"), "original");
            }
            eq("source file remains otherwise untouched", Files.readString(source), "original-appended");
        }
        byte[] prior = Files.readAllBytes(plugin.resolve("backup.zip"));
        byte[] longFile = new byte[200_000]; Arrays.fill(longFile, (byte) 'a'); Files.write(source, longFile);
        try (BackupService truncating = new BackupService(root, plugin, LOG, Executors.newSingleThreadExecutor(),
                BackupServiceTest::atomicMove, file -> {
                    InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                    if (!file.equals(source)) return input;
                    return new FilterInputStream(input) {
                        boolean changed;
                        @Override public int read(byte[] buffer, int off, int len) throws IOException {
                            int read = super.read(buffer, off, len);
                            if (!changed) { changed = true; Files.writeString(source, "x", StandardOpenOption.TRUNCATE_EXISTING); }
                            return read;
                        }
                    };
                })) {
            Outcome truncated = run(truncating, "");
            check("a file cut short while reading fails the backup", truncated.failure != null
                    && truncated.failure.getMessage().contains("shorter"));
            check("short read cannot replace the existing backup", Arrays.equals(prior, Files.readAllBytes(plugin.resolve("backup.zip"))));
            check("short read removes incomplete staging", temporaries(plugin).isEmpty());
        }

        Path interruptPlugin = interruptRoot.resolve("plugins/Veltryx");
        Files.createDirectories(interruptPlugin);
        Path waiting = interruptRoot.resolve("waiting.txt"); Files.writeString(waiting, "some content");
        byte[] old = "old backup".getBytes(StandardCharsets.UTF_8);
        Files.write(interruptPlugin.resolve("backup.zip"), old);
        CountDownLatch reading = new CountDownLatch(1), releaseRead = new CountDownLatch(1);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        BackupService interrupted = new BackupService(interruptRoot, interruptPlugin, LOG, executor,
                BackupServiceTest::atomicMove, file -> {
                    InputStream input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS);
                    if (!file.equals(waiting)) return input;
                    return new FilterInputStream(input) {
                        @Override public int read(byte[] buffer, int off, int len) throws IOException {
                            reading.countDown();
                            try { releaseRead.await(); }
                            catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new InterruptedIOException("injected shutdown"); }
                            return super.read(buffer, off, len);
                        }
                    };
                });
        try {
            CompletableFuture<Outcome> callback = new CompletableFuture<>();
            eq("interrupt fixture starts", interrupted.start("", (r, f) -> callback.complete(new Outcome(r, f))), BackupService.Start.STARTED);
            check("backup is actively reading before shutdown", reading.await(5, TimeUnit.SECONDS));
            interrupted.close();
            releaseRead.countDown();
            check("interrupted worker finishes", executor.awaitTermination(10, TimeUnit.SECONDS));
            check("shutdown keeps the previous archive intact", Arrays.equals(old, Files.readAllBytes(interruptPlugin.resolve("backup.zip"))));
            check("shutdown removes the incomplete staged ZIP", temporaries(interruptPlugin).isEmpty());
            check("shutdown does not send a stale completion", !callback.isDone());
        } finally {
            releaseRead.countDown(); interrupted.close();
        }
    }

    private static void concurrentAndShutdown(Path root) throws Exception {
        Files.createDirectories(root);
        Files.writeString(root.resolve("marker.txt"), "keep");
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        executor.submit(() -> { entered.countDown(); try { release.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } });
        check("blocking worker is ready", entered.await(5, TimeUnit.SECONDS));
        BackupService service = new BackupService(root, root.resolve("plugins/Veltryx"), LOG, executor, BackupServiceTest::atomicMove);
        ExecutorService callers = Executors.newFixedThreadPool(8);
        try {
            CountDownLatch go = new CountDownLatch(1);
            List<Future<BackupService.Start>> calls = new ArrayList<>();
            for (int i = 0; i < 16; i++) calls.add(callers.submit(() -> {
                go.await(); return service.start("", (result, failure) -> { });
            }));
            go.countDown();
            int started = 0, busy = 0;
            for (Future<BackupService.Start> call : calls) {
                BackupService.Start value = call.get(5, TimeUnit.SECONDS);
                if (value == BackupService.Start.STARTED) started++;
                if (value == BackupService.Start.BUSY) busy++;
            }
            eq("only one simultaneous command starts", started, 1);
            eq("all other simultaneous commands report busy", busy, 15);
            service.close();
            release.countDown();
            check("closed service cannot accept work", service.start("", (r, f) -> { }) == BackupService.Start.CLOSED);
            check("queued work was cancelled before touching the server", !Files.exists(root.resolve("plugins/Veltryx/backup.zip")));
        } finally {
            service.close(); release.countDown(); callers.shutdownNow();
        }
    }

    private static void commandAccessAndFeedback(Path root) throws Exception {
        Path pluginFolder = root.resolve("plugins/Veltryx");
        Files.createDirectories(pluginFolder);
        Files.writeString(root.resolve("server.properties"), "motd=test\n");
        TestScheduler scheduler = new TestScheduler();
        Bukkit.testScheduler = scheduler;
        FakePlugin plugin = new FakePlugin(pluginFolder);
        PlatformScheduler.init(plugin);
        Messages messages = new Messages(plugin); messages.reload();
        YamlConfiguration yaml = new YamlConfiguration(); yaml.set("backup.folder", "chosen");
        VeltryxConfig config = new VeltryxConfig(yaml);
        ExecutorService executor = Executors.newSingleThreadExecutor();
        CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        executor.submit(() -> { entered.countDown(); try { release.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } });
        check("command worker is held", entered.await(5, TimeUnit.SECONDS));
        try (BackupService service = new BackupService(root, pluginFolder, LOG, executor, BackupServiceTest::atomicMove)) {
            BackupCommand command = new BackupCommand(service, config, messages);
            Command bukkitCommand = new Command() { };
            TestConsole nonOp = new TestConsole(false, true);
            command.onCommand(nonOp, bukkitCommand, "backup", new String[0]);
            check("permission grant does not let a non-operator start", nonOp.last().contains("permission"));
            PlayerDouble playerNonOp = new PlayerDouble(false, true);
            command.onCommand(playerNonOp.player, bukkitCommand, "backup", new String[0]);
            check("non-op player with permissions is denied", playerNonOp.last().contains("permission"));
            TestSender synthetic = new TestSender(true, true);
            command.onCommand(synthetic, bukkitCommand, "backup", new String[0]);
            check("synthetic non-console sender is rejected", synthetic.last().contains("permission"));
            TestConsole console = new TestConsole(true, false);
            command.onCommand(console, bukkitCommand, "backup", new String[]{"other-folder"});
            check("command arguments cannot change the destination", console.last().contains("Use /backup"));
            check("no backup was started by denied or invalid invocations", !Files.exists(root.resolve("chosen/backup.zip")));
            command.onCommand(console, bukkitCommand, "backup", new String[0]);
            check("operator console can start without an extra permission node", console.last().contains("Backup started"));
            check("initial message warns that the copy is live", console.last().contains("not a consistent"));
            command.onCommand(console, bukkitCommand, "backup", new String[0]);
            check("a second invocation reports busy", console.last().contains("already running"));
            TestRemote remote = new TestRemote(true, false);
            command.onCommand(remote, bukkitCommand, "backup", new String[0]);
            check("operator remote console is accepted but sees the active backup", remote.last().contains("already running"));
            TestRemote nonOpRemote = new TestRemote(false, true);
            command.onCommand(nonOpRemote, bukkitCommand, "backup", new String[0]);
            check("remote sender still needs operator status", nonOpRemote.last().contains("permission"));
            YamlConfiguration changed = new YamlConfiguration(); changed.set("backup.folder", "later"); config.reload(changed);
            release.countDown();
            Runnable reply = scheduler.tasks.poll(15, TimeUnit.SECONDS);
            check("completion is scheduled instead of sending on worker thread", reply != null);
            check("completion has not been delivered directly", !console.last().contains("Created"));
            reply.run();
            check("console receives completion", console.last().contains("Created"));
            check("folder is captured at invocation, not read during the job", Files.exists(root.resolve("chosen/backup.zip"))
                    && !Files.exists(root.resolve("later/backup.zip")));
            check("tab completion never exposes filesystem paths", command.onTabComplete(console, bukkitCommand, "backup", new String[]{""}).isEmpty());

            PlayerDouble op = new PlayerDouble(true, false);
            command.onCommand(op.player, bukkitCommand, "backup", new String[0]);
            check("operator player starts without a permission node", op.last().contains("Backup started"));
            Runnable playerReply = scheduler.tasks.poll(15, TimeUnit.SECONDS);
            check("player completion is scheduled", playerReply != null);
            playerReply.run();
            check("operator player receives the completion", op.messages.stream().anyMatch(m -> m.contains("Created")));
            command.onCommand(op.player, bukkitCommand, "backup", new String[0]);
            check("another operator backup can start", op.last().contains("Backup started"));
            Runnable deoppedReply = scheduler.tasks.poll(15, TimeUnit.SECONDS);
            check("second player completion is scheduled", deoppedReply != null);
            op.op = false;
            int messagesBefore = op.messages.size();
            deoppedReply.run();
            eq("de-opped player does not receive a filesystem path", op.messages.size(), messagesBefore);

            try (BackupService low = new BackupService(root, pluginFolder, LOG, Executors.newSingleThreadExecutor(),
                    BackupServiceTest::atomicMove, file -> Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS), store -> 0L)) {
                TestConsole lowConsole = new TestConsole(true, false);
                BackupCommand lowCommand = new BackupCommand(low, config, messages);
                lowCommand.onCommand(lowConsole, bukkitCommand, "backup", new String[0]);
                Runnable lowReply = scheduler.tasks.poll(15, TimeUnit.SECONDS);
                check("low-space response is scheduled", lowReply != null);
                lowReply.run();
                check("operator gets an actionable low-space message", lowConsole.last().contains("free space"));
            }
        } finally {
            release.countDown();
            Bukkit.testScheduler = null;
        }
    }

    private static void configurationDefaults() throws Exception {
        String defaults = Files.readString(Path.of("src/main/resources/config.yml"));
        String existing = "storage:\n  type: sqlite\n";
        String merged = YamlTextMerge.merge(defaults, existing);
        check("config upgrade adds backup section", merged.contains("backup:") && merged.contains("folder: \"\""));
        check("config upgrade preserves customized storage", merged.contains("type: sqlite"));
        eq("config upgrade remains idempotent", YamlTextMerge.merge(defaults, merged), merged);
        YamlConfiguration blank = new YamlConfiguration();
        VeltryxConfig typed = new VeltryxConfig(blank);
        eq("missing setting uses default data directory", typed.backupFolder(), "");
        eq("default disk reserve is 512 MiB", typed.backupMinFreeBytes(), 512L * 1024 * 1024);
        blank.set("backup.min-free-mb", 0L);
        eq("zero disables disk reserve", typed.backupMinFreeBytes(), 0L);
        blank.set("backup.min-free-mb", -5L);
        eq("negative disk reserve keeps the safe default", typed.backupMinFreeBytes(), 512L * 1024 * 1024);
        blank.set("backup.min-free-mb", Long.MAX_VALUE);
        check("huge disk reserve cannot overflow negative", typed.backupMinFreeBytes() > 0);
    }

    private static Outcome run(BackupService service, String folder) throws Exception {
        return run(service, folder, BackupService.DEFAULT_MIN_FREE_BYTES);
    }
    private static Outcome run(BackupService service, String folder, long minimumFreeBytes) throws Exception {
        CompletableFuture<Outcome> done = new CompletableFuture<>();
        eq("backup accepted", service.start(folder, minimumFreeBytes, (result, failure) -> done.complete(new Outcome(result, failure))), BackupService.Start.STARTED);
        return done.get(30, TimeUnit.SECONDS);
    }
    private static List<Path> temporaries(Path folder) throws IOException {
        try (var paths = Files.list(folder)) {
            return paths.filter(path -> path.getFileName().toString().startsWith(".veltryx-backup-")
                    && path.getFileName().toString().endsWith(".tmp")).toList();
        }
    }
    private static void atomicMove(Path source, Path target) throws IOException {
        Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    private static String entry(ZipFile zip, String name) throws IOException { return new String(bytes(zip, name), StandardCharsets.UTF_8); }
    private static byte[] bytes(ZipFile zip, String name) throws IOException {
        var entry = zip.getEntry(name);
        if (entry == null) throw new AssertionError("Missing ZIP entry " + name);
        try (InputStream input = zip.getInputStream(entry)) { return input.readAllBytes(); }
    }
    private static void check(String label, boolean ok) { if (!ok) throw new AssertionError(label); passed++; }
    private static void eq(String label, Object actual, Object expected) {
        check(label + " (expected=" + expected + ", actual=" + actual + ")", Objects.equals(actual, expected));
    }
    private static String text(Component c) { return ((StubComponent) c).content; }
    private static final class FakePlugin extends JavaPlugin {
        final Path folder;
        FakePlugin(Path folder) { this.folder = folder; }
        @Override public java.io.File getDataFolder() { return folder.toFile(); }
        @Override public Logger getLogger() { return LOG; }
        @Override public InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); }
            catch (IOException ex) { return null; }
        }
    }
    private static final class TestScheduler implements BukkitScheduler {
        final BlockingQueue<Runnable> tasks = new LinkedBlockingQueue<>();
        private BukkitTask add(Runnable task) { tasks.add(task); return () -> { }; }
        public BukkitTask runTask(Plugin plugin, Runnable task) { return add(task); }
        public BukkitTask runTaskAsynchronously(Plugin plugin, Runnable task) { return add(task); }
        public BukkitTask runTaskLater(Plugin plugin, Runnable task, long delay) { return add(task); }
        public BukkitTask runTaskTimer(Plugin plugin, Runnable task, long delay, long period) { return add(task); }
    }
    private static class TestSender implements CommandSender {
        volatile boolean op;
        final boolean permission;
        final List<String> messages = new ArrayList<>();
        TestSender(boolean op, boolean permission) { this.op = op; this.permission = permission; }
        public boolean isOp() { return op; }
        public boolean hasPermission(String permission) { return this.permission; }
        public String getName() { return "test"; }
        public void sendMessage(Component message) { messages.add(text(message)); }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
    }
    private static final class TestConsole extends TestSender implements ConsoleCommandSender {
        TestConsole(boolean op, boolean permission) { super(op, permission); }
    }
    private static final class TestRemote extends TestSender implements RemoteConsoleCommandSender {
        TestRemote(boolean op, boolean permission) { super(op, permission); }
    }
    private static final class PlayerDouble implements InvocationHandler {
        volatile boolean op;
        final boolean permission;
        final List<String> messages = new ArrayList<>();
        final Player player;
        PlayerDouble(boolean op, boolean permission) {
            this.op = op; this.permission = permission;
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "isOp" -> op;
                case "isOnline" -> true;
                case "hasPermission" -> permission;
                case "getName" -> "Player";
                case "sendMessage" -> { messages.add(text((Component) args[0])); yield null; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == double.class) return 0d;
        if (type == float.class) return 0f;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return 0;
    }
}
