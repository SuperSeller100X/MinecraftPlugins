package dev.superseller.veltryx.home;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.model.HomeLocation;
import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.util.Money;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;

/** HomesGUI-style permanent numbered slots, retaining legacy named homes and icons. */
public final class HomeService {
    private static final int ABSOLUTE_MAX = 10_000;
    private static final Logger LOG = Logger.getLogger(HomeService.class.getName());
    public record Result(boolean ok, String templateKey, Map<String, String> values) {
        static Result ok(String key, Map<String, String> values) { return new Result(true, key, values); }
        static Result fail(String key, Map<String, String> values) { return new Result(false, key, values); }
    }

    private final DataStore store;
    private final EconomyService economy;
    private final Messages messages;
    private final VeltryxConfig config;
    private final Map<UUID, Object> locks = new ConcurrentHashMap<>();

    public HomeService(DataStore store, EconomyService economy, Messages messages, VeltryxConfig config) {
        this.store = store; this.economy = economy; this.messages = messages; this.config = config;
    }
    private Object lock(UUID owner) { return locks.computeIfAbsent(owner, ignored -> new Object()); }

    /**
     * Assign stable slots to existing named homes without changing their names,
     * coordinates or icons. Capacity is inferred once, never from deletions.
     * Partially completed migrations are safe to retry after a restart.
     */
    private void initialize(UUID owner) {
        List<HomeLocation> homes = new ArrayList<>(store.homesFor(owner));
        homes.sort(Comparator.comparing(HomeLocation::name));
        Set<Integer> used = new HashSet<>();
        List<HomeLocation> unassigned = new ArrayList<>();
        for (HomeLocation home : homes) {
            if (home.slot() > 0 && home.slot() <= ABSOLUTE_MAX && used.add(home.slot())) continue;
            unassigned.add(home);
        }
        // Reserve sensible numeric legacy names first, then fill gaps by name.
        for (HomeLocation home : new ArrayList<>(unassigned)) {
            int wanted = parseSlot(home.name());
            if (wanted > 0 && wanted <= homes.size() && used.add(wanted)) {
                store.saveHome(home.withSlot(wanted)); unassigned.remove(home);
            }
        }
        int candidate = 1;
        for (HomeLocation home : unassigned) {
            while (used.contains(candidate) && candidate <= ABSOLUTE_MAX) candidate++;
            if (candidate > ABSOLUTE_MAX) throw new IllegalStateException("Too many legacy homes for " + owner);
            store.saveHome(home.withSlot(candidate)); used.add(candidate++);
        }
        if (store.purchasedHomeSlots(owner) < 0) {
            int highest = used.stream().mapToInt(Integer::intValue).max().orElse(0);
            // The old Veltryx system did not record permission-granted slots.
            // Infer permanent capacity independently of currently effective
            // permissions so migration order or later permission changes cannot
            // take away a legacy player's slots.
            store.setPurchasedHomeSlots(owner, Math.max(0, highest - config.freeHomes()));
        }
    }

    private int bonus(Player player) {
        int max = 0;
        String prefix = config.homePermissionSlotPrefix().toLowerCase(Locale.ROOT);
        var permissions = player.getEffectivePermissions();
        if (permissions == null) return 0;
        for (var info : permissions) {
            String node = info.getPermission();
            if (!info.getValue() || node == null || !node.toLowerCase(Locale.ROOT).startsWith(prefix)) continue;
            try { max = Math.max(max, Math.min(ABSOLUTE_MAX, Integer.parseInt(node.substring(prefix.length())))); }
            catch (NumberFormatException ignored) { }
        }
        return max;
    }

    private int capacity(UUID owner, int bonus) {
        int paid = Math.max(0, store.purchasedHomeSlots(owner));
        int granted = (int) Math.min(config.maxHomes(), Math.min(ABSOLUTE_MAX,
                (long) config.freeHomes() + bonus + paid));
        int highest = store.homesFor(owner).stream().mapToInt(HomeLocation::slot).max().orElse(0);
        return Math.max(granted, highest); // a lower cap never hides an existing location
    }

