package dev.superseller.veltryx.collectibles;

import dev.superseller.veltryx.christmas.ChristmasProgress;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Paginated list of owned collectibles and a separate Give confirmation. */
public final class CollectiblesGui implements CommandExecutor, Listener {
    private static final Logger LOG = Logger.getLogger(CollectiblesGui.class.getName());
    private static final class Holder implements InventoryHolder {
        final UUID owner; final int page; final List<CollectibleCatalog.Entry> entries; final String selected;
        Inventory inventory; boolean transitioning;
        Holder(UUID owner, int page, List<CollectibleCatalog.Entry> entries, String selected) {
            this.owner = owner; this.page = page; this.entries = entries; this.selected = selected;
        }
        public Inventory getInventory() { return inventory; }
    }
    private final CollectibleCatalog catalog;
    private final CollectibleItems items;
    private final DataStore store;
    private final ChristmasProgress progress;
    private final Messages messages;
    public CollectiblesGui(CollectibleCatalog catalog, CollectibleItems items, DataStore store, ChristmasProgress progress, Messages messages) {
        this.catalog = catalog; this.items = items; this.store = store; this.progress = progress; this.messages = messages;
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { messages.send(sender, "general.players-only"); return true; }
        if (!player.hasPermission("veltryx.collectibles")) { messages.send(player, "general.no-permission"); return true; }
        openList(player, 0); return true;
    }
    private void openList(Player player, int requested) {
        PlatformScheduler.runForPlayer(player, () -> {
            if (!player.hasPermission("veltryx.collectibles")) return;
            List<CollectibleCatalog.Entry> owned = new ArrayList<>();
            for (var entry : catalog.all()) if (store.ownsCollectible(player.getUniqueId(), entry.id())) owned.add(entry);
            int page = Math.max(0, Math.min(requested, Math.max(0, (owned.size() - 1) / 45)));
            Holder holder = new Holder(player.getUniqueId(), page, List.copyOf(owned), null);
            Inventory inv = Bukkit.createInventory(holder, 54, Txt.legacy("§8Your collectibles")); holder.inventory = inv;
            for (int i = 0; i < 45 && page * 45 + i < owned.size(); i++) {
                var entry = owned.get(page * 45 + i);
                inv.setItem(i, CollectibleItems.preview(entry, List.of("§7Click to select this collectible.")));
            }
            if (owned.isEmpty()) inv.setItem(22, icon(Material.BARRIER, "§cNo collectibles yet", List.of("§7Unlock collectibles through events.")));
            if (page > 0) inv.setItem(45, icon(Material.ARROW, "§ePrevious page", List.of()));
            if ((page + 1) * 45 < owned.size()) inv.setItem(53, icon(Material.ARROW, "§eNext page", List.of()));
            player.openInventory(inv);
        });
    }
    private void openDetail(Player player, String id, int page) {
        PlatformScheduler.runForPlayer(player, () -> {
            CollectibleCatalog.Entry entry = catalog.find(id);
            if (entry == null || !store.ownsCollectible(player.getUniqueId(), id)) { openList(player, page); return; }
            Holder holder = new Holder(player.getUniqueId(), page, List.of(), id);
            Inventory inv = Bukkit.createInventory(holder, 27, Txt.legacy("§8Collectible")); holder.inventory = inv;
            inv.setItem(11, CollectibleItems.preview(entry, List.of("§7This collectible belongs to you.")));
            inv.setItem(15, icon(Material.LIME_DYE, "§aGive", List.of("§7Receive the item in your inventory.", "§710-minute cooldown per collectible.")));
            inv.setItem(22, icon(Material.ARROW, "§eBack", List.of()));
            player.openInventory(inv);
        });
    }
    /** Menu-owned, marker-free model previews cannot be taken from the GUI. */
    static boolean isPreview(Inventory top, int rawSlot, ItemStack stack) {
        if (top == null || !(top.getHolder() instanceof Holder) || rawSlot < 0 || rawSlot >= top.getSize() || stack == null) return false;
        ItemMeta meta = stack.getItemMeta();
        return meta != null && meta.getPersistentDataContainer().getKeys().isEmpty()
                && new CollectibleCatalog().knownModel(meta.getItemModel());
    }
    private static ItemStack icon(Material material, String title, List<String> lore) {
        ItemStack stack = new ItemStack(material); ItemMeta meta = stack.getItemMeta();
        if (meta != null) { meta.displayName(Txt.legacy(title)); meta.lore(Txt.legacy(lore)); stack.setItemMeta(meta); }
        return stack;
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !holder.owner.equals(player.getUniqueId())
                || holder.transitioning || !player.hasPermission("veltryx.collectibles")) return;
        int slot = event.getRawSlot();
        if (holder.selected == null) {
            int index = holder.page * 45 + slot;
            if (slot >= 0 && slot < 45 && index < holder.entries.size()) {
                holder.transitioning = true; openDetail(player, holder.entries.get(index).id(), holder.page);
            } else if (slot == 45 && holder.page > 0) {
                holder.transitioning = true; openList(player, holder.page - 1);
            } else if (slot == 53 && (holder.page + 1) * 45 < holder.entries.size()) {
                holder.transitioning = true; openList(player, holder.page + 1);
            }
        } else if (slot == 22) {
            holder.transitioning = true; openList(player, holder.page);
        } else if (slot == 15) give(player, holder.selected);
    }
    private void give(Player player, String id) {
        CollectibleCatalog.Entry entry = catalog.find(id);
        if (entry == null || !store.ownsCollectible(player.getUniqueId(), id)) { messages.send(player, "collectibles.not-owned"); return; }
        long remaining = progress.cooldownLeft(player.getUniqueId(), id);
        if (remaining == Long.MAX_VALUE) { messages.send(player, "collectibles.unavailable"); return; }
        if (remaining > 0) { messages.send(player, "collectibles.cooldown", Map.of("seconds", Long.toString((remaining + 999) / 1000))); return; }
        if (player.getInventory().firstEmpty() < 0) { messages.send(player, "collectibles.inventory-full"); return; }
        try {
            ItemStack stack = items.create(entry, player.getUniqueId());
            if (!progress.beginGive(player.getUniqueId(), id)) { messages.send(player, "collectibles.unavailable"); return; }
            // Commit the cooldown before delivery; if an unusual inventory implementation
            // rejects the item, never drop it into the world or risk a duplicate.
            if (!player.getInventory().addItem(stack).isEmpty()) { messages.send(player, "collectibles.delivery-failed"); return; }
            messages.send(player, "collectibles.given");
        } catch (RuntimeException ex) {
            LOG.log(Level.SEVERE, "Could not give collectible to " + player.getUniqueId(), ex);
            messages.send(player, "collectibles.delivery-failed");
        }
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }
}
