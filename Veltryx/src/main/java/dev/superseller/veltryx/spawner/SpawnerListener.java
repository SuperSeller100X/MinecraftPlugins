package dev.superseller.veltryx.spawner;

import java.util.Collection;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.SpawnerSpawnEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTable;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.PlatformScheduler;

/** Connects permanent spawner items, block events, native spawning and loot storage. */
public final class SpawnerListener implements Listener {
    private record Placement(SpawnerItems.Identity source, SpawnerItems.Identity identity,
                             SpawnerStore.Position position, boolean tokenized) { }
    private record Pickup(SpawnerItems.Identity identity, SpawnerStore.Position position,
                          int count, List<ItemStack> stacks) { }

    private final SpawnerItems items;
    private final SpawnerStore store;
    private final SpawnerLootGui gui;
    private final Messages messages;
    private final Logger logger;
    private final Map<BlockPlaceEvent, Placement> placements = new ConcurrentHashMap<>();
    private final Map<BlockBreakEvent, Pickup> breaks = new ConcurrentHashMap<>();
    private final Set<java.util.UUID> repairs = ConcurrentHashMap.newKeySet();

    public SpawnerListener(SpawnerItems items, SpawnerStore store, SpawnerLootGui gui,
                           Messages messages, Logger logger) {
        this.items = items; this.store = store; this.gui = gui; this.messages = messages; this.logger = logger;
        gui.attachModeHandler(this::requestToggle);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent event) {
        ItemStack held = event.getItemInHand();
        SpawnerItems.Identity source = items.identity(held);
        if (source == null) return;
        if (!event.canBuild()) { event.setCancelled(true); return; }
        SpawnerStore.Position position = SpawnerStore.Position.of(event.getBlockPlaced());
        SpawnerItems.ItemFormat format = items.format(held);
        if (format == SpawnerItems.ItemFormat.UNSUPPORTED) {
            event.setCancelled(true); messages.send(event.getPlayer(), "spawner.unavailable", Map.of()); return;
        }
        boolean tokenized = format == SpawnerItems.ItemFormat.TOKENS;
        // Pre-upgrade items encoded an entire group in one physical item.
        // Continue to place those as a whole, rather than discarding members.
        SpawnerItems.Identity claimed = tokenized ? store.reserveOne(source, position)
                : held.getAmount() == 1 && store.reserveWholePlacement(source, position) ? source : null;
        if (claimed == null) {
            event.setCancelled(true);
            messages.send(event.getPlayer(), "spawner.unavailable", Map.of());
            return;
        }
        // Paper can install captured block entities after BlockPlaceEvent.
        placements.put(event, new Placement(source, claimed, position, tokenized));
    }

    private boolean cancelPlacement(Placement pending) {
        return store.cancelReservation(pending.source(), pending.identity(), pending.position());
    }
    private void finishPlacementReservation(Placement pending) {
        store.finishReservation(pending.source(), pending.identity());
    }

