package dev.superseller.veltryx.shop;

import dev.superseller.veltryx.economy.EconomyService;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;

/** Sells only deposited stacks using an independent price list. */
public final class SellService {
    private static final Logger LOG = Logger.getLogger(SellService.class.getName());
    private static final int MAX_DEPTH = 16, MAX_ITEMS = 20_000;
    private final EconomyService economy;
    private final SellPrices prices;
    private final java.util.function.IntSupplier bonusPercent;
    public record Result(int sold, BigInteger earned, String failKey) {
        public boolean ok() { return failKey == null; }
        private static Result fail(String key) { return new Result(0, BigInteger.ZERO, key); }
    }
    private static final class Plan {
        BigInteger earned = BigInteger.ZERO;
        int sold, visited;
        final Map<String, Long> prices;
        final List<ItemStack> returned = new ArrayList<>(), consumed = new ArrayList<>();
        Plan(Map<String, Long> prices) { this.prices = prices; }
    }
    public SellService(EconomyService economy, SellPrices prices) { this(economy, prices, () -> 0); }
    public SellService(EconomyService economy, SellPrices prices, java.util.function.IntSupplier bonusPercent) {
        this.economy = economy; this.prices = prices; this.bonusPercent = java.util.Objects.requireNonNull(bonusPercent, "bonusPercent");
    }
    public SellPrices prices() { return prices; }
    /** Apply one percentage to the complete sale, rounded half up to the nearest cent. */
    public static BigInteger withBonus(BigInteger cents, int percent) {
        if (cents.signum() < 0 || percent < 0 || percent > 100) throw new IllegalArgumentException("Invalid sale bonus");
        return cents.add(cents.multiply(BigInteger.valueOf(percent)).add(BigInteger.valueOf(50)).divide(BigInteger.valueOf(100)));
    }
    public BigInteger balance(Player p) { return economy.getBalanceExact(p.getUniqueId()); }
    public long unit(ItemStack stack) { return unit(stack, prices.snapshot()); }
    private long unit(ItemStack stack, Map<String, Long> priceSnapshot) {
        if (empty(stack) || stack.getType().isLegacy() || !stack.getType().isItem() || auctionOnly(stack)) return 0;
        long base = priceSnapshot.getOrDefault(stack.getType().name(), 0L);
        return base <= 0 ? 0 : Math.max(1L, ItemValue.valueCents(base, 0, stack));
    }
    /** Custom identity, names/lore, and all spawners must be traded on the AH. */
    public static boolean auctionOnly(ItemStack stack) {
        if (empty(stack)) return false;
        if (identityProtected(stack)) return true;
        ItemMeta meta = stack.getItemMeta();
        return meta != null && (meta.displayName() != null || meta.hasItemName()
                || (meta.lore() != null && !meta.lore().isEmpty()));
    }
    private static boolean identityProtected(ItemStack stack) {
        if (stack.getType() == Material.SPAWNER) return true;
        ItemMeta meta = stack.getItemMeta();
        return meta != null && (!meta.getPersistentDataContainer().getKeys().isEmpty()
                || meta.hasCustomModelDataComponent() || meta.hasItemModel()
                || meta.hasAttributeModifiers() || meta.isUnbreakable());
    }
    private static boolean empty(ItemStack s) { return s == null || s.getType().isAir() || s.getAmount() <= 0; }

