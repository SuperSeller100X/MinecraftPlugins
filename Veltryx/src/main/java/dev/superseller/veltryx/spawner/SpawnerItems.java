package dev.superseller.veltryx.spawner;

import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.block.spawner.SpawnRule;
import org.bukkit.block.spawner.SpawnerEntry;
import org.bukkit.entity.EntitySnapshot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import dev.superseller.veltryx.util.Txt;

/** Tags permanent custom spawners, both as items and placed tile states. */
public final class SpawnerItems {
    public record Identity(UUID id, SpawnerType type) { }

    private final NamespacedKey idKey;
    private final NamespacedKey typeKey;
    private final NamespacedKey itemVersionKey;
    private final Logger logger;

    public SpawnerItems(Plugin plugin) {
        idKey = new NamespacedKey(plugin, "custom_spawner_id");
        typeKey = new NamespacedKey(plugin, "custom_spawner_type");
        itemVersionKey = new NamespacedKey(plugin, "custom_spawner_item_version");
        logger = plugin.getLogger();
    }

    private static final List<String> ITEM_LORE = List.of("§7Each item represents one permanent spawner.",
            "§7Place or add to a matching placed spawner.", "§7Right-click after placing to view stored loot.",
            "§7Mine with Silk Touch to recover its stack and storage.");
    private static final List<String> LEGACY_ITEM_LORE = List.of("§7Legacy item: represents its stored spawner group.",
            "§7Place or add to a matching placed spawner.", "§7Right-click after placing to view stored loot.",
            "§7Mine with Silk Touch to recover its stack and storage.");
    private static final List<String> OLD_ITEM_LORE = List.of("§7Each item represents one permanent spawner.",
            "§7Place or add to a matching placed spawner.", "§7Right-click after placing to view loot and change mode.",
            "§7Mine with Silk Touch to recover its stack and storage.");
    private static final List<String> OLD_SINGLE_LORE = List.of("§7Permanent custom spawner",
            "§7Right-click after placing to view loot and change mode.",
            "§7Mine with Silk Touch to pick it up with its storage.");
    private static final List<String> OLD_GROUP_TAIL = List.of("§7Place onto a matching spawner to stack.",
            "§7Right-click after placing to view loot and change mode.",
            "§7Mine with Silk Touch to pick it up with its storage.");

    public ItemStack create(Identity identity) { return create(identity, 1); }

    /** Each item is one claim on a member of the identity's unplaced group. */
    public ItemStack create(Identity identity, int count) { return create(identity, count, false); }

