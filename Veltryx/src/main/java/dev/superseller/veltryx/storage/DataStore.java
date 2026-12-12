package dev.superseller.veltryx.storage;

import dev.superseller.veltryx.model.Account;
import dev.superseller.veltryx.model.AhListing;
import dev.superseller.veltryx.model.BanEntry;
import dev.superseller.veltryx.model.BuyOrder;
import dev.superseller.veltryx.model.HomeLocation;
import dev.superseller.veltryx.model.FlagEntry;
import dev.superseller.veltryx.model.MuteEntry;
import dev.superseller.veltryx.model.NoteEntry;
import dev.superseller.veltryx.model.Profile;
import dev.superseller.veltryx.model.ReportEntry;
import dev.superseller.veltryx.model.WarnEntry;
import java.math.BigInteger;
import java.util.List;
import java.util.UUID;

/**
 * Persistence for every Veltryx subsystem: economy accounts, player profiles,
 * punishments, staff notes, reports and anti-cheat flags.
 *
 * <p>Implementations keep an in-memory cache as the source of truth at runtime
 * and write through to disk (YAML) or database (SQLite). All methods must be
 * safe to call from asynchronous threads. Snapshots returned by the
 * {@code all*} / {@code top} methods are copies.
 */
public interface DataStore {

    /** Loads every record into memory. */
    void load();

    /** Flushes pending state to persistent storage. */
    void save();

    /** Closes underlying resources (database connections, etc.). */
    void close();

    // ------------------------------------------------------------- economy

    /** Stored balance in cents (0 when the account is unknown). */
    long getBalance(UUID uuid);

    /** Overwrites the stored balance and remembers the player's last-known name. */
    void setBalance(UUID uuid, String name, long cents);

    /** Exact cents. Implementations with only a legacy long store may use this fallback. */
    default BigInteger getBalanceExact(UUID uuid) { return BigInteger.valueOf(getBalance(uuid)); }

    /** Exact write; a legacy-only store fails closed for values outside its range. */
    default void setBalanceExact(UUID uuid, String name, BigInteger cents) {
        if (cents.signum() < 0) throw new IllegalArgumentException("negative balance");
        setBalance(uuid, name, cents.longValueExact());
    }

    /** Persist a group of account updates. Built-in stores implement an atomic group write. */
    default void setBalancesExact(List<Account> accounts) {
        for (Account account : accounts) setBalanceExact(account.uuid(), account.name(), account.balanceExact());
    }

    /** Active bounty on a target, or null. */
    dev.superseller.veltryx.model.Bounty bounty(UUID target);

    /** Snapshot of all active bounties. */
    List<dev.superseller.veltryx.model.Bounty> allBounties();

    /** Atomically replace an account and bounty (zero amount removes the bounty). */
    void setAccountAndBounty(Account account, dev.superseller.veltryx.model.Bounty bounty);

    /** Top accounts by balance, highest first. */
    List<Account> top(int limit);

    // ------------------------------------------------------------- profile

    /** Profile record, or {@code null} when the player is unknown. */
    Profile getProfile(UUID uuid);

    /**
     * Most recently seen profile with this case-insensitive last-known name,
     * or {@code null}. Uses the local profile cache, never a network lookup.
     */
    Profile findProfileByName(String name);

    /**
     * Creates or updates a player profile.
     *
     * @param now            current epoch millis
     * @param sessionMillis  playtime to add (0 on join)
     * @param joined         true on join (bumps join counter and last-seen)
     */
    void upsertProfile(UUID uuid, String name, long now, long sessionMillis, boolean joined);

    // --------------------------------------------------------------- bans

    void saveBan(BanEntry entry);

    void setBanActive(String id, boolean active);

    List<BanEntry> allBans();

    // --------------------------------------------------------------- mutes

    void saveMute(MuteEntry entry);

    void setMuteActive(String id, boolean active);

    List<MuteEntry> allMutes();

    // -------------------------------------------------------------- warns

    void saveWarn(WarnEntry entry);

    void setWarnActive(String id, boolean active);

    List<WarnEntry> allWarns();

    // -------------------------------------------------------------- notes

    void saveNote(NoteEntry entry);

    void removeNote(String id);

    List<NoteEntry> allNotes();

    // ------------------------------------------------------------- reports

    void saveReport(ReportEntry entry);

    void setReportResolved(String id, boolean resolved);

    List<ReportEntry> allReports();

    // --------------------------------------------------------------- flags

    void saveFlag(FlagEntry entry);

    /** Every flag recorded for a player, newest first. */
    List<FlagEntry> flagsFor(UUID uuid);

    /** Deletes flags older than the given timestamp. */
    void pruneFlags(long olderThanMillis);

    // ---------------------------------------------- market & homes

    /** Every auction-house listing on record (snapshot copies; includes closed ones). */
    List<AhListing> allAhListings();

    /** Upserts one auction-house listing. */
    void saveAhListing(AhListing entry);

    /** Every buy order on record (snapshot copies; includes closed ones). */
    List<BuyOrder> allBuyOrders();

