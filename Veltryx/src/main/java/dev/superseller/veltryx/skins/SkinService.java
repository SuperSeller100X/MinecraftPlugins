package dev.superseller.veltryx.skins;

import dev.superseller.veltryx.collectibles.CollectibleItems;
import dev.superseller.veltryx.rank.RankStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Skin entitlement is checked at use time; applying only changes the held item's model. */
public final class SkinService {
    public enum Result { APPLIED, UNAVAILABLE, UNKNOWN, NOT_OWNED, OG_ONLY, WRONG_ITEM, PROTECTED, CHANGED, FAILED }
    private final Path file;
    private final SkinOwnershipStore ownership;
    private final RankStore ranks;
    private final Logger logger;
    private volatile SkinCatalog catalog = SkinCatalog.empty();

    public SkinService(Path file, SkinOwnershipStore ownership, RankStore ranks, Logger logger) {
        this.file = file; this.ownership = ownership; this.ranks = ranks; this.logger = logger;
    }
    /** An invalid edit never replaces the last valid catalog. */
    public synchronized void reload() {
        try {
            catalog = SkinCatalog.load(file);
            if (catalog.ignoredShopEntries() > 0) {
                logger.warning("Ignoring Shard Trident definitions in skins.yml: it is a shard-shop item, not a skin. The file and old grants were not changed.");
            }
            if (catalog.entries().stream().anyMatch(entry -> entry.ranks().stream().anyMatch("OG"::equalsIgnoreCase))) {
                logger.warning("OG entries in skins.yml no longer grant skins automatically; use a direct grant or another rank.");
            }
        } catch (java.io.IOException | org.bukkit.configuration.InvalidConfigurationException | IllegalArgumentException ex) {
            logger.log(Level.SEVERE, "Could not load skins.yml; keeping the previous skin definitions", ex);
        }
    }
    public SkinCatalog catalog() { return catalog; }
    public SkinOwnershipStore ownership() { return ownership; }
    public boolean hasOg(UUID player) { return ranks.hasRank(player, "OG"); }
    public Result entitlement(UUID player, SkinCatalog.Entry entry) {
        if (!ownership.available()) return Result.UNAVAILABLE;
        if (entry == null || SkinCatalog.isShopTrident(entry.id(), entry.model())) return Result.UNKNOWN;
        // Direct grants work for every player regardless of rank, including
        // Theo and aliases of its model. Rank-based access remains separate.
        if (ownership.owns(player, entry.id())) return Result.APPLIED;
        if (entry.ogOnly() && !hasOg(player)) return Result.OG_ONLY;
        // OG itself never automatically grants a skin. Ignore it even in
        // existing configs without rewriting the owner's file.
        for (String rank : entry.ranks()) {
            if (!"OG".equalsIgnoreCase(rank) && ranks.hasRank(player, rank)) return Result.APPLIED;
        }
        return Result.NOT_OWNED;
    }
    public List<SkinCatalog.Entry> availableTo(UUID player) {
        List<SkinCatalog.Entry> result = new ArrayList<>();
        for (SkinCatalog.Entry entry : catalog.entries()) if (entitlement(player, entry) == Result.APPLIED) result.add(entry);
        return List.copyOf(result);
    }
    /** Must be called on the player's owning thread. No delivery, cooldown, or item factory. */
    public synchronized Result apply(Player player, String idOrName) {
        // Linearize eligibility and the model write with concurrent rank/grant
        // changes from other Folia regions. Configuration reload is serialized
        // by the service lock. No other path holds these locks in reverse order.
        synchronized (ranks) {
            synchronized (ownership) { return applyLocked(player, idOrName); }
        }
    }
    /** GUI previews must still match the active catalog at the moment of use. */
    public synchronized Result applyIfUnchanged(Player player, SkinCatalog.Entry expected) {
        if (expected == null || !expected.equals(catalog.find(expected.id()))) return Result.CHANGED;
        return apply(player, expected.id());
    }
    private Result applyLocked(Player player, String idOrName) {
        SkinCatalog.Entry entry = catalog.find(idOrName);
        Result entitled = entitlement(player.getUniqueId(), entry);
        if (entitled != Result.APPLIED) return entitled;
        ItemStack held = player.getInventory().getItemInMainHand();
        if (held == null || held.getAmount() <= 0 || held.getType() != entry.material()) return Result.WRONG_ITEM;
        // Owner-bound collectibles have a validated model and would otherwise
        // be invalidated by replacing it; never risk deleting such an item.
        if (CollectibleItems.containsBound(held)) return Result.PROTECTED;
        try {
            ItemMeta meta = held.getItemMeta();
            if (meta == null) return Result.FAILED;
            meta.setItemModel(entry.model());
            if (!held.setItemMeta(meta)) return Result.FAILED;
            // Bukkit may return a copy from getItemInMainHand; commit the same
            // stack's metadata back to its existing slot. All other data stays.
            player.getInventory().setItemInMainHand(held);
            return Result.APPLIED;
        } catch (RuntimeException ex) {
            logger.log(Level.WARNING, "Could not apply skin " + entry.id() + " to " + player.getUniqueId(), ex);
            return Result.FAILED;
        }
    }
}