    private ItemStack create(Identity identity, int count, boolean oldLore) {
        ItemStack item = new ItemStack(Material.SPAWNER, 1);
        if (count < 1 || count > item.getMaxStackSize()) throw new IllegalArgumentException("invalid item stack size");
        item.setAmount(count);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) throw new IllegalStateException("Spawner item has no metadata");
        meta.displayName(Txt.legacy("§b" + identity.type().displayName() + " Spawner"));
        // Do not include the changing group size in the lore: split pieces of
        // the same group must still be naturally stackable in an inventory.
        meta.lore(Txt.legacy(oldLore ? OLD_ITEM_LORE : ITEM_LORE));
        write(meta.getPersistentDataContainer(), identity);
        meta.getPersistentDataContainer().set(itemVersionKey, PersistentDataType.INTEGER, 1);
        if (!item.setItemMeta(meta)) throw new IllegalStateException("Could not tag spawner item");
        return item;
    }

    /** Split large placed stacks into normal-size Minecraft item stacks. */
    public List<ItemStack> createStacks(Identity identity, int count) {
        if (count < 1 || count > SpawnerStore.MAX_STACK) throw new IllegalArgumentException("invalid spawner count");
        int maximum = new ItemStack(Material.SPAWNER).getMaxStackSize();
        if (maximum < 1) throw new IllegalStateException("Invalid spawner item maximum");
        List<ItemStack> result = new java.util.ArrayList<>();
        while (count > 0) {
            int amount = Math.min(maximum, count);
            result.add(create(identity, amount));
            count -= amount;
        }
        return List.copyOf(result);
    }

    public enum ItemFormat { LEGACY, TOKENS, UNSUPPORTED }
    /** Only unversioned items use the old one-item-means-whole-group format. */
    public ItemFormat format(ItemStack item) {
        if (identity(item) == null) return ItemFormat.UNSUPPORTED;
        PersistentDataContainer data = item.getItemMeta().getPersistentDataContainer();
        if (!data.has(itemVersionKey)) return ItemFormat.LEGACY;
        try {
            Integer version = data.get(itemVersionKey, PersistentDataType.INTEGER);
            return version != null && version == 1 ? ItemFormat.TOKENS : ItemFormat.UNSUPPORTED;
        } catch (IllegalArgumentException | ClassCastException ex) {
            return ItemFormat.UNSUPPORTED;
        }
    }
    public boolean tokenized(ItemStack item) { return format(item) == ItemFormat.TOKENS; }

    /** Update only exact formerly shipped items; never rewrite customized metadata. */
    public ItemStack upgradeLegacyLore(ItemStack item) {
        Identity identity = identity(item);
        if (identity == null || item.getAmount() <= 0) return item;
        ItemFormat format = format(item);
        if (format == ItemFormat.UNSUPPORTED) return item;
        ItemStack old = create(identity, 1, true);
        ItemMeta oldMeta = old.getItemMeta();
        if (format == ItemFormat.LEGACY) {
            oldMeta.getPersistentDataContainer().remove(itemVersionKey);
            if (!old.setItemMeta(oldMeta)) throw new IllegalStateException("Could not inspect old spawner lore");
        }
        boolean matches = item.isSimilar(old);
        if (!matches && format == ItemFormat.LEGACY) {
            oldMeta.lore(Txt.legacy(OLD_SINGLE_LORE));
            if (!old.setItemMeta(oldMeta)) throw new IllegalStateException("Could not inspect old spawner lore");
            matches = item.isSimilar(old);
            if (!matches) {
                // An older release included the stored group size in its lore.
                // Check the exact text and every other item attribute before upgrading.
                var lore = item.getItemMeta().lore();
                if (lore != null && lore.size() == 4 && lore.subList(1, 4).equals(Txt.legacy(OLD_GROUP_TAIL))) {
                    for (int count = 1; count <= SpawnerStore.MAX_STACK; count++) {
                        if (!lore.get(0).equals(Txt.legacy("§7Permanent custom spawner stack: §f"
                                + count + "/" + SpawnerStore.MAX_STACK))) continue;
                        oldMeta.lore(lore);
                        if (!old.setItemMeta(oldMeta)) throw new IllegalStateException("Could not inspect old spawner lore");
                        matches = item.isSimilar(old);
                        break;
                    }
                }
            }
        }
        if (!matches) return item;
        ItemStack updated = item.clone();
        ItemMeta meta = updated.getItemMeta();
        // Unversioned items can represent a whole group, not one component.
        meta.lore(Txt.legacy(format == ItemFormat.LEGACY ? LEGACY_ITEM_LORE : ITEM_LORE));
        if (!updated.setItemMeta(meta)) throw new IllegalStateException("Could not update old spawner lore");
        return updated;
    }

    /** Normalize old standard items before purchases/pickups so they still stack. */
    public void upgradeStorageLore(org.bukkit.inventory.PlayerInventory inventory) {
        ItemStack[] storage = inventory.getStorageContents();
        for (int i = 0; i < storage.length; i++) {
            ItemStack updated = upgradeLegacyLore(storage[i]);
            if (updated != storage[i]) inventory.setItem(i, updated);
        }
    }

    /** A non-purchasable GUI icon, without the identity tag. */
    public ItemStack icon(SpawnerType type) {
        ItemStack item = new ItemStack(Material.SPAWNER, 1);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Txt.legacy("§b" + type.displayName() + " Spawner"));
            meta.lore(Txt.legacy(List.of("§6Price: §b1,000 shards", "§7Permanent; works at any light level.",
                    "§7Automatically stores generated loot.", "§eClick to buy")));
            item.setItemMeta(meta);
        }
        return item;
    }

    public Identity identity(ItemStack item) {
        if (item == null || item.getType() != Material.SPAWNER) return null;
        ItemMeta meta = item.getItemMeta();
        return meta == null ? null : read(meta.getPersistentDataContainer());
    }

    public Identity identity(Block block) {
        if (block == null || block.getType() != Material.SPAWNER) return null;
        return block.getState() instanceof CreatureSpawner spawner ? identity(spawner) : null;
    }

    public Identity identity(CreatureSpawner spawner) {
        return spawner == null ? null : read(spawner.getPersistentDataContainer());
    }

    /** Native attempts stay at vanilla counts; each attempt produces one loot roll per stacked spawner. */
    public static final int SPAWN_COUNT = 4, NEARBY_LIMIT = 6;

    /** Configure both the current spawn and the potential list to ignore light. */
    public boolean configure(Block block, Identity identity) {
        return configure(block, identity, 1);
    }
    public boolean configure(Block block, Identity identity, int count) {
        if (!(block.getState() instanceof CreatureSpawner spawner)) return false;
        try {
            spawner.setSpawnedType(identity.type().entityType());
            EntitySnapshot snapshot = spawner.getSpawnedEntity();
            if (snapshot == null) return false;
            SpawnerEntry entry = new SpawnerEntry(snapshot, 1, new SpawnRule(0, 15, 0, 15));
            spawner.setSpawnedEntity(entry);
            // Vanilla picks from potential spawns when resetting its timer.
            spawner.setPotentialSpawns(List.of(entry));
            setCounts(spawner, count);
            write(spawner.getPersistentDataContainer(), identity);
            return spawner.update(true, false);
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "Could not configure custom spawner " + identity.id(), e);
            return false;
        }
    }

    /** Update only spawn parameters, retaining the tile's loot/type metadata. Must run on the block's region. */
    public boolean updateCounts(Block block, Identity identity, int count) {
        if (!(block.getState() instanceof CreatureSpawner spawner) || !identity.equals(identity(spawner))) return false;
        try {
            setCounts(spawner, count);
            return spawner.update(true, false);
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not update spawner stack " + identity.id(), ex);
            return false;
        }
    }
    private static void setCounts(CreatureSpawner spawner, int count) {
        if (count < 1 || count > SpawnerStore.MAX_STACK) throw new IllegalArgumentException("invalid spawner stack");
        spawner.setSpawnCount(SPAWN_COUNT);
        spawner.setMaxNearbyEntities(NEARBY_LIMIT);
    }

    private void write(PersistentDataContainer pdc, Identity identity) {
        pdc.set(idKey, PersistentDataType.STRING, identity.id().toString());
        pdc.set(typeKey, PersistentDataType.STRING, identity.type().name());
    }

    private Identity read(PersistentDataContainer pdc) {
        if (pdc == null) return null;
        String raw = pdc.get(idKey, PersistentDataType.STRING);
        SpawnerType type = SpawnerType.parse(pdc.get(typeKey, PersistentDataType.STRING));
        if (raw == null || type == null) return null;
        try { return new Identity(UUID.fromString(raw), type); }
        catch (IllegalArgumentException e) { return null; }
    }
}
