package dev.superseller.veltryx.shards;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import dev.superseller.veltryx.util.Txt;

/**
 * Builds shard items and reads their persistent data. Lifetimes are stored
 * per item as absolute real-world timestamps, so the self-destruct keeps
 * ticking while the holder is offline or the server is stopped.
 */
public final class ShardItems {

    /** Matches the item-model definition in the bundled ShardTools resource pack. */
    public static final NamespacedKey VOID_TOTEM_MODEL =
            java.util.Objects.requireNonNull(NamespacedKey.fromString("shardtools:void_totem"));
    private static final NamespacedKey VANILLA_TOTEM_MODEL = NamespacedKey.minecraft("totem_of_undying");
    public static final NamespacedKey SHARD_TRIDENT_MODEL =
            java.util.Objects.requireNonNull(NamespacedKey.fromString("veltryx:shard_trident"));
    private static final NamespacedKey VANILLA_TRIDENT_MODEL = NamespacedKey.minecraft("trident");

    private final NamespacedKey keyId;
    private final NamespacedKey keyCreated;
    private final NamespacedKey keyLifetime;
    private final NamespacedKey keyWarned;
    private final NamespacedKey keyAbilityOff;
    private final NamespacedKey keyEffectMinutes;

    public ShardItems(Plugin plugin) {
        this.keyId = new NamespacedKey(plugin, "sid");
        this.keyCreated = new NamespacedKey(plugin, "screated");
        this.keyLifetime = new NamespacedKey(plugin, "slife");
        this.keyWarned = new NamespacedKey(plugin, "swarned");
        this.keyAbilityOff = new NamespacedKey(plugin, "soff");
        this.keyEffectMinutes = new NamespacedKey(plugin, "seffmin");
    }

    /** Item id stored on the stack, or {@code null} for non-shard items. */
    public String itemId(ItemStack stack) {
        if (stack == null) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        return meta.getPersistentDataContainer().get(keyId, PersistentDataType.STRING);
    }

    public Long created(ItemStack stack) {
        ItemMeta meta = stack == null ? null : stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        return meta.getPersistentDataContainer().get(keyCreated, PersistentDataType.LONG);
    }

    public Long lifetime(ItemStack stack) {
        ItemMeta meta = stack == null ? null : stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        return meta.getPersistentDataContainer().get(keyLifetime, PersistentDataType.LONG);
    }

    /** The four previously issued 24-hour tools receive the same 48-hour lifetime. */
    public Long effectiveLifetime(ItemStack stack) {
        Long stored = lifetime(stack);
        return isLegacyTool(stack, stored) ? ShardCatalog.TOOL_LIFETIME_MS : stored;
    }

    private boolean isLegacyTool(ItemStack stack, Long stored) {
        if (stored == null || stored != ShardCatalog.LEGACY_TOOL_LIFETIME_MS || created(stack) == null) return false;
        String id = itemId(stack);
        return "shard_spear".equals(id) || "shard_trident".equals(id)
                || "shard_axe".equals(id) || "shard_pickaxe".equals(id);
    }

    public boolean expired(ItemStack stack, long nowMs) {
        Long created = created(stack);
        Long lifetime = effectiveLifetime(stack);
        return created != null && lifetime != null && ExpiryMath.expired(created, lifetime, nowMs);
    }