    /** Upserts one buy order. */
    void saveBuyOrder(BuyOrder entry);

    /** Homes of one player (snapshot copies). */
    List<HomeLocation> homesFor(UUID owner);

    /** Creates or moves a home. */
    void saveHome(HomeLocation home);

    /** Deletes one home (no-op when it does not exist). */
    void removeHome(UUID owner, String name);

    /** Renames a home (no-op when the old name is unknown or the new one is taken). */
    default void renameHome(UUID owner, String oldName, String newName) {
        for (HomeLocation home : homesFor(owner)) {
            if (home.name().equals(oldName)) {
                saveHome(new HomeLocation(owner, newName, home.world(),
                        home.x(), home.y(), home.z(), home.yaw(), home.pitch(), home.slot()));
                String icon = homeIcon(owner, oldName);
                if (icon != null) setHomeIcon(owner, newName, icon);
                removeHome(owner, oldName);
                return;
            }
        }
    }

    /** Purchased capacity, or -1 when an older profile has not yet been migrated. */
    int purchasedHomeSlots(UUID owner);

    /** Persist purchased capacity separately from saved locations. */
    void setPurchasedHomeSlots(UUID owner, int purchased);

    /** Icon material name of a home, or {@code null} for the default icon. */
    String homeIcon(UUID owner, String name);

    /** Sets the icon material name of a home (any block or item). */
    void setHomeIcon(UUID owner, String name, String material);

    // -------------------------------------------------------------- shards

    /** Shard balance of a player (0 when unknown). */
    long shards(UUID uuid);

    /** Overwrites the shard balance of a player. */
    void setShards(UUID uuid, long amount);

    /** Every stored shard balance (snapshot copies). */
    java.util.Map<UUID, Long> shardBalances();

    /** Atomically persist both sides of a shard transfer; false if funds/space are insufficient. */
    default boolean transferShards(UUID from, UUID to, long amount) {
        throw new UnsupportedOperationException("Atomic shard transfers are unavailable");
    }

    static void validateShardTransfer(UUID from, UUID to, long amount) {
        if (from == null || to == null || from.equals(to) || amount <= 0) throw new IllegalArgumentException("Invalid shard transfer");
    }

    /** Claimed Advent days for a player/year, with bit zero representing December 1. */
    default int adventClaims(UUID player, int year) { return 0; }

    /** Whether the player permanently owns a collectible. */
    default boolean ownsCollectible(UUID player, String collectible) { return false; }

    /** Validate persistent Advent keys before they reach either backend. */
    static void validateAdvent(UUID player, int year, int day, long amount, String collectible) {
        if (player == null || year < 1900 || year > 9999 || day < 1 || day > 24 || amount < 0
                || (collectible != null && !collectible.matches("[a-z0-9_]{1,32}"))) {
            throw new IllegalArgumentException("Invalid Advent claim");
        }
    }

    /** Result of a guarded Advent transaction. */
    enum AdventClaim { CLAIMED, ALREADY_CLAIMED, STALE_DATE }

    /**
     * Atomically claim one Advent day and its shard or collectible reward.
     * Returns false if that day was already claimed. Failure must not publish
     * either the claim or the reward. Implementations without this facility fail closed.
     */
    default boolean claimAdvent(UUID player, int year, int day, long shards, String collectible) {
        throw new UnsupportedOperationException("Advent storage is unavailable");
    }

    /**
     * As above, but check eligibility while holding the storage lock and again
     * immediately before commit. The callback must be cheap and must not access
     * this store. A stale check rolls back the entire claim and reward. A clock
     * can still cross midnight after the final check as the commit completes.
     */
    default AdventClaim claimAdvent(UUID player, int year, int day, long shards, String collectible,
                                    java.util.function.BooleanSupplier currentDate) {
        throw new UnsupportedOperationException("Guarded Advent storage is unavailable");
    }

    /** Atomically include a pending candy cane alongside the usual claim and reward. */
    default AdventClaim claimAdvent(UUID player, int year, int day, long shards, String collectible,
                                    boolean candyCane, java.util.function.BooleanSupplier currentDate) {
        if (candyCane) throw new UnsupportedOperationException("Candy cane rewards are unavailable");
        return claimAdvent(player, year, day, shards, collectible, currentDate);
    }

    /** Candy rewards waiting for an inventory slot, including outside December. */
    default int pendingCandyCanes(UUID player) { return 0; }

    /** Persistently reserve one pending candy cane for delivery; false if none remain. */
    default boolean takePendingCandyCane(UUID player) {
        throw new UnsupportedOperationException("Candy cane rewards are unavailable");
    }

    // --------------------------------------------------------------- stats

    /** PVP kill count of a player (0 when unknown). */
    long kills(UUID uuid);

    /** Death count of a player (0 when unknown). */
    long deaths(UUID uuid);

    /** Overwrites the kill count of a player. */
    void setKills(UUID uuid, long amount);

    /** Overwrites the death count of a player. */
    void setDeaths(UUID uuid, long amount);
}
