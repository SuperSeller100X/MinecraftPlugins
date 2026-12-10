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

    public ItemStack create(Identity identity) { return create(identity, 1); }

    /** Each item is one claim on a member of the identity's unplaced group. */
    public ItemStack create(Identity identity, int count) {
        ItemStack item = new ItemStack(Material.SPAWNER, 1);
        if (count < 1 || count > item.getMaxStackSize()) throw new IllegalArgumentException("invalid item stack size");
        item.setAmount(count);
        ItemMeta meta = item.getItemMeta();
        if (meta == null) throw new IllegalStateException("Spawner item has no metadata");
        meta.displayName(Txt.legacy("§b" + identity.type().displayName() + " Spawner"));
        // Do not include the changing group size in the lore: split pieces of
        // the same group must still be naturally stackable in an inventory.
        meta.lore(Txt.legacy(List.of("§7Each item represents one permanent spawner.",
                "§7Place or add to a matching placed spawner.",
                "§7Right-click after placing to view loot and change mode.",
                "§7Mine with Silk Touch to recover its stack and storage.")));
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

    /** A non-purchasable GUI icon, without the identity tag. */
    public ItemStack icon(SpawnerType type) {
        ItemStack item = new ItemStack(Material.SPAWNER, 1);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Txt.legacy("§b" + type.displayName() + " Spawner"));
            meta.lore(Txt.legacy(List.of("§6Price: §b1,000 shards", "§7Permanent; works at any light level.",
                    "§7Switch between mob and inventory modes.", "§eClick to buy")));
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

    /** Configure both the current spawn and the potential list to ignore light. */
    public boolean configure(Block block, Identity identity) {
        return configure(block, identity, 1, SpawnerStore.Mode.SPAWNER);
    }
    public boolean configure(Block block, Identity identity, int count, SpawnerStore.Mode mode) {
        if (!(block.getState() instanceof CreatureSpawner spawner)) return false;
        try {
            spawner.setSpawnedType(identity.type().entityType());
            EntitySnapshot snapshot = spawner.getSpawnedEntity();
            if (snapshot == null) return false;
            SpawnerEntry entry = new SpawnerEntry(snapshot, 1, new SpawnRule(0, 15, 0, 15));
            spawner.setSpawnedEntity(entry);
            // Vanilla picks from potential spawns when resetting its timer.
            spawner.setPotentialSpawns(List.of(entry));
            setCounts(spawner, count, mode);
            write(spawner.getPersistentDataContainer(), identity);
            return spawner.update(true, false);
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "Could not configure custom spawner " + identity.id(), e);
            return false;
        }
    }

    /** Update only spawn parameters, retaining the tile's loot/type metadata. Must run on the block's region. */
    public boolean updateCounts(Block block, Identity identity, int count, SpawnerStore.Mode mode) {
        if (!(block.getState() instanceof CreatureSpawner spawner) || !identity.equals(identity(spawner))) return false;
        try {
            setCounts(spawner, count, mode);
            return spawner.update(true, false);
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not update spawner stack " + identity.id(), ex);
            return false;
        }
    }
    public static int spawnCount(int count, SpawnerStore.Mode mode) {
        return 4 * (mode == SpawnerStore.Mode.SPAWNER ? count : 1);
    }
    public static int nearbyLimit(int count, SpawnerStore.Mode mode) {
        return 6 * (mode == SpawnerStore.Mode.SPAWNER ? count : 1);
    }
    private static void setCounts(CreatureSpawner spawner, int count, SpawnerStore.Mode mode) {
        if (count < 1 || count > SpawnerStore.MAX_STACK || mode == null) throw new IllegalArgumentException("invalid spawner stack");
        spawner.setSpawnCount(spawnCount(count, mode));
        spawner.setMaxNearbyEntities(nearbyLimit(count, mode));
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