    /**
     * Extend old issued tools without resetting their purchase time or custom
     * metadata. Only the exact old built-in lore is replaced. Reset the two
     * old warning bits so their new 48-hour expiry can be announced as well.
     * If a server refuses the update, effectiveLifetime still prevents early
     * removal and a later sweep can retry.
     */
    public ItemStack upgradeLifetime(ItemStack original) {
        Long stored = lifetime(original);
        if (!isLegacyTool(original, stored)) return original;
        ItemStack updated = original.clone();
        ItemMeta meta = updated.getItemMeta();
        if (meta == null) return original;
        var data = meta.getPersistentDataContainer();
        Integer warned = data.get(keyWarned, PersistentDataType.INTEGER);
        List<net.kyori.adventure.text.Component> oldLore = meta.lore();
        if (oldLore != null) {
            List<net.kyori.adventure.text.Component> lore = new ArrayList<>(oldLore);
            var oldLine = Txt.legacy("§8Self-destructs §c24 hours §8after purchase.");
            var newLine = expiryLore(ShardCatalog.TOOL_LIFETIME_MS);
            boolean changed = false;
            for (int i = 0; i < lore.size(); i++) {
                if (oldLine.equals(lore.get(i))) { lore.set(i, newLine); changed = true; }
            }
            if (changed) meta.lore(lore);
        }
        data.set(keyLifetime, PersistentDataType.LONG, ShardCatalog.TOOL_LIFETIME_MS);
        if (warned != null) data.set(keyWarned, PersistentDataType.INTEGER, warned & ~3);
        if (!updated.setItemMeta(meta) || !Long.valueOf(ShardCatalog.TOOL_LIFETIME_MS).equals(lifetime(updated))) return original;

        // Verify a reversible no-op for everything except our intended edits.
        ItemStack probe = updated.clone();
        ItemMeta probeMeta = probe.getItemMeta();
        if (probeMeta == null) return original;
        var probeData = probeMeta.getPersistentDataContainer();
        probeData.set(keyLifetime, PersistentDataType.LONG, stored);
        if (warned != null) probeData.set(keyWarned, PersistentDataType.INTEGER, warned);
        if (oldLore != null) probeMeta.lore(oldLore);
        if (!probe.setItemMeta(probeMeta) || !probe.isSimilar(original)) return original;
        return updated;
    }

    private static net.kyori.adventure.text.Component expiryLore(long lifetimeMs) {
        return Txt.legacy("§8Self-destructs §c" + (lifetimeMs / 3_600_000L) + " hours §8after purchase.");
    }

    /** True unless the holder switched the tool's ability off with /shard toggle. */
    public boolean abilityEnabled(ItemStack stack) {
        ItemMeta meta = stack == null ? null : stack.getItemMeta();
        if (meta == null) {
            return true;
        }
        Integer off = meta.getPersistentDataContainer().get(keyAbilityOff, PersistentDataType.INTEGER);
        return off == null || off == 0;
    }

    /** Flips the ability flag on the stack and returns the NEW enabled state. */
    public boolean toggleAbility(ItemStack stack) {
        boolean enable = !abilityEnabled(stack);
        ItemMeta meta = stack == null ? null : stack.getItemMeta();
        if (meta == null) {
            return true;
        }
        meta.getPersistentDataContainer().set(keyAbilityOff, PersistentDataType.INTEGER, enable ? 0 : 1);
        stack.setItemMeta(meta);
        return enable;
    }

    /** Bitset of already-sent expiry warnings. */
    public int warnedBits(ItemStack stack) {
        ItemMeta meta = stack == null ? null : stack.getItemMeta();
        if (meta == null) {
            return 0;
        }
        Integer bits = meta.getPersistentDataContainer().get(keyWarned, PersistentDataType.INTEGER);
        return bits == null ? 0 : bits;
    }

    public void markWarned(ItemStack stack, int bitIndex) {
        ItemMeta meta = stack == null ? null : stack.getItemMeta();
        if (meta == null) {
            return;
        }
        meta.getPersistentDataContainer().set(keyWarned, PersistentDataType.INTEGER,
                warnedBits(stack) | (1 << bitIndex));
        stack.setItemMeta(meta);
    }

    /** Haste effect duration in minutes stored on the potion, or null for the default. */
    public Long effectMinutes(ItemStack stack) {
        ItemMeta meta = stack == null ? null : stack.getItemMeta();
        if (meta == null) {
            return null;
        }
        Long minutes = meta.getPersistentDataContainer().get(keyEffectMinutes, PersistentDataType.LONG);
        return minutes == null || minutes <= 0L ? null : minutes;
    }

    /** Whether the server knows the material used by this entry. */
    public boolean available(ShardCatalog.Entry entry) {
        if (entry == null) return false;
        Material material = Material.matchMaterial(entry.material());
        return material != null && material != Material.AIR;
    }