    /** If a protection listener cancels placement, restore the item claim. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlaceFinished(BlockPlaceEvent event) {
        Placement pending = placements.remove(event);
        if (pending == null) return;
        if (event.isCancelled() || !event.canBuild()) {
            if (!cancelPlacement(pending)) logger.severe("Could not roll back cancelled spawner placement: " + pending.identity().id());
            return;
        }
        Block block = event.getBlockPlaced();
        try {
            PlatformScheduler.runForLocation(block.getLocation(), () -> finishPlacement(event, pending, block));
        } catch (RuntimeException ex) {
            if (!cancelPlacement(pending)) logger.severe("Could not roll back unscheduled spawner placement: " + pending.identity().id());
            event.setCancelled(true);
            logger.log(Level.SEVERE, "Could not schedule custom spawner placement", ex);
            messages.send(event.getPlayer(), "spawner.storage-error", Map.of());
        }
    }

    private void finishPlacement(BlockPlaceEvent event, Placement pending, Block block) {
        SpawnerItems.Identity identity = pending.identity();
        SpawnerStore.Position position = pending.position();
        // Respect even a plugin that improperly cancels after our MONITOR listener.
        if (event.isCancelled() || !event.canBuild()) {
            if (!cancelPlacement(pending)) logger.severe("Could not undo late-cancelled spawner placement: " + identity.id());
            return;
        }
        if (store.modeAt(identity, position) == null) {
            finishPlacementReservation(pending);
            logger.severe("Lost placement binding for custom spawner " + identity.id());
            return;
        }
        try {
            SpawnerItems.Identity current = items.identity(block);
            int count = store.stackSizeAt(identity, position);
            SpawnerStore.Mode mode = store.modeAt(identity, position);
            if (block.getType() == Material.SPAWNER
                    && (current == null || current.equals(identity) || (pending.tokenized() && current.equals(pending.source())))
                    && count > 0 && mode != null && items.configure(block, identity, count, mode)) {
                finishPlacementReservation(pending);
                return;
            }
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not configure placed spawner " + identity.id(), ex);
        }
        // The item was consumed by placement. Refund the claimed identity (or
        // the whole legacy group) if the block could not be configured.
        if (!store.refundPlacement(pending.source(), identity, position)) {
            logger.severe("Could not recover placed spawner " + identity.id() + "; restore from backup");
            return;
        }
        SpawnerItems.Identity current = items.identity(block);
        if (block.getType() == Material.SPAWNER
                && (current == null || current.equals(identity) || (pending.tokenized() && current.equals(pending.source())))) {
            block.setType(Material.AIR);
        }
        for (ItemStack stack : items.createStacks(identity, store.stackSize(identity))) {
            org.bukkit.entity.Item refund = block.getWorld().dropItemNaturally(block.getLocation(), stack);
            if (refund != null) {
                refund.setOwner(event.getPlayer().getUniqueId()); refund.setUnlimitedLifetime(true); refund.setInvulnerable(true);
            }
        }
        Player player = event.getPlayer();
        PlatformScheduler.runForPlayer(player, () -> messages.send(player, "spawner.placement-refund", Map.of()));
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent event) {
        SpawnerItems.Identity identity = items.identity(event.getBlock());
        if (identity == null) return;
        Player player = event.getPlayer();
        SpawnerStore.Position position = SpawnerStore.Position.of(event.getBlock());
        try {
            int count = store.stackSizeAt(identity, position);
            if (count < 1) {
                event.setCancelled(true); messages.send(player, "spawner.unavailable", Map.of()); return;
            }
            ItemStack tool = player.getInventory().getItemInMainHand();
            if (tool == null || tool.getEnchantmentLevel(Enchantment.SILK_TOUCH) <= 0) {
                event.setCancelled(true); messages.send(player, "spawner.need-silk", Map.of()); return;
            }
            List<ItemStack> pickups = items.createStacks(identity, count);
            if (!fits(player.getInventory(), pickups)) {
                event.setCancelled(true); messages.send(player, "spawner.inventory-full", Map.of()); return;
            }
            event.setDropItems(false); event.setExpToDrop(0);
            breaks.put(event, new Pickup(identity, position, count, pickups));
        } catch (RuntimeException ex) {
            event.setCancelled(true); logger.log(Level.SEVERE, "Could not prepare spawner pickup " + identity.id(), ex);
            messages.send(player, "spawner.storage-error", Map.of());
        }
    }

    /** Whether the complete pickup fits in storage, including partially filled matching stacks. */
    private static boolean fits(org.bukkit.inventory.PlayerInventory inventory, List<ItemStack> pickups) {
        if (pickups.isEmpty()) return false;
        ItemStack sample = pickups.get(0);
        long required = pickups.stream().mapToLong(ItemStack::getAmount).sum();
        long space = 0;
        for (ItemStack existing : inventory.getStorageContents()) {
            if (existing == null || existing.getType() == Material.AIR || existing.getAmount() <= 0)
                space += sample.getMaxStackSize();
            else if (existing.isSimilar(sample)) space += Math.max(0, sample.getMaxStackSize() - existing.getAmount());
            if (space >= required) return true;
        }
        return false;
    }
    private static ItemStack[] snapshot(org.bukkit.inventory.PlayerInventory inventory) {
        ItemStack[] contents = inventory.getStorageContents(), copy = new ItemStack[contents.length];
        for (int i=0; i<contents.length; i++) copy[i] = contents[i] == null ? null : contents[i].clone();
        return copy;
    }