    public int availableSlots(Player player) {
        UUID owner = player.getUniqueId(); int bonus = bonus(player);
        synchronized (lock(owner)) { initialize(owner); return capacity(owner, bonus); }
    }
    public int purchasedSlots(Player player) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) { initialize(owner); return Math.max(0, store.purchasedHomeSlots(owner)); }
    }
    public long nextPrice(Player player) { return priceFor(player, 1); }
    public long priceFor(Player player, int count) {
        return HomePricing.totalCents(purchasedSlots(player), count, config.homeFirstExtraSlot(), config.homePriceMultiplier());
    }

    /** Homes of a player, in stable slot order. */
    public List<HomeLocation> list(UUID owner) {
        synchronized (lock(owner)) {
            initialize(owner);
            return store.homesFor(owner).stream().sorted(Comparator.comparingInt(HomeLocation::slot)).toList();
        }
    }
    private HomeLocation byName(UUID owner, String name) {
        for (HomeLocation home : store.homesFor(owner)) if (home.name().equals(name)) return home;
        return null;
    }
    public HomeLocation find(UUID owner, String raw) {
        String name = HomePricing.normalizeName(raw);
        if (name == null) return null;
        synchronized (lock(owner)) {
            initialize(owner);
            int slot = parseSlot(name);
            if (slot > 0) {
                HomeLocation bySlot = slotInternal(owner, slot);
                if (bySlot != null) return bySlot;
            }
            return byName(owner, name);
        }
    }
    public HomeLocation slot(Player player, int slot) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) { initialize(owner); return slotInternal(owner, slot); }
    }
    private HomeLocation slotInternal(UUID owner, int slot) {
        for (HomeLocation home : store.homesFor(owner)) if (home.slot() == slot) return home;
        return null;
    }
    private static int parseSlot(String raw) {
        if (raw == null || !raw.matches("[0-9]+")) return -1;
        try { int slot = Integer.parseInt(raw); return slot > 0 && slot <= ABSOLUTE_MAX ? slot : -1; }
        catch (NumberFormatException ignored) { return -1; }
    }
    private int firstEmpty(UUID owner, int capacity) {
        Set<Integer> occupied = new HashSet<>();
        for (HomeLocation home : store.homesFor(owner)) occupied.add(home.slot());
        for (int slot = 1; slot <= capacity; slot++) if (!occupied.contains(slot)) return slot;
        return -1;
    }

    /** /sethome [slot|name]; a missing argument chooses the first available slot. */
    public Result setHome(Player player, String raw) {
        UUID owner = player.getUniqueId(); int bonus = bonus(player);
        synchronized (lock(owner)) {
            initialize(owner);
            int capacity = capacity(owner, bonus);
            if (raw == null || raw.isBlank()) {
                int slot = firstEmpty(owner, capacity);
                return slot < 0 ? Result.fail("home.no-empty-slot", Map.of()) : setSlotInternal(player, slot, null, capacity);
            }
            String name = HomePricing.normalizeName(raw);
            if (name == null) return Result.fail("home.invalid-name", Map.of());
            if (name.matches("[0-9]+")) {
                int slot = parseSlot(name);
                if (slot < 1) return Result.fail("home.slot-locked", Map.of("slot", name));
                return setSlotInternal(player, slot, null, capacity);
            }
            HomeLocation existing = byName(owner, name);
            if (existing != null) return setSlotInternal(player, existing.slot(), name, capacity);
            int slot = firstEmpty(owner, capacity);
            return slot < 0 ? Result.fail("home.no-empty-slot", Map.of()) : setSlotInternal(player, slot, name, capacity);
        }
    }
    public Result setSlot(Player player, int slot) {
        UUID owner = player.getUniqueId(); int bonus = bonus(player);
        synchronized (lock(owner)) { initialize(owner); return setSlotInternal(player, slot, null, capacity(owner, bonus)); }
    }

    /** Check and update under the same lock, including when the displayed slot was empty. */
    public Result setSlotIfUnchanged(Player player, int slot, HomeLocation expected) {
        UUID owner = player.getUniqueId(); int bonus = bonus(player);
        synchronized (lock(owner)) {
            initialize(owner);
            if (!java.util.Objects.equals(expected, slotInternal(owner, slot))) return changed();
            return setSlotInternal(player, slot, null, capacity(owner, bonus));
        }
    }
    private Result setSlotInternal(Player player, int slot, String name, int capacity) {
        UUID owner = player.getUniqueId();
        if (slot < 1 || slot > capacity) return Result.fail("home.slot-locked", Map.of("slot", String.valueOf(slot)));
        HomeLocation old = slotInternal(owner, slot);
        if (old != null) name = old.name();
        if (name == null) {
            name = String.valueOf(slot);
            if (byName(owner, name) != null) {
                name = "slot_" + slot;
                for (int n = 1; byName(owner, name) != null; n++) name = "slot_" + slot + "_" + n;
            }
        }
        Location at = player.getLocation();
        HomeLocation home = new HomeLocation(owner, name, at.getWorld() == null ? "world" : at.getWorld().getName(),
                at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(), slot);
        try { store.saveHome(home); }
        catch (RuntimeException ex) { LOG.log(Level.SEVERE, "Could not save home for " + owner, ex); return Result.fail("home.storage-error", Map.of()); }
        int count = store.homesFor(owner).size();
        return Result.ok(old == null ? "home.set" : "home.moved", Map.of("name", name,
                "count", String.valueOf(count), "max", String.valueOf(capacity)));
    }

    /** Purchase capacity explicitly. Deleting or moving a home never changes it. */
    public Result purchase(Player player, int count) { return purchase(player, count, -1); }
    public Result purchase(Player player, int count, long expectedPrice) {
        UUID owner = player.getUniqueId(); int bonus = bonus(player);
        synchronized (lock(owner)) {
            initialize(owner);
            if (count < 1 || count > config.homeMaxBulkPurchase())
                return Result.fail("home.bad-count", Map.of("max", String.valueOf(config.homeMaxBulkPurchase())));
            int paid = Math.max(0, store.purchasedHomeSlots(owner));
            int current = capacity(owner, bonus);
            if ((long) current + count > config.maxHomes())
                return Result.fail("home.full", Map.of("max", String.valueOf(config.maxHomes())));
            long price = HomePricing.totalCents(paid, count, config.homeFirstExtraSlot(), config.homePriceMultiplier());
            if (expectedPrice >= 0 && expectedPrice != price) return Result.fail("home.price-changed", Map.of());
            try {
                if (price > 0 && !economy.withdraw(owner, player.getName(), price))
                    return Result.fail("home.cannot-afford", Map.of("price", Money.formatNumber(price),
                            "balance", Money.formatNumber(economy.getBalanceExact(owner))));
            } catch (RuntimeException ex) {
                LOG.log(Level.SEVERE, "Could not charge for home slots", ex);
                return Result.fail("home.storage-error", Map.of());
            }
            try { store.setPurchasedHomeSlots(owner, paid + count); }
            catch (RuntimeException ex) {
                try { if (price > 0) economy.deposit(owner, player.getName(), price); }
                catch (RuntimeException refund) { ex.addSuppressed(refund); }
                LOG.log(Level.SEVERE, "Could not persist home slots; refund attempted for " + owner, ex);
                return Result.fail("home.storage-error", Map.of());
            }
            return Result.ok("home.slots-bought", Map.of("count", String.valueOf(count),
                    "price", Money.formatNumber(price), "available", String.valueOf(capacity(owner, bonus))));
        }
    }

    public Result delete(Player player, String raw) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            HomeLocation home = resolve(player, raw);
            if (home == null) return Result.fail("home.not-found", Map.of("name", String.valueOf(raw)));
            return deleteInternal(owner, home);
        }
    }
    public Result deleteSlot(Player player, int slot) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            initialize(owner);
            HomeLocation home = slotInternal(owner, slot);
            if (home == null) return Result.fail("home.not-found", Map.of("name", String.valueOf(slot)));
            return deleteInternal(owner, home);
        }
    }
    public Result deleteIfUnchanged(Player player, HomeLocation expected) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            initialize(owner);
            if (!matches(owner, expected)) return changed();
            return deleteInternal(owner, expected);
        }
    }
    private Result deleteInternal(UUID owner, HomeLocation home) {
        try { store.removeHome(owner, home.name()); }
        catch (RuntimeException ex) { LOG.log(Level.SEVERE, "Could not delete home", ex); return Result.fail("home.storage-error", Map.of()); }
        return Result.ok("home.deleted", Map.of("name", home.name()));
    }
    private HomeLocation resolve(Player player, String raw) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) { initialize(owner); return find(owner, raw); }
    }
    private static Result changed() { return Result.fail("home.changed", Map.of()); }
    private boolean matches(UUID owner, HomeLocation expected) {
        return expected != null && expected.owner().equals(owner) && expected.equals(slotInternal(owner, expected.slot()));
    }
    public boolean unchanged(Player player, HomeLocation expected) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) { initialize(owner); return matches(owner, expected); }
    }
    public Result teleport(Player player, String raw) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            HomeLocation home = resolve(player, raw);
            if (home == null) return Result.fail("home.not-found", Map.of("name", String.valueOf(raw)));
            return teleportInternal(player, home);
        }
    }
    public Result teleportIfUnchanged(Player player, HomeLocation expected) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            initialize(owner);
            if (!matches(owner, expected)) return changed();
            return teleportInternal(player, expected);
        }
    }
    private Result teleportInternal(Player player, HomeLocation home) {
        World world = Bukkit.getWorld(home.world());
        if (world == null) return Result.fail("home.world-missing", Map.of("name", home.name()));
        Map<String, String> values = Map.of("name", home.name());
        try {
            player.teleportAsync(new Location(world, home.x(), home.y(), home.z(), home.yaw(), home.pitch()))
                    .whenComplete((success, error) -> dev.superseller.veltryx.util.PlatformScheduler.runForPlayer(player, () -> {
                        if (error != null) LOG.log(Level.WARNING, "Home teleport failed for " + player.getUniqueId(), error);
                        messages.send(player, error == null && Boolean.TRUE.equals(success)
                                ? "home.teleported" : "home.teleport-failed", values);
                    }));
            return Result.ok("home.teleport-started", values);
        } catch (RuntimeException ex) {
            LOG.log(Level.WARNING, "Could not start home teleport for " + player.getUniqueId(), ex);
            return Result.fail("home.teleport-failed", values);
        }
    }

    /** Legacy named-home rename remains available; location, slot and icon stay attached. */
    public Result rename(Player player, String rawOld, String rawNew) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            HomeLocation home = resolve(player, rawOld);
            if (home == null) return Result.fail("home.not-found", Map.of("name", String.valueOf(rawOld)));
            return renameInternal(owner, home, rawNew);
        }
    }
    public Result renameIfUnchanged(Player player, HomeLocation expected, String rawNew) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            initialize(owner);
            if (!matches(owner, expected)) return changed();
            return renameInternal(owner, expected, rawNew);
        }
    }
    private Result renameInternal(UUID owner, HomeLocation home, String rawNew) {
        String next = HomePricing.normalizeName(rawNew);
        if (next == null) return Result.fail("home.invalid-name", Map.of());
        if (!next.equals(home.name()) && byName(owner, next) != null)
            return Result.fail("home.name-taken", Map.of("name", next));
        try { if (!next.equals(home.name())) store.renameHome(owner, home.name(), next); }
        catch (RuntimeException ex) { LOG.log(Level.SEVERE, "Could not rename home", ex); return Result.fail("home.storage-error", Map.of()); }
        return Result.ok("home.renamed", Map.of("name", next, "old", home.name()));
    }
    public Result setIcon(Player player, String rawName, String materialName) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            HomeLocation home = resolve(player, rawName);
            return setIconInternal(owner, home, rawName, materialName);
        }
    }
    public Result setIconSlot(Player player, int slot, String materialName) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            initialize(owner);
            return setIconInternal(owner, slotInternal(owner, slot), String.valueOf(slot), materialName);
        }
    }
    public Result setIconIfUnchanged(Player player, HomeLocation expected, String materialName) {
        UUID owner = player.getUniqueId();
        synchronized (lock(owner)) {
            initialize(owner);
            if (!matches(owner, expected)) return changed();
            return setIconInternal(owner, expected, expected.name(), materialName);
        }
    }
    private Result setIconInternal(UUID owner, HomeLocation home, String reference, String materialName) {
        if (home == null) return Result.fail("home.not-found", Map.of("name", String.valueOf(reference)));
        Material material = materialName == null ? null : Material.matchMaterial(materialName);
        if (materialName != null && (material == null || !material.isItem() || material == Material.AIR))
            return Result.fail("home.bad-icon", Map.of("icon", String.valueOf(materialName)));
        try { store.setHomeIcon(owner, home.name(), material == null ? null : material.name()); }
        catch (RuntimeException ex) { LOG.log(Level.SEVERE, "Could not save home icon", ex); return Result.fail("home.storage-error", Map.of()); }
        return Result.ok("home.icon-set", Map.of("name", home.name(), "icon", material == null ? "default" : material.name()));
    }
    public String icon(UUID owner, String name) { return store.homeIcon(owner, name); }
}
