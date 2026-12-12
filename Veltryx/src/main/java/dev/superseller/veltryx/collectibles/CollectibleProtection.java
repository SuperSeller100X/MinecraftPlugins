package dev.superseller.veltryx.collectibles;

import dev.superseller.veltryx.christmas.ChristmasProgress;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.util.Iterator;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/** Prevent ordinary item transfers and remove invalid/foreign bound items. */
public final class CollectibleProtection implements Listener {
    private static final java.util.logging.Logger LOG = java.util.logging.Logger.getLogger(CollectibleProtection.class.getName());
    private final CollectibleItems items;
    private final ChristmasProgress progress;
    public CollectibleProtection(CollectibleItems items, ChristmasProgress progress) { this.items = items; this.progress = progress; }

    /** Existing online players on a plugin reload need sessions and a region-safe scan. */
    public void start() {
        PlatformScheduler.runGlobal(() -> {
            for (Player player : Bukkit.getOnlinePlayers()) PlatformScheduler.runForPlayer(player, () -> {
                progress.joined(player.getUniqueId(), player); sanitize(player);
            });
        });
        PlatformScheduler.runTimer(() -> {
            progress.checkpoint();
            for (Player player : Bukkit.getOnlinePlayers()) PlatformScheduler.runForPlayer(player, () -> sanitize(player));
        }, 5L * 20L);
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        progress.joined(player.getUniqueId(), player);
        PlatformScheduler.runForPlayer(player, () -> sanitize(player));
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        sanitize(player); progress.quit(player.getUniqueId(), player);
    }
    /** Called only on the owning player thread. */
    public void sanitize(Player player) {
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!CollectibleItems.containsBound(stack)) continue;
            try {
                ItemStack clean = items.removeInvalid(stack, player.getUniqueId());
                if (clean != stack) inventory.setItem(i, clean);
            } catch (RuntimeException ex) { LOG.log(java.util.logging.Level.WARNING, "Could not safely inspect a collectible container for " + player.getUniqueId(), ex); }
        }
        var view = player.getOpenInventory();
        if (view != null) {
            ItemStack cursor = view.getCursor();
            if (CollectibleItems.containsBound(cursor)) try {
                ItemStack clean = items.removeInvalid(cursor, player.getUniqueId());
                if (clean != cursor) view.setCursor(clean);
            } catch (RuntimeException ex) { LOG.log(java.util.logging.Level.WARNING, "Could not safely inspect a collectible on the cursor", ex); }
        }
    }
    private void checkLater(Player player) { PlatformScheduler.runForPlayer(player, () -> sanitize(player)); }
    private boolean invalid(Player player, ItemStack stack) {
        return CollectibleItems.marked(stack) && !items.validFor(stack, player.getUniqueId());
    }
    private static boolean bound(ItemStack stack) { return CollectibleItems.containsBound(stack); }

    // LOWEST ensures auction/shop GUI handlers using ignoreCancelled cannot
    // consume a bound stack from either cursor, shift-click, or hotbar swap.
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || event.getView() == null) return;
        ItemStack current = event.getCurrentItem(), cursor = event.getCursor(), hotbar = null;
        if (CollectiblesGui.isPreview(event.getView().getTopInventory(), event.getRawSlot(), current)) current = null;
        if (event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() >= 0 && event.getHotbarButton() < 9)
            hotbar = player.getInventory().getItem(event.getHotbarButton());
        else if (event.getClick() == ClickType.SWAP_OFFHAND) hotbar = player.getInventory().getItemInOffHand();
        if (invalid(player, current) || invalid(player, cursor) || invalid(player, hotbar)) {
            event.setCancelled(true); checkLater(player); return;
        }
        boolean currentBound = bound(current), cursorBound = bound(cursor), hotbarBound = bound(hotbar);
        if (!currentBound && !cursorBound && !hotbarBound) return;
        Inventory top = event.getView().getTopInventory();
        boolean personalInventory = top != null && top.getType() == InventoryType.CRAFTING;
        boolean topOrOutside = top == null || event.getRawSlot() < 0 || event.getRawSlot() < top.getSize();
        boolean drop = event.getClick() == ClickType.DROP || event.getClick() == ClickType.CONTROL_DROP;
        // Bundles can absorb a stack directly in the player's own inventory.
        boolean bundle = (currentBound && CollectibleItems.isBundle(cursor)) || (cursorBound && CollectibleItems.isBundle(current));
        if (!personalInventory || topOrOutside || drop || event.isShiftClick() || bundle
                || (currentBound && !CollectibleItems.marked(current))
                || (cursorBound && !CollectibleItems.marked(cursor))
                || (hotbarBound && !CollectibleItems.marked(hotbar))) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player) || !bound(event.getOldCursor())) return;
        if (invalid(player, event.getOldCursor())) { event.setCancelled(true); checkLater(player); return; }
        Inventory top = event.getView().getTopInventory();
        if (!CollectibleItems.marked(event.getOldCursor()) || top.getType() != InventoryType.CRAFTING) { event.setCancelled(true); return; }
        for (int slot : event.getRawSlots()) if (slot < top.getSize()) { event.setCancelled(true); return; }
    }
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDrop(PlayerDropItemEvent event) {
        if (event.getItemDrop() != null && bound(event.getItemDrop().getItemStack())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPickup(EntityPickupItemEvent event) {
        ItemStack stack = event.getItem().getItemStack();
        if (!bound(stack)) return;
        if (!(event.getEntity() instanceof Player player) || !CollectibleItems.marked(stack) || !items.validFor(stack, player.getUniqueId()))
            event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) { if (bound(event.getItemInHand())) event.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onUse(PlayerInteractEvent event) {
        ItemStack stack = event.getItem();
        if (!bound(stack)) return;
        if (invalid(event.getPlayer(), stack)) { event.setCancelled(true); checkLater(event.getPlayer()); return; }
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK || !CollectibleItems.marked(stack)) event.setCancelled(true);
    }
    private void protectEntityInteraction(PlayerInteractEntityEvent event) {
        Player player = event.getPlayer();
        ItemStack held = event.getHand() == EquipmentSlot.OFF_HAND
                ? player.getInventory().getItemInOffHand() : player.getInventory().getItemInMainHand();
        if (bound(held)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onInteractEntity(PlayerInteractEntityEvent event) { protectEntityInteraction(event); }
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) { protectEntityInteraction(event); }
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onHopper(InventoryMoveItemEvent event) { if (bound(event.getItem())) event.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDispense(BlockDispenseEvent event) { if (bound(event.getItem())) event.setCancelled(true); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        Iterator<ItemStack> drops = event.getDrops().iterator();
        while (drops.hasNext()) {
            ItemStack stack = drops.next();
            if (!bound(stack)) continue;
            drops.remove();
            if (!event.getKeepInventory()) {
                try {
                    ItemStack clean = items.removeInvalid(stack, event.getEntity().getUniqueId());
                    if (clean != null) event.getItemsToKeep().add(clean);
                } catch (RuntimeException ex) {
                    // Retain an uninspectable container rather than destroying unrelated items.
                    event.getItemsToKeep().add(stack);
                    LOG.log(java.util.logging.Level.WARNING, "Could not safely inspect a death inventory container", ex);
                }
            }
        }
    }
}
