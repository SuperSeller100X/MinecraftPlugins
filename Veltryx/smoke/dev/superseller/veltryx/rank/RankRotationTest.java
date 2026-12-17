package dev.superseller.veltryx.rank;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Deterministic carousel timing, ordering and concurrent-reader regressions. */
public final class RankRotationTest {
    private static final long SECOND = TimeUnit.SECONDS.toNanos(1);
    private static int passed;

    public static void main(String[] args) throws Exception {
        eq("three-second interval", RankRotation.DISPLAY_NANOS, 3 * SECOND);
        RankRotation one = new RankRotation();
        eq("single rank initially", one.select(views(Rank.OWNER), 0), Rank.OWNER);
        eq("single rank remains visible", one.select(views(Rank.OWNER), 100 * SECOND), Rank.OWNER);

        RankRotation two = new RankRotation();
        List<RankStore.View> pair = views(Rank.CONTRIBUTOR, Rank.MODERATOR);
        eq("two start in assignment order", two.select(pair, 0), Rank.CONTRIBUTOR);
        eq("no early change", two.select(pair, 3 * SECOND - 1), Rank.CONTRIBUTOR);
        eq("second rank at three seconds", two.select(pair, 3 * SECOND), Rank.MODERATOR);
        eq("second stays for three seconds", two.select(pair, 6 * SECOND - 1), Rank.MODERATOR);
        eq("pair wraps", two.select(pair, 6 * SECOND), Rank.CONTRIBUTOR);
        eq("pair keeps rotating", two.select(pair, 9 * SECOND), Rank.MODERATOR);

        RankRotation three = new RankRotation();
        List<RankStore.View> triple = views(Rank.CONTRIBUTOR, Rank.MODERATOR, Rank.OG);
        eq("three start with first", three.select(triple, 100), Rank.CONTRIBUTOR);
        eq("then second", three.select(triple, 100 + 3 * SECOND), Rank.MODERATOR);
        eq("then third", three.select(triple, 100 + 6 * SECOND), Rank.OG);
        eq("three wrap in order", three.select(triple, 100 + 9 * SECOND), Rank.CONTRIBUTOR);
        eq("delayed sampling accounts for elapsed intervals", three.select(triple, 100 + 16 * SECOND), Rank.OG);

        RankRotation changes = new RankRotation();
        changes.select(views(Rank.OWNER), 0);
        eq("adding a second rank retains the current one", changes.select(views(Rank.OWNER, Rank.MODERATOR), 20 * SECOND), Rank.OWNER);
        eq("new second rank receives a full first interval", changes.select(views(Rank.OWNER, Rank.MODERATOR), 23 * SECOND - 1), Rank.OWNER);
        eq("new second rank follows", changes.select(views(Rank.OWNER, Rank.MODERATOR), 23 * SECOND), Rank.MODERATOR);
        eq("adding a third keeps the visible rank", changes.select(views(Rank.OWNER, Rank.MODERATOR, Rank.OG), 24 * SECOND), Rank.MODERATOR);
        eq("adding a third keeps the existing deadline", changes.select(views(Rank.OWNER, Rank.MODERATOR, Rank.OG), 26 * SECOND), Rank.OG);
        eq("removing the displayed rank chooses its next surviving successor",
                changes.select(views(Rank.OWNER, Rank.MODERATOR), 27 * SECOND), Rank.OWNER);
        eq("the replacement gets a full interval", changes.select(views(Rank.OWNER, Rank.MODERATOR), 30 * SECOND - 1), Rank.OWNER);
        eq("remaining ranks keep cycling", changes.select(views(Rank.OWNER, Rank.MODERATOR), 30 * SECOND), Rank.MODERATOR);
        eq("removing an inactive rank retains current", changes.select(views(Rank.MODERATOR, Rank.OG), 31 * SECOND), Rank.MODERATOR);
        eq("remaining order is respected", changes.select(views(Rank.MODERATOR, Rank.OG), 33 * SECOND), Rank.OG);
        eq("fallback when none remain", changes.select(views(Rank.PLAYER), 34 * SECOND), Rank.PLAYER);

        RankRotation renamed = new RankRotation();
        Rank old = new Rank("VIP", "VIP"), updated = new Rank("VIP", "VIP Plus");
        renamed.select(views(old, Rank.OG), 0);
        eq("renaming updates text without resetting identity", renamed.select(views(updated, Rank.OG), SECOND), updated);
        eq("renaming does not reset the timer", renamed.select(views(updated, Rank.OG), 3 * SECOND), Rank.OG);
        eq("newly restored definition retains order", renamed.select(views(updated, Rank.OG), 6 * SECOND), updated);

        RankRotation wrapped = new RankRotation();
        long nearWrap = Long.MAX_VALUE - SECOND;
        wrapped.select(pair, nearWrap);
        eq("nanoTime wraparound is safe", wrapped.select(pair, nearWrap + 3 * SECOND), Rank.MODERATOR);
        RankRotation backward = new RankRotation();
        backward.select(pair, 10 * SECOND);
        eq("backward clock retains current", backward.select(pair, 9 * SECOND), Rank.CONTRIBUTOR);
        eq("backward clock recovers", backward.select(pair, 12 * SECOND), Rank.MODERATOR);

        RankRotation concurrent = new RankRotation();
        concurrent.select(triple, 0);
        var pool = Executors.newFixedThreadPool(8);
        CountDownLatch gate = new CountDownLatch(1);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<Rank>>();
            for (int i = 0; i < 64; i++) futures.add(pool.submit(() -> {
                gate.await(); return concurrent.select(triple, 3 * SECOND);
            }));
            gate.countDown();
            for (var result : futures) eq("concurrent callers see one shared rank", result.get(5, TimeUnit.SECONDS), Rank.MODERATOR);
            eq("concurrent callers do not skip a rank", concurrent.select(triple, 6 * SECOND), Rank.OG);
        } finally { pool.shutdownNow(); }
        System.out.println("Rank rotation timing/order: " + passed + " passed.");
    }

    private static List<RankStore.View> views(Rank... ranks) {
        return Arrays.stream(ranks).map(rank -> new RankStore.View(rank, RankStore.PERMANENT)).toList();
    }
    private static void eq(String name, Object actual, Object expected) {
        if (!java.util.Objects.equals(actual, expected)) throw new AssertionError(name + " expected=" + expected + " actual=" + actual);
        passed++;
    }
}
