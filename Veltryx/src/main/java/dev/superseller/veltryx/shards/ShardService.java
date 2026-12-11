package dev.superseller.veltryx.shards;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.superseller.veltryx.storage.DataStore;

/**
 * The shard economy: balances persisted through the DataStore, player to
 * player payments and the leaderboard. Buying shards with money is
 * intentionally NOT part of this system - shards are earned by playing
 * (1 shard per minute), paid between players or given by staff.
 */
public final class ShardService {

    /** Passive income per minute of playtime (the Veltryx default). */
    public static final long SHARDS_PER_MINUTE = 1L;

    /** Outcome of a shard payment: whether it worked and the message key. */
    public record Result(boolean ok, String key) { }

    private final DataStore data;
    private volatile java.util.function.Consumer<UUID> onChange = id -> { };

    /** Called after successful shard balance changes. */
    public void onChange(java.util.function.Consumer<UUID> listener) {
        this.onChange = listener == null ? id -> { } : listener;
    }

    public ShardService(DataStore data) {
        this.data = data;
    }

    public long balance(UUID id) {
        return data.shards(id);
    }

    public synchronized void give(UUID id, long amount) {
        if (amount > 0) {
            data.setShards(id, dev.superseller.veltryx.util.Money.addSaturated(data.shards(id), amount));
            onChange.accept(id);
        }
    }

    /** Replace a balance as one operation, without racing a concurrent Advent reward. */
    public synchronized void set(UUID id, long amount) {
        if (amount < 0) throw new IllegalArgumentException("Negative shard balance");
        data.setShards(id, amount);
        onChange.accept(id);
    }

    public synchronized boolean take(UUID id, long amount) {
        if (amount <= 0 || data.shards(id) < amount) {
            return false;
        }
        data.setShards(id, data.shards(id) - amount);
        onChange.accept(id);
        return true;
    }

    /** Claim and credit/unlock atomically with the backend's persistent Advent record. */
    public synchronized boolean claimAdvent(UUID id, int year, int day, long amount, String collectible) {
        return claimAdvent(id, year, day, amount, collectible, () -> true) == DataStore.AdventClaim.CLAIMED;
    }

    /** Recheck the date under the backend transaction lock and before commit. */
    public synchronized DataStore.AdventClaim claimAdvent(UUID id, int year, int day, long amount, String collectible,
                                                         java.util.function.BooleanSupplier currentDate) {
        return claimAdvent(id, year, day, amount, collectible, false, currentDate);
    }

    /** A candy reward is persisted with the claim, even when the inventory is full. */
    public synchronized DataStore.AdventClaim claimAdvent(UUID id, int year, int day, long amount, String collectible,
                                                         boolean candyCane, java.util.function.BooleanSupplier currentDate) {
        DataStore.AdventClaim result = data.claimAdvent(id, year, day, amount, collectible, candyCane, currentDate);
        if (result == DataStore.AdventClaim.CLAIMED && amount > 0) {
            try { onChange.accept(id); }
            catch (RuntimeException ex) { java.util.logging.Logger.getLogger(ShardService.class.getName())
                    .log(java.util.logging.Level.WARNING, "Shard display refresh failed after Advent reward", ex); }
        }
        return result;
    }

    /** Pays shards to another player. Neither player needs to be online. */
    public synchronized Result pay(UUID from, UUID to, long amount) {
        if (amount <= 0) {
            return new Result(false, "shards.pay-bad-amount");
        }
        if (from.equals(to)) {
            return new Result(false, "shards.pay-self");
        }
        if (data.shards(from) < amount) return new Result(false, "shards.not-enough");
        if (amount > Long.MAX_VALUE - data.shards(to)) return new Result(false, "shards.pay-limit");
        try {
            if (!data.transferShards(from, to, amount)) return new Result(false, "shards.not-enough");
        } catch (RuntimeException ex) {
            java.util.logging.Logger.getLogger(ShardService.class.getName()).log(java.util.logging.Level.SEVERE, "Could not persist shard transfer", ex);
            return new Result(false, "shards.storage-error");
        }
        try { onChange.accept(from); onChange.accept(to); }
        catch (RuntimeException ex) { java.util.logging.Logger.getLogger(ShardService.class.getName())
                .log(java.util.logging.Level.WARNING, "Shard display refresh failed after transfer", ex); }
        return new Result(true, null);
    }

    /** Highest shard balances, descending. */
    public List<Map.Entry<UUID, Long>> top(int limit) {
        List<Map.Entry<UUID, Long>> rows = new ArrayList<>(data.shardBalances().entrySet());
        rows.sort(Comparator.<Map.Entry<UUID, Long>>comparingLong(Map.Entry::getValue).reversed());
        return rows.size() > limit ? rows.subList(0, limit) : rows;
    }
}
