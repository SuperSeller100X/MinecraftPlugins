package dev.superseller.veltryx.collectibles;

import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.util.Txt;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Identifies owner-bound items; malformed markers are protected and invalid. */
public final class CollectibleItems {
    private static final NamespacedKey ID = Objects.requireNonNull(NamespacedKey.fromString("veltryx:collectible"));
    private static final NamespacedKey OWNER = Objects.requireNonNull(NamespacedKey.fromString("veltryx:collectible_owner"));
    private static final CollectibleCatalog CATALOG = new CollectibleCatalog();
    private final DataStore store;
    public CollectibleItems(DataStore store) { this.store = store; }

    /** Preview has no ownership marker and cannot be taken from the menu. */
    public static ItemStack preview(CollectibleCatalog.Entry entry, List<String> lore) {
        ItemStack stack = new ItemStack(entry.material(), 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) throw new IllegalStateException("Collectible metadata unavailable");
        meta.displayName(Txt.legacy(entry.displayName())); meta.lore(Txt.legacy(lore)); meta.setItemModel(entry.model());
        if (!stack.setItemMeta(meta)) throw new IllegalStateException("Could not create collectible preview");
        return stack;
    }
    public ItemStack create(CollectibleCatalog.Entry entry, UUID owner) {
        if (entry == null || owner == null || !store.ownsCollectible(owner, entry.id())) throw new IllegalArgumentException("Collectible not owned");
        ItemStack stack = preview(entry, List.of("§7Owner-bound collectible", "§7Equip it in your helmet slot."));
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) throw new IllegalStateException("Collectible metadata unavailable");
        meta.setItemModel(entry.model());
        // A model-less equipment asset renders the item model on the head,
        // unlike a carved pumpkin it does not apply a pumpkin camera overlay.
        var equippable = meta.getEquippable();
        equippable.setSlot(org.bukkit.inventory.EquipmentSlot.HEAD);
        equippable.setModel(null);
        equippable.setDispensable(false); equippable.setEquipOnInteract(false);
        equippable.setDamageOnHurt(false); equippable.setSwappable(true);
        meta.setEquippable(equippable); meta.setMaxStackSize(1);
        meta.getPersistentDataContainer().set(ID, PersistentDataType.STRING, entry.id());
        meta.getPersistentDataContainer().set(OWNER, PersistentDataType.STRING, owner.toString());
        if (!stack.setItemMeta(meta) || !validFor(stack, owner)) throw new IllegalStateException("Could not bind collectible item");
        return stack;
    }
    /** True even if the PDC is malformed or the model marker was stripped. */
    public static boolean marked(ItemStack stack) {
        if (stack == null || stack.getAmount() <= 0 || stack.getType().isAir()) return false;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return false;
        var data = meta.getPersistentDataContainer();
        return data.has(ID) || data.has(OWNER) || CATALOG.knownModel(meta.getItemModel());
    }
    public boolean validFor(ItemStack stack, UUID player) {
        return validForMaterial(stack, player, false);
    }

    /** The old paper hat must meet every ownership/model check before conversion. */
    private boolean validForMaterial(ItemStack stack, UUID player, boolean legacyPaper) {
        if (!marked(stack) || player == null) return false;
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) return false;
        String id = meta.getPersistentDataContainer().get(ID, PersistentDataType.STRING);
        String owner = meta.getPersistentDataContainer().get(OWNER, PersistentDataType.STRING);
        CollectibleCatalog.Entry entry = CATALOG.find(id);
        if (entry == null || !player.toString().equals(owner) || !store.ownsCollectible(player, id)) return false;
        if (legacyPaper ? !"christmas_hat".equals(id) || stack.getType() != org.bukkit.Material.PAPER
                : stack.getType() != entry.material()) return false;
        return entry.model().equals(meta.getItemModel()) && meta.hasEquippable()
                && meta.getEquippable().getSlot() == org.bukkit.inventory.EquipmentSlot.HEAD
                && meta.getEquippable().getModel() == null;
    }

    /** Preserve all item components, including custom metadata, or retain the old item for retry. */
    private ItemStack migratePaperHat(ItemStack old, UUID owner) {
        ItemStack converted = old.withType(org.bukkit.Material.LEATHER_HELMET);
        if (converted.getAmount() != old.getAmount() || !validFor(converted, owner)
                || !converted.withType(org.bukkit.Material.PAPER).isSimilar(old)) {
            // Sanitizers and death handling catch this and keep the original;
            // an unusual server must not silently delete or strip a real hat.
            throw new IllegalStateException("Could not safely migrate the paper Christmas Hat");
        }
        return converted;
    }
    /** Detect markers inside bundles and block-entity item inventories too. */
    public static boolean containsBound(ItemStack stack) {
        try { return containsBound(stack, 0, new int[] {0}); }
        catch (RuntimeException ex) { return true; } // unusual/invalid metadata: fail closed
    }
    private static boolean containsBound(ItemStack stack, int depth, int[] visited) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) return false;
        if (++visited[0] > 512 || depth > 12) return true;
        if (marked(stack)) return true;
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof BundleMeta bundle && bundle.hasItems())
            for (ItemStack child : bundle.getItems()) if (containsBound(child, depth + 1, visited)) return true;
        if (meta instanceof BlockStateMeta block && block.hasBlockState()) {
            var state = block.getBlockState();
            Inventory contents = state instanceof io.papermc.paper.block.TileStateInventoryHolder tile
                    ? tile.getSnapshotInventory() : state instanceof InventoryHolder holder ? holder.getInventory() : null;
            if (contents != null) for (ItemStack child : contents.getContents()) if (containsBound(child, depth + 1, visited)) return true;
        }
        return false;
    }
    /** Remove invalid nested identities without discarding unrelated container contents. */
    public ItemStack removeInvalid(ItemStack stack, UUID owner) { return removeInvalid(stack, owner, 0, new int[] {0}); }
    private ItemStack removeInvalid(ItemStack stack, UUID owner, int depth, int[] visited) {
        if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) return stack;
        if (++visited[0] > 512 || depth > 12) throw new IllegalStateException("Collectible container nesting too large");
        if (marked(stack)) {
            // Migration must precede exact-material validation, including for
            // hats inside bundles/containers and in death drops.
            if (validForMaterial(stack, owner, true)) return migratePaperHat(stack, owner);
            return validFor(stack, owner) ? stack : null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta instanceof BundleMeta bundle && bundle.hasItems()) {
            List<ItemStack> before = bundle.getItems(), after = new java.util.ArrayList<>(); boolean changed = false;
            for (ItemStack child : before) {
                ItemStack cleaned = removeInvalid(child, owner, depth + 1, visited);
                if (cleaned != child) changed = true;
                if (cleaned != null) after.add(cleaned);
            }
            if (!changed) return stack;
            ItemStack probe = stack.clone(); BundleMeta probeMeta = (BundleMeta) probe.getItemMeta();
            probeMeta.setItems(probeMeta.getItems());
            if (!probe.setItemMeta(probeMeta) || !probe.isSimilar(stack)) throw new IllegalStateException("Cannot safely rewrite bundle metadata");
            ItemStack result = stack.clone(); BundleMeta resultMeta = (BundleMeta) result.getItemMeta();
            resultMeta.setItems(after);
            if (!result.setItemMeta(resultMeta)) throw new IllegalStateException("Could not save bundle metadata");
            return result;
        }
        if (meta instanceof BlockStateMeta block && block.hasBlockState()) {
            var state = block.getBlockState();
            Inventory contents = state instanceof io.papermc.paper.block.TileStateInventoryHolder tile
                    ? tile.getSnapshotInventory() : state instanceof InventoryHolder holder ? holder.getInventory() : null;
            if (contents == null) return stack;
            // Test a no-op metadata round-trip before changing any detached state.
            ItemStack probe = stack.clone(); BlockStateMeta probeMeta = (BlockStateMeta) probe.getItemMeta();
            probeMeta.setBlockState(state);
            if (!probe.setItemMeta(probeMeta) || !probe.isSimilar(stack)) {
                if (containsBound(stack)) throw new IllegalStateException("Cannot safely rewrite container metadata");
                return stack;
            }
            boolean changed = false;
            for (int i = 0; i < contents.getSize(); i++) {
                ItemStack old = contents.getItem(i), cleaned = removeInvalid(old, owner, depth + 1, visited);
                if (old != cleaned) { contents.setItem(i, cleaned); changed = true; }
            }
            if (!changed) return stack;
            ItemStack result = stack.clone(); BlockStateMeta resultMeta = (BlockStateMeta) result.getItemMeta();
            resultMeta.setBlockState(state);
            if (!result.setItemMeta(resultMeta)) throw new IllegalStateException("Could not save container metadata");
            return result;
        }
        return stack;
    }
    public static boolean isBundle(ItemStack stack) {
        return stack != null && stack.getItemMeta() instanceof BundleMeta;
    }
}