    /**
     * Produce the unsold remainder without mutating the original. A filled
     * container is retained, with unsold items in their original slots; its
     * shell is never sold in the same operation that emptied it.
     */
    private ItemStack plan(ItemStack input, int depth, Plan plan) {
        if (empty(input)) return null;
        if (++plan.visited > MAX_ITEMS || depth > MAX_DEPTH) throw new IllegalArgumentException("Container nesting too large");
        ItemStack copy = input.clone();
        if (identityProtected(copy)) return copy;
        ItemMeta meta = copy.getItemMeta();
        if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
            if (copy.getAmount() != 1) throw new IllegalArgumentException("Stacked filled bundle");
            // Some component implementations may normalize or drop data when
            // writing contents. Leave the original untouched unless a no-op
            // metadata round trip preserves every aspect of the stack.
            ItemStack probe = copy.clone();
            BundleMeta probeMeta = (BundleMeta) probe.getItemMeta();
            probeMeta.setItems(probeMeta.getItems());
            if (!probe.setItemMeta(probeMeta) || !probe.isSimilar(copy)) return copy;
            List<ItemStack> remainder = new ArrayList<>();
            for (ItemStack item : bundle.getItems()) {
                ItemStack unsold = plan(item, depth + 1, plan);
                if (!empty(unsold)) remainder.add(unsold);
            }
            bundle.setItems(remainder);
            if (!copy.setItemMeta(bundle)) throw new IllegalStateException("Could not preserve bundle metadata");
            return copy;
        }
        if (meta instanceof BlockStateMeta block && block.hasBlockState()) {
            org.bukkit.block.BlockState state = block.getBlockState();
            // Unknown block-entity data, plugin identities and deferred loot must not be destroyed.
            if (state instanceof org.bukkit.block.TileState tile && !tile.getPersistentDataContainer().getKeys().isEmpty()) return copy;
            if (state instanceof org.bukkit.loot.Lootable loot && loot.getLootTable() != null) return copy;
            if (!(state instanceof InventoryHolder holder)) return copy;
            // Block-state APIs may not expose arbitrary third-party NBT. A
            // no-op snapshot round trip catches data that would be lost when
            // applying a changed inventory, and fails closed for that item.
            ItemStack probe = copy.clone();
            BlockStateMeta probeMeta = (BlockStateMeta) probe.getItemMeta();
            probeMeta.setBlockState(state);
            if (!probe.setItemMeta(probeMeta) || !probe.isSimilar(copy)) return copy;
            Inventory inventory = state instanceof io.papermc.paper.block.TileStateInventoryHolder tile
                    ? tile.getSnapshotInventory() : holder.getInventory();
            ItemStack[] contents = inventory.getContents();
            boolean filled = false;
            for (ItemStack item : contents) if (!empty(item)) { filled = true; break; }
            if (filled) {
                if (copy.getAmount() != 1) throw new IllegalArgumentException("Stacked filled container");
                for (int i = 0; i < contents.length; i++)
                    if (!empty(contents[i])) inventory.setItem(i, plan(contents[i], depth + 1, plan));
                block.setBlockState(state);
                if (!copy.setItemMeta(block)) throw new IllegalStateException("Could not preserve container metadata");
                return copy;
            }
        }
        long unit = unit(copy, plan.prices);
        if (unit <= 0) return copy;
        plan.earned = plan.earned.add(BigInteger.valueOf(unit).multiply(BigInteger.valueOf(copy.getAmount())));
        plan.sold = Math.addExact(plan.sold, copy.getAmount());
        return null;
    }
    public Result sell(Player player, List<ItemStack> stacks) {
        Map<String, Long> priceSnapshot = prices.snapshot();
        if (priceSnapshot.isEmpty()) return Result.fail("sell.unavailable");
        Plan plan = new Plan(priceSnapshot);
        Set<ItemStack> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        try {
            for (ItemStack stack : stacks) if (stack != null && seen.add(stack)) {
                int before = plan.sold;
                ItemStack remainder = plan(stack, 0, plan);
                if (plan.sold != before) {
                    plan.consumed.add(stack);
                    if (!empty(remainder)) plan.returned.add(remainder);
                }
            }
        } catch (RuntimeException ex) {
            LOG.log(Level.WARNING, "Could not safely inspect deposited items; nothing sold", ex);
            return new Result(0, BigInteger.ZERO, "shop.transaction-error");
        }
        if (plan.sold == 0) return new Result(0, BigInteger.ZERO, "sell.nothing-sellable");
        try { plan.earned = withBonus(plan.earned, bonusPercent.getAsInt()); }
        catch (RuntimeException ex) {
            LOG.log(Level.SEVERE, "Could not calculate sale bonus; nothing sold", ex);
            return Result.fail("shop.transaction-error");
        }
        ItemStack[] before = player.getInventory().getStorageContents().clone();
        for (int i = 0; i < before.length; i++) if (before[i] != null) before[i] = before[i].clone();
        try {
            for (ItemStack item : plan.returned) if (!player.getInventory().addItem(item.clone()).isEmpty()) {
                player.getInventory().setStorageContents(before);
                return new Result(0, BigInteger.ZERO, "shop.no-space");
            }
            economy.depositExact(player.getUniqueId(), player.getName(), plan.earned);
        } catch (RuntimeException ex) {
            try { player.getInventory().setStorageContents(before); }
            catch (RuntimeException rollback) { ex.addSuppressed(rollback); }
            LOG.log(Level.SEVERE, "Could not complete deposited sale; items remain in the tray", ex);
            return new Result(0, BigInteger.ZERO, "shop.transaction-error");
        }
        for (ItemStack item : plan.consumed) item.setAmount(0);
        return new Result(plan.sold, plan.earned, null);
    }
}
