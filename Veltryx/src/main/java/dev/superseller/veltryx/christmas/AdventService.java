package dev.superseller.veltryx.christmas;

import dev.superseller.veltryx.shards.ShardService;
import dev.superseller.veltryx.storage.DataStore;
import java.time.LocalDate;
import java.time.Month;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Per-player, once-per-year Advent claims with an optional one-day catch-up. */
public final class AdventService {
    public static final String CHRISTMAS_HAT = "christmas_hat";
    public enum Status { AVAILABLE, CLAIMED, FUTURE, EXPIRED, PLAYTIME_REQUIRED, CLOSED, UNAVAILABLE }
    private final ChristmasClock clock;
    private final ChristmasProgress progress;
    private final DataStore store;
    private final ShardService shards;
    private final Logger logger;

    public AdventService(ChristmasClock clock, ChristmasProgress progress, DataStore store, ShardService shards, Logger logger) {
        this.clock = clock; this.progress = progress; this.store = store; this.shards = shards; this.logger = logger;
    }
    /** One additional candy on four festive doors; the existing rewards are unchanged. */
    public static boolean candyReward(int day) { return day == 6 || day == 12 || day == 18 || day == 24; }
    public static long shardReward(int day) {
        if (day < 1 || day > 24) throw new IllegalArgumentException("Invalid Advent day");
        return day == 24 ? 0 : day % 3 == 0 ? 25 : 10;
    }
    public Status status(UUID player, int day) { return status(player, day, clock.today()); }
    private Status status(UUID player, int day, LocalDate date) {
        // The 25th has no new door, but yesterday's 24th can still be caught up.
        if (date.getMonth() != Month.DECEMBER || date.getDayOfMonth() > 25) return Status.CLOSED;
        if (day < 1 || day > 24) return Status.UNAVAILABLE;
        if ((store.adventClaims(player, date.getYear()) & (1 << (day - 1))) != 0) return Status.CLAIMED;
        if (day > date.getDayOfMonth()) return Status.FUTURE;
        if (day < date.getDayOfMonth() - 1) return Status.EXPIRED;
        if (day < date.getDayOfMonth()) {
            if (!progress.available()) return Status.UNAVAILABLE;
            if (progress.todayMillis(player) < ChristmasProgress.REQUIRED_MILLIS) return Status.PLAYTIME_REQUIRED;
        }
        return Status.AVAILABLE;
    }
    /** Recheck the actual date, then atomically commit claim and reward; never trust an old GUI snapshot. */
    public synchronized Status claim(UUID player, int day) {
        LocalDate today = clock.today();
        Status status = status(player, day, today);
        if (status != Status.AVAILABLE) return status;
        // A fresh status can itself be AVAILABLE, but no reward has been committed
        // yet. Fail closed and let the player retry rather than report a false win.
        if (!today.equals(clock.today())) return Status.UNAVAILABLE;
        try {
            DataStore.AdventClaim result = shards.claimAdvent(player, today.getYear(), day, shardReward(day),
                    day == 24 ? CHRISTMAS_HAT : null, candyReward(day), () -> today.equals(clock.today()));
            return switch (result) {
                case CLAIMED -> Status.AVAILABLE;
                case ALREADY_CLAIMED -> Status.CLAIMED;
                case STALE_DATE -> Status.UNAVAILABLE;
            };
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not persist Advent reward for " + player, ex);
            return Status.UNAVAILABLE;
        }
    }
    public long catchupMillis(UUID player) { return progress.todayMillis(player); }
}
