package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.christmas.AdventService;
import dev.superseller.veltryx.christmas.ChristmasClock;
import dev.superseller.veltryx.christmas.ChristmasProgress;
import dev.superseller.veltryx.shards.ShardService;
import dev.superseller.veltryx.storage.YamlDataStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Calendar boundaries, restart safety, failed writes and concurrent claims. */
public final class ChristmasStorageTest {
    private static int passed;
    private static final Logger LOG = Logger.getLogger("christmas-storage-test");
    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("veltryx-christmas-storage-");
        try { testCalendar(dir.resolve("calendar")); testRollover(dir.resolve("rollover")); testPersistence(dir.resolve("persistence")); }
        finally { try (var files = Files.walk(dir)) { files.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } }); } }
        System.out.println("Christmas calendar, progress and YAML: " + passed + " passed.");
    }
    private static void testCalendar(Path dir) throws Exception {
        Files.createDirectories(dir);
        MutableClock time = new MutableClock(Instant.parse("2026-11-30T22:59:59Z"));
        AtomicLong nanos = new AtomicLong(); ChristmasClock clock = new ChristmasClock(time);
        ChristmasProgress progress = new ChristmasProgress(dir.resolve("progress.properties"), clock, nanos::get, LOG); progress.load();
        YamlDataStore data = new YamlDataStore(dir.toFile(), LOG); data.load();
        ShardService shards = new ShardService(data);
        AdventService service = new AdventService(clock, progress, data, shards, LOG);
        UUID alice = UUID.randomUUID(), bob = UUID.randomUUID(); Object a = new Object(), b = new Object();
        check("November closed", !clock.eventActive() && !clock.adventOpen());
        time.advanceMillis(1000); nanos.addAndGet(1_000_000_000L);
        eq("Berlin midnight starts event", clock.today().toString(), "2026-12-01");
        check("December 1 opens calendar", clock.adventOpen() && clock.eventActive());
        progress.joined(alice, a);
        eq("today free with no playtime", service.claim(alice, 1), AdventService.Status.AVAILABLE);
        eq("first reward credited", shards.balance(alice), 10L);
        eq("repeat claim rejected", service.claim(alice, 1), AdventService.Status.CLAIMED);
        eq("tomorrow is not available", service.claim(alice, 2), AdventService.Status.FUTURE);
        time.advanceMillis(24L * 60 * 60 * 1000); nanos.addAndGet(24L * 60 * 60 * 1_000_000_000L);
        progress.joined(bob, b);
        eq("today free on day two", service.claim(bob, 2), AdventService.Status.AVAILABLE);
        eq("yesterday requires time today", service.claim(bob, 1), AdventService.Status.PLAYTIME_REQUIRED);
        time.advanceMillis(899_000); nanos.addAndGet(899_000_000_000L);
        eq("899 seconds insufficient", service.claim(bob, 1), AdventService.Status.PLAYTIME_REQUIRED);
        time.advanceMillis(1000); nanos.addAndGet(1_000_000_000L);
        eq("900 seconds unlock catch-up", service.claim(bob, 1), AdventService.Status.AVAILABLE);
        eq("both rewards paid", shards.balance(bob), 20L);
        eq("yesterday cannot be replayed", service.claim(bob, 1), AdventService.Status.CLAIMED);
        time.set(Instant.parse("2026-12-02T22:59:50Z")); UUID midnight = UUID.randomUUID(); progress.joined(midnight, new Object());
        time.advanceMillis(20_000); nanos.addAndGet(20_000_000_000L);
        eq("only ten seconds count after Berlin midnight", progress.todayMillis(midnight), 10_000L);
        eq("two-day-old door expired", service.status(UUID.randomUUID(), 1), AdventService.Status.EXPIRED);
        time.set(Instant.parse("2026-12-23T23:00:00Z"));
        check("Dec 24 calendar open", clock.adventOpen());
        UUID owner = UUID.randomUUID();
        eq("day 24 unlocks collectible", service.claim(owner, 24), AdventService.Status.AVAILABLE);
        check("ownership exists without giving an item", data.ownsCollectible(owner, AdventService.CHRISTMAS_HAT));
        eq("hat day does not add shards", shards.balance(owner), 0L);
        time.set(Instant.parse("2026-12-24T23:00:00Z"));
        check("calendar stays open on Dec 25 for the last catch-up", clock.adventOpen());
        eq("already claimed hat stays claimed on Dec 25", service.status(owner, 24), AdventService.Status.CLAIMED);
        UUID late = UUID.randomUUID(); progress.joined(late, new Object());
        eq("Dec 23 has expired on Dec 25", service.status(late, 23), AdventService.Status.EXPIRED);
        eq("day 24 catch-up requires 15 minutes on Dec 25", service.claim(late, 24), AdventService.Status.PLAYTIME_REQUIRED);
        time.advanceMillis(899_000); nanos.addAndGet(899_000_000_000L);
        eq("day 24 catch-up still requires the full time", service.claim(late, 24), AdventService.Status.PLAYTIME_REQUIRED);
        time.advanceMillis(1_000); nanos.addAndGet(1_000_000_000L);
        eq("day 24 can be caught up on Dec 25", service.claim(late, 24), AdventService.Status.AVAILABLE);
        check("caught-up day 24 unlocks the hat", data.ownsCollectible(late, AdventService.CHRISTMAS_HAT));
        time.set(Instant.parse("2026-12-25T23:00:00Z"));
        eq("calendar closes at Berlin Dec 26", service.status(late, 24), AdventService.Status.CLOSED);
        check("December event still active", clock.eventActive());
        time.set(Instant.parse("2026-12-31T22:59:59Z")); check("event lasts through Dec 31", clock.eventActive());
        time.advanceMillis(1000); check("event stops at Jan 1 Berlin", !clock.eventActive());
        progress.close(); data.close();
    }
    private static void testRollover(Path dir) throws Exception {
        Files.createDirectories(dir);
        // Model a long stall spanning midnight: by the time the date is rechecked,
        // yesterday would also be claimable. Availability must not be confused
        // with a successfully committed reward.
        MutableClock progressTime = new MutableClock(Instant.parse("2026-12-01T23:00:00Z"));
        AtomicLong nanos = new AtomicLong();
        ChristmasProgress progress = new ChristmasProgress(dir.resolve("progress.properties"),
                new ChristmasClock(progressTime), nanos::get, LOG);
        progress.load();
        UUID player = UUID.randomUUID(); progress.joined(player, new Object());
        progressTime.advanceMillis(15 * 60_000L); nanos.addAndGet(15 * 60_000_000_000L);
        Clock crossing = new SteppingClock(Instant.parse("2026-12-01T22:59:59Z"), progressTime.instant());
        YamlDataStore data = new YamlDataStore(dir.toFile(), LOG); data.load();
        ShardService shards = new ShardService(data);
        AdventService service = new AdventService(new ChristmasClock(crossing), progress, data, shards, LOG);
        eq("rollover never reports an uncommitted success", service.claim(player, 1), AdventService.Status.UNAVAILABLE);
        eq("rollover leaves claim unmarked", data.adventClaims(player, 2026), 0);
        eq("rollover does not credit shards", shards.balance(player), 0L);
        Instant beforeMidnight = Instant.parse("2026-12-01T22:59:59Z"), afterMidnight = progressTime.instant();
        UUID lockWait = UUID.randomUUID();
        AdventService waited = new AdventService(new ChristmasClock(new SteppingClock(beforeMidnight, afterMidnight, 2)),
                progress, data, shards, LOG);
        eq("rollover while waiting for the storage lock is rejected", waited.claim(lockWait, 1), AdventService.Status.UNAVAILABLE);
        eq("storage-lock rollover leaves no claim", data.adventClaims(lockWait, 2026), 0);
        UUID diskWait = UUID.randomUUID();
        AdventService writing = new AdventService(new ChristmasClock(new SteppingClock(beforeMidnight, afterMidnight, 3)),
                progress, data, shards, LOG);
        eq("rollover during YAML preparation is rejected", writing.claim(diskWait, 1), AdventService.Status.UNAVAILABLE);
        eq("stale YAML claim rolls the bit back", data.adventClaims(diskWait, 2026), 0);
        eq("stale YAML claim rolls the balance back", shards.balance(diskWait), 0L);
        check("stale YAML temporary file is removed", !Files.exists(dir.resolve("shards.yml.tmp")));
        YamlDataStore snapshot = new YamlDataStore(dir.toFile(), LOG); snapshot.load();
        eq("stale YAML claim is absent on disk", snapshot.adventClaims(diskWait, 2026), 0);
        eq("stale YAML reward is absent on disk", snapshot.shards(diskWait), 0L);
        eq("yesterday really is available after the stall", service.status(player, 1), AdventService.Status.AVAILABLE);
        eq("retry commits the now-valid claim", service.claim(player, 1), AdventService.Status.AVAILABLE);
        eq("retry pays exactly once", shards.balance(player), 10L);
        progress.close(); data.close();
    }
    private static void testPersistence(Path dir) throws Exception {
        Files.createDirectories(dir);
        MutableClock time = new MutableClock(Instant.parse("2026-12-10T10:00:00Z")); AtomicLong nanos = new AtomicLong();
        ChristmasClock clock = new ChristmasClock(time); Path file = dir.resolve("progress.properties");
        ChristmasProgress progress = new ChristmasProgress(file, clock, nanos::get, LOG); progress.load();
        UUID owner = UUID.randomUUID(); Object connection = new Object(); progress.joined(owner, connection);
        time.advanceMillis(8 * 60_000L); nanos.addAndGet(8 * 60_000_000_000L); progress.quit(owner, connection);
        ChristmasProgress restarted = new ChristmasProgress(file, clock, nanos::get, LOG); restarted.load(); restarted.joined(owner, connection);
        eq("daily playtime survives restart", restarted.todayMillis(owner), 8 * 60_000L);
        time.advanceMillis(7 * 60_000L); nanos.addAndGet(7 * 60_000_000_000L);
        eq("playtime adds across sessions", restarted.todayMillis(owner), 15 * 60_000L);
        check("first give succeeds", restarted.beginGive(owner, "christmas_hat"));
        check("second give is on cooldown", !restarted.beginGive(owner, "christmas_hat"));
        ChristmasProgress again = new ChristmasProgress(file, clock, nanos::get, LOG); again.load();
        eq("cooldown survives restart", again.cooldownLeft(owner, "christmas_hat"), 600_000L);
        time.advanceMillis(599_999); check("cooldown is not rounded down", !again.beginGive(owner, "christmas_hat"));
        time.advanceMillis(1); check("give available after ten minutes", again.beginGive(owner, "christmas_hat"));
        UUID concurrentOwner = UUID.randomUUID();
        var pool = Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<Boolean>> attempts = new ArrayList<>();
            for (int i=0;i<30;i++) attempts.add(pool.submit(() -> again.beginGive(concurrentOwner, "christmas_hat")));
            int success=0; for (var attempt:attempts) if (attempt.get()) success++;
            eq("concurrent deliveries reserve one cooldown", success, 1);
        } finally { pool.shutdownNow(); }
        Path badParent = dir.resolve("not-a-directory"); Files.writeString(badParent, "x");
        ChristmasProgress broken = new ChristmasProgress(badParent.resolve("progress"), clock, nanos::get, LOG); broken.load();
        check("unreadable progress fails closed", !broken.available() && !broken.beginGive(owner, "christmas_hat"));

        YamlDataStore data = new YamlDataStore(dir.toFile(), LOG); data.load(); ShardService shards = new ShardService(data);
        UUID candyOwner = UUID.randomUUID();
        var dateChecks = new java.util.concurrent.atomic.AtomicInteger();
        eq("stale candy claim rolls back", data.claimAdvent(candyOwner, 2026, 6, 25, null, true,
                () -> dateChecks.getAndIncrement() == 0), dev.superseller.veltryx.storage.DataStore.AdventClaim.STALE_DATE);
        eq("stale candy not pending", data.pendingCandyCanes(candyOwner), 0);
        eq("candy and shards committed together", data.claimAdvent(candyOwner, 2026, 6, 25, null, true, () -> true),
                dev.superseller.veltryx.storage.DataStore.AdventClaim.CLAIMED);
        eq("repeat candy claim rejected", data.claimAdvent(candyOwner, 2026, 6, 25, null, true, () -> true),
                dev.superseller.veltryx.storage.DataStore.AdventClaim.ALREADY_CLAIMED);
        eq("one pending candy", data.pendingCandyCanes(candyOwner), 1);
        YamlDataStore candyDisk = new YamlDataStore(dir.toFile(), LOG); candyDisk.load();
        eq("pending candy persists with claim", candyDisk.pendingCandyCanes(candyOwner), 1);
        eq("candy claim preserves shard reward", candyDisk.shards(candyOwner), 25L);
        check("pending candy reservation succeeds", data.takePendingCandyCane(candyOwner));
        check("pending candy cannot be taken twice", !data.takePendingCandyCane(candyOwner));
        candyDisk = new YamlDataStore(dir.toFile(), LOG); candyDisk.load();
        eq("candy reservation persisted", candyDisk.pendingCandyCanes(candyOwner), 0);
        UUID player = UUID.randomUUID(); data.setShards(player, 100);
        testShardReadIsolation(data, player);
        check("write-through claim succeeds", shards.claimAdvent(player, 2026, 5, 25, null));
        YamlDataStore disk = new YamlDataStore(dir.toFile(), LOG); disk.load();
        eq("claim payout persisted before autosave", disk.shards(player), 125L);
        check("claim bit persisted with payout", (disk.adventClaims(player, 2026) & (1 << 4)) != 0);
        check("hat ownership saved atomically", shards.claimAdvent(player, 2026, 24, 0, AdventService.CHRISTMAS_HAT));
        disk = new YamlDataStore(dir.toFile(), LOG); disk.load();
        check("hat ownership persisted before autosave", disk.ownsCollectible(player, AdventService.CHRISTMAS_HAT));
        UUID race = UUID.randomUUID();
        var workers = Executors.newFixedThreadPool(12);
        try {
            List<java.util.concurrent.Future<Boolean>> claims = new ArrayList<>();
            for (int i=0;i<50;i++) claims.add(workers.submit(() -> shards.claimAdvent(race, 2026, 10, 10, null)));
            int success=0; for (var claim:claims) if (claim.get()) success++;
            eq("one concurrent claim wins", success, 1); eq("one concurrent payout", shards.balance(race), 10L);
            List<java.util.concurrent.Future<?>> mixed = new ArrayList<>();
            for (int i=0;i<40;i++) mixed.add(workers.submit(() -> shards.give(race, 1)));
            mixed.add(workers.submit(() -> shards.claimAdvent(race, 2026, 11, 25, null)));
            for (var result:mixed) result.get();
            eq("shard income and claim cannot overwrite each other", shards.balance(race), 75L);
        } finally { workers.shutdownNow(); }
        UUID recipient = UUID.randomUUID();
        check("YAML shard payment is atomic and succeeds", shards.pay(race, recipient, 15).ok());
        eq("YAML shard payment debits source", shards.balance(race), 60L);
        eq("YAML shard payment credits recipient", shards.balance(recipient), 15L);
        disk = new YamlDataStore(dir.toFile(), LOG); disk.load();
        eq("YAML source payment persisted", disk.shards(race), 60L);
        eq("YAML target payment persisted", disk.shards(recipient), 15L);
        Path temp = dir.resolve("shards.yml.tmp"); Files.createDirectory(temp);
        Logger shardLog = Logger.getLogger(ShardService.class.getName()); Level oldLevel = shardLog.getLevel(); shardLog.setLevel(Level.OFF);
        try { check("failed YAML transfer reports storage error", !shards.pay(race, recipient, 5).ok()); }
        finally { shardLog.setLevel(oldLevel); }
        eq("failed YAML transfer restores source", shards.balance(race), 60L);
        eq("failed YAML transfer restores target", shards.balance(recipient), 15L);
        long balance = shards.balance(player); int before = data.adventClaims(player, 2026);
        boolean failed=false; try { data.claimAdvent(player, 2026, 6, 25, null, true, () -> true); } catch (IllegalStateException expected) { failed=true; }
        check("failed YAML write reports error", failed);
        eq("failed claim rolls balance back", shards.balance(player), balance);
        eq("failed claim rolls bit back", data.adventClaims(player, 2026), before);
        eq("failed claim rolls candy back", data.pendingCandyCanes(player), 0);
        Files.delete(temp);
        eq("another candy can be queued",data.claimAdvent(candyOwner, 2026, 12, 25, null, true, () -> true),
                dev.superseller.veltryx.storage.DataStore.AdventClaim.CLAIMED);
        Files.createDirectory(temp);
        failed=false; try { data.takePendingCandyCane(candyOwner); } catch (IllegalStateException expected) { failed=true; }
        check("failed candy reservation is reported",failed);
        eq("failed candy reservation retains cache",data.pendingCandyCanes(candyOwner),1);
        candyDisk = new YamlDataStore(dir.toFile(), LOG); candyDisk.load();
        eq("failed candy reservation retains disk reward",candyDisk.pendingCandyCanes(candyOwner),1);
        Files.delete(temp);
        check("reservation can be retried after repair",data.takePendingCandyCane(candyOwner));
        check("claim can be retried after repair", shards.claimAdvent(player, 2026, 6, 25, null));
        data.close();
        Path corrupted = dir.resolve("corrupt"); Files.createDirectories(corrupted);
        String duplicate = "_advent:\n  " + player + ":\n    2026: 1\n    2026: 2\n";
        Files.writeString(corrupted.resolve("shards.yml"), duplicate);
        YamlDataStore invalid = new YamlDataStore(corrupted.toFile(), LOG); failed=false;
        try { invalid.load(); } catch (IllegalStateException expected) { failed=true; }
        check("duplicate claims refuse startup", failed); invalid.save();
        eq("invalid shard file is not overwritten", Files.readString(corrupted.resolve("shards.yml")), duplicate);
        again.close(); restarted.close(); progress.close();
    }
    private static void testShardReadIsolation(YamlDataStore data, UUID player) throws Exception {
        var field = YamlDataStore.class.getDeclaredField("shardLock"); field.setAccessible(true);
        Object lock = field.get(data);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var started = new java.util.concurrent.CountDownLatch(2);
            java.util.concurrent.Future<Long> one;
            java.util.concurrent.Future<java.util.Map<UUID, Long>> all;
            synchronized (lock) {
                one = pool.submit(() -> { started.countDown(); return data.shards(player); });
                all = pool.submit(() -> { started.countDown(); return data.shardBalances(); });
                check("both shard readers started", started.await(2, java.util.concurrent.TimeUnit.SECONDS));
                try { one.get(150, java.util.concurrent.TimeUnit.MILLISECONDS); throw new AssertionError("single balance observed an uncommitted transaction"); }
                catch (java.util.concurrent.TimeoutException expected) { passed++; }
                try { all.get(150, java.util.concurrent.TimeUnit.MILLISECONDS); throw new AssertionError("leaderboard observed an uncommitted transaction"); }
                catch (java.util.concurrent.TimeoutException expected) { passed++; }
            }
            eq("balance reader resumes after commit", one.get(2, java.util.concurrent.TimeUnit.SECONDS), 100L);
            eq("leaderboard reader resumes after commit", all.get(2, java.util.concurrent.TimeUnit.SECONDS).get(player), 100L);
        } finally { pool.shutdownNow(); }
    }
    private static final class SteppingClock extends Clock {
        private final Instant first, later;
        private final int firstReads;
        private final java.util.concurrent.atomic.AtomicInteger reads;
        private final ZoneId zone;
        SteppingClock(Instant first, Instant later) { this(first, later, 1); }
        SteppingClock(Instant first, Instant later, int firstReads) {
            this(first, later, firstReads, new java.util.concurrent.atomic.AtomicInteger(), ZoneId.of("UTC"));
        }
        private SteppingClock(Instant first, Instant later, int firstReads,
                              java.util.concurrent.atomic.AtomicInteger reads, ZoneId zone) {
            this.first = first; this.later = later; this.firstReads = firstReads; this.reads = reads; this.zone = zone;
        }
        public ZoneId getZone() { return zone; }
        public Clock withZone(ZoneId zone) { return new SteppingClock(first, later, firstReads, reads, zone); }
        public Instant instant() { return reads.getAndIncrement() < firstReads ? first : later; }
    }
    private static final class MutableClock extends Clock {
        final AtomicReference<Instant> now; final ZoneId zone;
        MutableClock(Instant now) { this(new AtomicReference<>(now), ZoneId.of("UTC")); }
        MutableClock(AtomicReference<Instant> now, ZoneId zone) { this.now=now; this.zone=zone; }
        public ZoneId getZone() { return zone; }
        public Clock withZone(ZoneId zone) { return new MutableClock(now, zone); }
        public Instant instant() { return now.get(); }
        void set(Instant value) { now.set(value); }
        void advanceMillis(long millis) { now.updateAndGet(i -> i.plusMillis(millis)); }
    }
    private static void check(String message, boolean value) { if (!value) throw new AssertionError(message); passed++; }
    private static void eq(String message, Object actual, Object expected) { check(message + " expected=" + expected + " actual=" + actual, Objects.equals(actual,expected)); }
}