    /**
     * Upgrade older Veltryx items without resetting their timestamp, lore,
     * enchantments, durability or other persistent metadata. Returns the
     * original object unchanged when no migration is needed.
     */
    public ItemStack upgradeLegacy(ItemStack original) {
        String id = itemId(original);
        if ("shard_spear".equals(id)) {
            Material spear = Material.matchMaterial("NETHERITE_SPEAR");
            if (spear == null || (original.getType() != Material.NETHERITE_SWORD && original.getType() != spear)) return original;
            boolean needsType = original.getType() != spear;
            boolean needsLunge = original.getEnchantmentLevel(Enchantment.LUNGE) <= 0;
            if (!needsType && !needsLunge) return original;
            ItemStack upgraded = original.clone();
            if (needsType) upgraded.setType(spear);
            if (!id.equals(itemId(upgraded)) || !retainsMetadata(original, upgraded)) return original;
            if (needsLunge) {
                ItemMeta meta = upgraded.getItemMeta();
                if (meta == null || !meta.addEnchant(Enchantment.LUNGE, 3, true) || !upgraded.setItemMeta(meta)
                        || upgraded.getEnchantmentLevel(Enchantment.LUNGE) != 3 || !id.equals(itemId(upgraded))) return original;
            }
            return upgraded;
        }
        boolean totem = "void_totem".equals(id) && original.getType() == Material.TOTEM_OF_UNDYING;
        boolean trident = "shard_trident".equals(id) && original.getType() == Material.TRIDENT;
        if (totem || trident) {
            ItemMeta oldMeta = original.getItemMeta();
            if (oldMeta == null) return original;
            NamespacedKey current = oldMeta.getItemModel();
            NamespacedKey vanilla = totem ? VANILLA_TOTEM_MODEL : VANILLA_TRIDENT_MODEL;
            // Respect an applied skin, an intentional custom model or custom
            // model-data selector. Migrate only the former vanilla appearance.
            if ((current != null && !current.equals(vanilla))
                    || oldMeta.hasCustomModelDataComponent()) return original;
            ItemStack upgraded = original.clone();
            ItemMeta meta = upgraded.getItemMeta();
            if (meta == null) return original;
            meta.setItemModel(totem ? VOID_TOTEM_MODEL : SHARD_TRIDENT_MODEL);
            return upgraded.setItemMeta(meta) ? upgraded : original;
        }
        return original;
    }

    private boolean retainsMetadata(ItemStack before, ItemStack after) {
        ItemMeta a = before.getItemMeta(), b = after.getItemMeta();
        if (a == null || b == null || !a.equals(b)) return false;
        if (!a.getPersistentDataContainer().equals(b.getPersistentDataContainer())
                || !a.getEnchants().equals(b.getEnchants())
                || !java.util.Objects.equals(a.displayName(), b.displayName())
                || !java.util.Objects.equals(a.lore(), b.lore())
                || !java.util.Objects.equals(a.getItemModel(), b.getItemModel())) return false;
        if (a instanceof org.bukkit.inventory.meta.Damageable) {
            return b instanceof org.bukkit.inventory.meta.Damageable
                    && ((org.bukkit.inventory.meta.Damageable) a).getDamage()
                    == ((org.bukkit.inventory.meta.Damageable) b).getDamage();
        }
        return true;
    }