    /** Deliver only after other protection listeners have had a chance to cancel. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreakFinished(BlockBreakEvent event) {
        Pickup pending = breaks.remove(event);
        if (pending == null || event.isCancelled()) return;
        event.setDropItems(false); event.setExpToDrop(0);
        Player player = event.getPlayer();
        org.bukkit.inventory.PlayerInventory inventory;
        ItemStack[] before;
        try {
            inventory = player.getInventory();
            if (store.stackSizeAt(pending.identity(), pending.position()) != pending.count() || !fits(inventory, pending.stacks())) {
                event.setCancelled(true); messages.send(player, "spawner.inventory-full", Map.of()); return;
            }
            before = snapshot(inventory);
            if (!store.reservePickup(pending.identity(), pending.position())) {
                event.setCancelled(true); messages.send(player, "spawner.storage-error", Map.of()); return;
            }
        } catch (RuntimeException ex) {
            event.setCancelled(true);
            logger.log(Level.SEVERE, "Could not reserve spawner pickup " + pending.identity().id(), ex);
            messages.send(player, "spawner.storage-error", Map.of());
            return;
        }
        boolean delivered = false;
        try { delivered = inventory.addItem(pending.stacks().toArray(ItemStack[]::new)).isEmpty(); }
        catch (RuntimeException ex) { logger.log(Level.SEVERE, "Could not deliver spawner pickup " + pending.identity().id(), ex); }
        if (!delivered) {
            event.setCancelled(true);
            try { inventory.setStorageContents(before); }
            catch (RuntimeException ex) {
                // Do not rebind while partially delivered items might remain valid.
                logger.log(Level.SEVERE, "Could not restore inventory after spawner pickup; administrator review required", ex);
                messages.send(player, "spawner.storage-error", Map.of()); return;
            }
            if (!store.cancelPickup(pending.identity(), pending.position())) {
                logger.severe("Could not restore spawner after failed pickup: " + pending.identity().id());
                messages.send(player, "spawner.storage-error", Map.of());
            } else messages.send(player, "spawner.inventory-full", Map.of());
            return;
        }
        ItemStack[] after;
        try { after = snapshot(inventory); }
        catch (RuntimeException ex) {
            // Delivery already happened. Keep the items valid even when the
            // additional late-cancellation audit cannot be prepared.
            logger.log(Level.SEVERE, "Could not audit spawner pickup " + pending.identity().id(), ex);
            completePickup(player, pending);
            return;
        }
        try {
            // Keep the group reserved until the event has completely returned.
            // This also handles a plugin that improperly cancels at a later
            // MONITOR listener without exposing a second usable claim.
            PlatformScheduler.runForLocation(event.getBlock().getLocation(),
                    () -> auditPickup(event, pending, player, before, after));
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not schedule spawner pickup audit " + pending.identity().id(), ex);
            completePickup(player, pending);
        }
    }

    private void completePickup(Player player, Pickup pending) {
        store.finishReservation(pending.identity(), pending.identity());
        PlatformScheduler.runForPlayer(player, () -> messages.send(player, "spawner.picked-up", Map.of(
                "type", pending.identity().type().displayName(), "count", Integer.toString(pending.count()))));
        gui.refreshViewers(pending.identity().id());
    }

    /** Undo a late cancellation only when no intervening inventory changes would be overwritten. */
    private void auditPickup(BlockBreakEvent event, Pickup pending, Player player,
                             ItemStack[] before, ItemStack[] after) {
        if (!event.isCancelled()) { completePickup(player, pending); return; }
        try {
            if (!pending.identity().equals(items.identity(event.getBlock()))
                    || !Bukkit.isOwnedByCurrentRegion(player) || !player.isOnline()
                    || !sameStorage(after, snapshot(player.getInventory()))) {
                store.finishReservation(pending.identity(), pending.identity());
                logger.severe("A late-cancelled spawner pickup changed before rollback; administrator review required: "
                        + pending.identity().id());
                gui.refreshViewers(pending.identity().id());
                return;
            }
        } catch (RuntimeException ex) {
            store.finishReservation(pending.identity(), pending.identity());
            logger.log(Level.SEVERE, "Could not inspect a late-cancelled spawner pickup; administrator review required", ex);
            gui.refreshViewers(pending.identity().id());
            return;
        }
        var inventory = player.getInventory();
        try { inventory.setStorageContents(before); }
        catch (RuntimeException ex) {
            // A partial inventory restore may still contain delivered items.
            // Leave the group reserved rather than making a second valid copy.
            logger.log(Level.SEVERE, "Could not restore inventory for a late-cancelled spawner pickup; administrator review required", ex);
            messages.send(player, "spawner.storage-error", Map.of());
            return;
        }
        boolean rebound;
        try { rebound = store.cancelPickup(pending.identity(), pending.position()); }
        catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not rebind a late-cancelled spawner pickup", ex);
            rebound = false;
        }
        if (!rebound) {
            // The block could not be rebound. Restore the delivered inventory
            // before releasing the reservation; otherwise leave it locked.
            try {
                inventory.setStorageContents(after);
                store.finishReservation(pending.identity(), pending.identity());
            } catch (RuntimeException ex) {
                logger.log(Level.SEVERE, "Could not restore delivered spawner items; administrator review required", ex);
            }
            logger.severe("Could not rebind late-cancelled spawner pickup " + pending.identity().id());
            messages.send(player, "spawner.storage-error", Map.of());
        }
        try { player.updateInventory(); }
        catch (RuntimeException ex) { logger.log(Level.WARNING, "Could not refresh inventory after spawner pickup rollback", ex); }
        gui.refreshViewers(pending.identity().id());
    }

    private static boolean sameStorage(ItemStack[] expected, ItemStack[] actual) {
        if (expected.length != actual.length) return false;
        for (int i = 0; i < expected.length; i++) {
            ItemStack a = expected[i], b = actual[i];
            boolean emptyA = a == null || a.getType() == Material.AIR || a.getAmount() <= 0;
            boolean emptyB = b == null || b.getType() == Material.AIR || b.getAmount() <= 0;
            if (emptyA != emptyB || (!emptyA && (a.getAmount() != b.getAmount() || !a.isSimilar(b)))) return false;
        }
        return true;
    }

    /** Merge separately acquired same-type groups by placing one on another in your inventory. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onItemStack(org.bukkit.event.inventory.InventoryClickEvent event) {
        if (event.isCancelled() || !(event.getWhoClicked() instanceof Player player)
                || event.getClickedInventory() != player.getInventory()) return;
        var click = event.getClick();
        if (click != org.bukkit.event.inventory.ClickType.LEFT && click != org.bukkit.event.inventory.ClickType.RIGHT) return;
        ItemStack cursor = event.getCursor(), targetStack = event.getClickedInventory().getItem(event.getSlot());
        SpawnerItems.Identity source = items.identity(cursor), target = items.identity(targetStack);
        if (source == null || target == null || source.type() != target.type() || source.id().equals(target.id())
                || !items.tokenized(cursor) || !items.tokenized(targetStack) || cursor.getAmount() <= 0) return;
        // Do not silently discard a player's custom name or other metadata.
        try {
            if (!cursor.isSimilar(items.create(source)) || !targetStack.isSimilar(items.create(target))) return;
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not inspect spawner items", ex); return;
        }
        int room = targetStack.getMaxStackSize() - targetStack.getAmount();
        if (room <= 0) return;
        int wanted = Math.min(room, click == org.bukkit.event.inventory.ClickType.RIGHT ? 1 : cursor.getAmount());
        event.setCancelled(true);
        SpawnerStore.Transfer transfer = store.reserveTransfer(target, null, source, wanted);
        int moved = transfer.moved();
        if (moved > 0) {
            ItemStack oldTarget = targetStack.clone(), oldCursor = cursor.clone();
            ItemStack newTarget = oldTarget.clone(); newTarget.setAmount(oldTarget.getAmount() + moved);
            ItemStack newCursor = oldCursor.clone(); newCursor.setAmount(oldCursor.getAmount() - moved);
            try {
                event.getClickedInventory().setItem(event.getSlot(), newTarget);
                player.setItemOnCursor(newCursor.getAmount() == 0 ? null : newCursor);
            } catch (RuntimeException ex) {
                boolean restored = false;
                try {
                    event.getClickedInventory().setItem(event.getSlot(), oldTarget);
                    player.setItemOnCursor(oldCursor);
                    restored = true;
                } catch (RuntimeException rollback) { ex.addSuppressed(rollback); }
                if (!restored || !store.cancelTransfer(transfer))
                    logger.log(Level.SEVERE, "Spawner inventory rollback failed; administrator review required", ex);
                else logger.log(Level.SEVERE, "Spawner inventory merge failed and was rolled back", ex);
                messages.send(player, "spawner.storage-error", Map.of()); return;
            }
            store.finishTransfer(transfer);
            player.updateInventory();
        }
        if (transfer.result() == SpawnerStore.Merge.FULL) messages.send(player, "spawner.stack-full", Map.of("max", Integer.toString(SpawnerStore.MAX_STACK)));
        else if (transfer.result() == SpawnerStore.Merge.ERROR) messages.send(player, "spawner.storage-error", Map.of());
        else if (transfer.result() == SpawnerStore.Merge.INVALID) messages.send(player, "spawner.unavailable", Map.of());
    }

    // Finalize at MONITOR so protection plugins running through HIGHEST can
    // deny access before we cancel vanilla use and schedule the storage GUI.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInteract(PlayerInteractEvent event) {
        if (event.isCancelled() || event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        // Paper exposes independent decisions for the clicked block and the
        // held item. Capture the latter before our own cancellation changes it.
        boolean itemDenied = event.useItemInHand() == org.bukkit.event.Event.Result.DENY;
        Block block = event.getClickedBlock();
        SpawnerItems.Identity identity = items.identity(block);
        if (identity == null) return;
        // Also cancel off-hand interactions so spawn eggs cannot change the type.
        event.setCancelled(true);
        if (event.getHand() != EquipmentSlot.HAND) return;
        SpawnerStore.Position position = SpawnerStore.Position.of(block);
        if (store.modeAt(identity, position) == null) {
            messages.send(event.getPlayer(), "spawner.unavailable", Map.of());
            return;
        }
        Player player = event.getPlayer();
        ItemStack held = player.getInventory().getItemInMainHand();
        SpawnerItems.Identity source = items.identity(held);
        if (source != null) {
            // A protection plugin may deny item use without cancelling block use.
            if (itemDenied) return;
            SpawnerItems.ItemFormat format = items.format(held);
            if (format == SpawnerItems.ItemFormat.UNSUPPORTED || held.getAmount() < 1
                    || (format == SpawnerItems.ItemFormat.LEGACY && held.getAmount() != 1)) {
                messages.send(player, "spawner.unavailable", Map.of()); return;
            }
            boolean tokenized = format == SpawnerItems.ItemFormat.TOKENS;
            SpawnerStore.Transfer transfer = tokenized ? store.reserveTransfer(identity, position, source, 1) : null;
            SpawnerStore.Merge result = tokenized ? transfer.result() : store.reserveWholeMerge(identity, position, source);
            switch (result) {
                case DIFFERENT_TYPE -> messages.send(player, "spawner.stack-wrong-type", Map.of());
                case FULL -> messages.send(player, "spawner.stack-full", Map.of("max", Integer.toString(SpawnerStore.MAX_STACK)));
                case ERROR -> messages.send(player, "spawner.storage-error", Map.of());
                case INVALID -> messages.send(player, "spawner.unavailable", Map.of());
                case OK -> {
                    ItemStack before = held.clone();
                    ItemStack remaining = null;
                    if (tokenized && held.getAmount() > 1) {
                        remaining = held.clone(); remaining.setAmount(held.getAmount() - 1);
                    }
                    try { player.getInventory().setItemInMainHand(remaining); }
                    catch (RuntimeException ex) {
                        boolean restored = false;
                        try { player.getInventory().setItemInMainHand(before); restored = true; }
                        catch (RuntimeException rollback) { ex.addSuppressed(rollback); }
                        boolean undone = restored && (tokenized ? store.cancelTransfer(transfer) : store.cancelWholeMerge(identity, source));
                        logger.log(Level.SEVERE, undone ? "Spawner merge failed and was rolled back"
                                : "Spawner merge rollback failed; administrator review required", ex);
                        messages.send(player, "spawner.storage-error", Map.of()); return;
                    }
                    if (tokenized) store.finishTransfer(transfer); else store.finishReservation(identity, source);
                    int count = store.stackSizeAt(identity, position);
                    SpawnerStore.Mode mode = store.modeAt(identity, position);
                    if (!items.updateCounts(block, identity, count, mode)) requestRepair(identity, position, block.getLocation());
                    messages.send(player, "spawner.stacked", Map.of("count", Integer.toString(count),
                            "max", Integer.toString(SpawnerStore.MAX_STACK)));
                    gui.refreshViewers(identity.id());
                }
            }
            return;
        }
        gui.open(player, identity, position, block.getLocation(), 0);
    }

    /** Change mode and native spawn parameters on the spawner's owning region. */
    private void requestToggle(Player player, SpawnerItems.Identity identity, SpawnerStore.Position position, Location location) {
        try {
            PlatformScheduler.runForLocation(location, () -> {
                Block block = location.getBlock();
                if (!identity.equals(items.identity(block))) {
                    PlatformScheduler.runForPlayer(player, () -> messages.send(player, "spawner.unavailable", Map.of()));
                    return;
                }
                SpawnerStore.Mode before = store.modeAt(identity, position);
                int count = store.stackSizeAt(identity, position);
                SpawnerStore.Mode next = before == null || count == 0 ? null : store.toggle(identity, position);
                if (next == null) {
                    PlatformScheduler.runForPlayer(player, () -> messages.send(player, "spawner.unavailable", Map.of()));
                    return;
                }
                if (!items.updateCounts(block, identity, count, next)) {
                    if (store.toggle(identity, position) != before) logger.severe("Could not roll back spawner mode for " + identity.id());
                    requestRepair(identity, position, location);
                    PlatformScheduler.runForPlayer(player, () -> messages.send(player, "spawner.storage-error", Map.of()));
                } else {
                    PlatformScheduler.runForPlayer(player, () -> messages.send(player, "spawner.mode",
                            Map.of("mode", next == SpawnerStore.Mode.SPAWNER ? "Spawner" : "Inventory")));
                }
                gui.refreshViewers(identity.id());
            });
        } catch (RuntimeException ex) {
            logger.log(Level.SEVERE, "Could not schedule spawner mode change", ex);
            messages.send(player, "spawner.storage-error", Map.of());
        }
    }

    /** Never allow a stale native spawn count to multiply output twice. */
    private void requestRepair(SpawnerItems.Identity identity, SpawnerStore.Position position, Location location) {
        if (!repairs.add(identity.id())) return;
        try {
            PlatformScheduler.runForLocation(location, () -> {
                try {
                    Block block = location.getBlock();
                    int count = store.stackSizeAt(identity, position);
                    SpawnerStore.Mode mode = store.modeAt(identity, position);
                    if (count > 0 && mode != null && identity.equals(items.identity(block))
                            && !items.updateCounts(block, identity, count, mode)) {
                        logger.severe("Could not repair spawner spawn parameters " + identity.id());
                    }
                } finally { repairs.remove(identity.id()); }
            });
        } catch (RuntimeException ex) {
            repairs.remove(identity.id());
            logger.log(Level.SEVERE, "Could not schedule spawner repair " + identity.id(), ex);
        }
    }

    // Convert only after normal-priority and HIGHEST spawn protections have
    // had an opportunity to cancel this event. MONITOR is used here to make
    // the conversion itself the last standard event decision.
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpawn(SpawnerSpawnEvent event) {
        if (event.isCancelled()) return;
        CreatureSpawner spawner = event.getSpawner();
        SpawnerItems.Identity identity = items.identity(spawner);
        if (identity == null) return; // Vanilla or another plugin's spawner.
        SpawnerStore.Position position = SpawnerStore.Position.of(spawner.getBlock());
        SpawnerStore.Mode mode = store.modeAt(identity, position);
        int count = store.stackSizeAt(identity, position);
        if (mode == null || count == 0 || event.getEntity().getType() != identity.type().entityType()) {
            event.setCancelled(true); return;
        }
        if (spawner.getSpawnCount() != SpawnerItems.spawnCount(count, mode)
                || spawner.getMaxNearbyEntities() != SpawnerItems.nearbyLimit(count, mode)) {
            event.setCancelled(true);
            requestRepair(identity, position, spawner.getBlock().getLocation());
            return;
        }
        if (mode == SpawnerStore.Mode.SPAWNER) return;

        // Paper creates the real mob before this event, so its own loot context
        // (including sheep colour) is available without actually spawning it.
        event.setCancelled(true);
        try {
            LootTable table = Bukkit.getLootTable(NamespacedKey.minecraft(identity.type().lootTable()));
            if (table == null) {
                logger.severe("Missing loot table for " + identity.type() + " custom spawner");
                return;
            }
            LootContext context = new LootContext.Builder(event.getEntity().getLocation())
                    .lootedEntity(event.getEntity()).build();
            List<ItemStack> loot = new ArrayList<>();
            // Inventory mode keeps the native count at four; independently roll
            // once per represented spawner for every native attempt.
            for (int i = 0; i < count; i++) {
                Collection<ItemStack> roll = table.populateLoot(ThreadLocalRandom.current(), context);
                for (ItemStack item : roll) combine(loot, item);
            }
            SpawnerStore.Deposit result = store.deposit(identity, position, loot);
            if (result == SpawnerStore.Deposit.CHANGED_MODE) {
                // A remote viewer switched modes while the loot roll was in progress.
                event.setCancelled(false);
            } else if (result == SpawnerStore.Deposit.STORED) {
                gui.refreshViewers(identity.id());
            }
            // FULL/ERROR/INVALID: cancel this attempt without losing part of a roll.
        } catch (RuntimeException e) {
            logger.log(Level.SEVERE, "Could not generate loot for custom spawner " + identity.id(), e);
        }
    }

    private static void combine(List<ItemStack> batch, ItemStack item) {
        if (item == null || item.getType() == Material.AIR || item.getAmount() <= 0) return;
        int remaining = item.getAmount();
        for (ItemStack stored : batch) {
            if (!stored.isSimilar(item)) continue;
            int add = Math.min(remaining, Integer.MAX_VALUE - stored.getAmount());
            stored.setAmount(stored.getAmount() + add); remaining -= add;
            if (remaining == 0) return;
        }
        ItemStack copy = item.clone(); copy.setAmount(remaining); batch.add(copy);
    }

    /** Explosions cannot silently destroy a purchased spawner or its contents. */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onEntityExplosion(EntityExplodeEvent event) {
        event.blockList().removeIf(block -> items.identity(block) != null);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onBlockExplosion(BlockExplodeEvent event) {
        event.blockList().removeIf(block -> items.identity(block) != null);
    }
}