    /**
     * Creates the purchasable item with a fresh lifetime.
     *
     * @param choiceIndex selects one of the entry's pick-one enchant
     *                    alternatives (0 = Fortune III, 1 = Silk Touch).
     */
    public ItemStack create(ShardCatalog.Entry entry, int choiceIndex) {
        if (!available(entry)) throw new IllegalArgumentException("Unavailable shard item");
        Material material = Material.matchMaterial(entry.material());
        ItemStack stack = new ItemStack(material, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) throw new IllegalStateException("Cannot create shard item metadata");
        applyAppearance(meta, entry);
        List<net.kyori.adventure.text.Component> lines = Txt.legacy(entry.lore());
        if (entry.expires()) lines.add(expiryLore(entry.lifetimeMs()));
        meta.lore(lines);
        for (ShardCatalog.EnchantSpec spec : entry.enchants()) {
            meta.addEnchant(spec.enchantment(), spec.level(), true);
        }
        if (entry.hasChoice()) {
            ShardCatalog.EnchantSpec chosen = entry.choice(choiceIndex);
            meta.addEnchant(chosen.enchantment(), chosen.level(), true);
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        long now = System.currentTimeMillis();
        pdc.set(keyId, PersistentDataType.STRING, entry.id());
        pdc.set(keyCreated, PersistentDataType.LONG, now);
        pdc.set(keyLifetime, PersistentDataType.LONG, entry.lifetimeMs());
        if (entry.behavior() == Behavior.HASTE_POTION) {
            pdc.set(keyEffectMinutes, PersistentDataType.LONG, 60L);
        }
        if (!stack.setItemMeta(meta) || !entry.id().equals(itemId(stack))
                || !Long.valueOf(now).equals(created(stack)) || !Long.valueOf(entry.lifetimeMs()).equals(lifetime(stack))) {
            throw new IllegalStateException("Could not save shard item metadata");
        }
        for (ShardCatalog.EnchantSpec spec : entry.enchants()) {
            if (stack.getEnchantmentLevel(spec.enchantment()) != spec.level())
                throw new IllegalStateException("Could not save required shard enchantment");
        }
        if (entry.hasChoice()) {
            ShardCatalog.EnchantSpec chosen = entry.choice(choiceIndex);
            if (stack.getEnchantmentLevel(chosen.enchantment()) != chosen.level())
                throw new IllegalStateException("Could not save chosen shard enchantment");
        }
        if ("void_totem".equals(entry.id())
                && !VOID_TOTEM_MODEL.equals(stack.getItemMeta().getItemModel())) {
            throw new IllegalStateException("Could not save Void Totem item model");
        }
        if ("shard_trident".equals(entry.id())
                && !SHARD_TRIDENT_MODEL.equals(stack.getItemMeta().getItemModel())) {
            throw new IllegalStateException("Could not save Shard Trident item model");
        }
        return stack;
    }

    /** Shop display icon: no persistent data, just the item + price lore. */
    public ItemStack displayIcon(ShardCatalog.Entry entry, long priceShards) {
        if (!available(entry)) {
            ItemStack unavailable = new ItemStack(Material.BARRIER, 1);
            ItemMeta meta = unavailable.getItemMeta();
            if (meta != null) {
                meta.displayName(Txt.legacy("§c" + entry.displayName()));
                meta.lore(Txt.legacy(List.of("§7Unavailable on this server version.")));
                unavailable.setItemMeta(meta);
            }
            return unavailable;
        }
        Material material = Material.matchMaterial(entry.material());
        ItemStack stack = new ItemStack(material, 1);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }
        applyAppearance(meta, entry);
        List<net.kyori.adventure.text.Component> lines = Txt.legacy(entry.lore());
        if (entry.expires()) lines.add(expiryLore(entry.lifetimeMs()));
        lines.add(Txt.legacy("§7Price: §6" + priceShards + " shards"));
        lines.add(Txt.legacy(entry.hasChoice() ? "§eClick to choose an enchantment" : "§eClick to buy"));
        meta.lore(lines);
        stack.setItemMeta(meta);
        return stack;
    }

    private void applyAppearance(ItemMeta meta, ShardCatalog.Entry entry) {
        boolean totem = "void_totem".equals(entry.id());
        meta.displayName(Txt.legacy((totem ? "§d" : "§b") + entry.displayName()));
        if (totem) meta.setItemModel(VOID_TOTEM_MODEL);
        else if ("shard_trident".equals(entry.id())) meta.setItemModel(SHARD_TRIDENT_MODEL);
    }

    /** True when the entry is a shard tool carrying a toggleable ability. */
    public boolean hasAbility(ShardCatalog.Entry entry) {
        return entry != null && (entry.behavior() == Behavior.AREA_MINE
                || entry.behavior() == Behavior.TREE_AXE
                || entry.behavior() == Behavior.LUNGE_SPEAR
                || entry.behavior() == Behavior.RIPTIDE_TRIDENT);
    }
}
