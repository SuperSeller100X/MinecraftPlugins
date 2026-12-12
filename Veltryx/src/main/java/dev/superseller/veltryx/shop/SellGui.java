package dev.superseller.veltryx.shop;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.SellNotices;
import dev.superseller.veltryx.util.Txt;

/** A deposit tray: the gray panes are placeholders, not sellable items. */
public final class SellGui implements Listener {
    private static final Logger LOG = Logger.getLogger(SellGui.class.getName());
    private static final int INPUTS = 45, CONFIRM = 49;
    public static final class Holder implements InventoryHolder {
        final UUID owner;
        final ItemStack[] deposited = new ItemStack[INPUTS];
        volatile boolean finished;
        Inventory inventory;
        Holder(UUID owner) { this.owner = owner; }
        @Override public Inventory getInventory() { return inventory; }
    }
    private final Map<UUID, Holder> open = new ConcurrentHashMap<>();
    // A cancelled/failed overflow spawn is retained until the player can receive it.
    // Like the open tray, this is in memory and is not a crash-persistent mailbox.
    private final Map<UUID, List<ItemStack>> pendingReturns = new ConcurrentHashMap<>();
    // Do not automatically retry a return whose inventory/drop outcome is unknown:
    // that could duplicate it. Keep its snapshot for administrator reconciliation.
    private final Map<UUID, List<ItemStack>> reviewReturns = new ConcurrentHashMap<>();
    private final ShopService shop; // retained for the legacy API/tests, never wired to /sell
    private final SellService sellService;
    private final Messages messages;
    public SellGui(ShopService shop, Messages messages) { this.shop = shop; this.sellService = null; this.messages = messages; }
    public SellGui(SellService sellService, Messages messages) { this.shop = null; this.sellService = sellService; this.messages = messages; }

    public void open(Player player) {
        PlatformScheduler.runForPlayer(player, () -> {
            retryReturns(player);
            if (!player.hasPermission("veltryx.sell")) { messages.send(player, "general.no-permission"); return; }
            Holder h = new Holder(player.getUniqueId());
            Inventory inv = Bukkit.createInventory(h, 54, Txt.legacy("§8Sell items §7(close to sell)")); h.inventory = inv;
            for (int i = 0; i < INPUTS; i++) renderSlot(h, i);
            for (int i = INPUTS; i < 54; i++) inv.setItem(i, ShopItems.icon("GRAY_STAINED_GLASS_PANE", "§8 ", List.of()));
            inv.setItem(CONFIRM, ShopItems.icon("LIME_STAINED_GLASS_PANE", "§aSell deposited items",
                    List.of("§7Put items in the gray slots above.", "§7Click here or close the tray to sell.",
                            "§7Sell prices, enchantments and wear determine value.",
                            "§7Eligible contents sell; containers return.", "§7Named/custom items and spawners belong in /ah.", "§eClick to sell now")));
            player.openInventory(inv);
            open.put(player.getUniqueId(), h);
        });
    }

    private static boolean empty(ItemStack s) { return s == null || s.getType() == Material.AIR || s.getAmount() <= 0; }
    private static ItemStack placeholder() {
        return ShopItems.icon("GRAY_STAINED_GLASS_PANE", "§7Place items here", List.of("§8Click or shift-click to add items."));
    }
    private static void renderSlot(Holder h, int slot) {
        ItemStack s = h.deposited[slot];
        if (empty(s)) { h.deposited[slot] = null; h.inventory.setItem(slot, placeholder()); }
        else h.inventory.setItem(slot, s);
    }
    private static ItemStack copyAmount(ItemStack item, int amount) {
        ItemStack copy = item.clone(); copy.setAmount(amount); return copy;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder h) || !(event.getWhoClicked() instanceof Player p)) return;
        if (!h.owner.equals(p.getUniqueId()) || h.finished) { event.setCancelled(true); return; }
        if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR || event.getClick() == ClickType.DOUBLE_CLICK) {
            event.setCancelled(true); return;
        }
        Inventory clicked = event.getClickedInventory();
        if (clicked == null) return;
        if (clicked.getHolder() != h) {
            if (event.isShiftClick()) {
                event.setCancelled(true);
                ItemStack source = clicked.getItem(event.getSlot());
                if (empty(source)) return;
                int remaining = insert(h, source);
                if (remaining == 0) clicked.setItem(event.getSlot(), null);
                else { source.setAmount(remaining); clicked.setItem(event.getSlot(), source); }
            }
            return;
        }
        event.setCancelled(true);
        int slot = event.getSlot();
        if (slot == CONFIRM) { sell(p, h, false); return; }
        if (slot < 0 || slot >= INPUTS) return;
        ItemStack current = h.deposited[slot];
        if (event.isShiftClick()) {
            if (!empty(current)) {
                Map<Integer, ItemStack> remaining = p.getInventory().addItem(current.clone());
                h.deposited[slot] = remaining.isEmpty() ? null : remaining.values().iterator().next();
                renderSlot(h, slot);
            }
            return;
        }
        ClickType click = event.getClick();
        if (click != ClickType.LEFT && click != ClickType.RIGHT) return;
        ItemStack cursor = event.getCursor();
        if (empty(cursor)) {
            if (empty(current)) return;
            int take = click == ClickType.RIGHT ? (current.getAmount() + 1) / 2 : current.getAmount();
            p.setItemOnCursor(copyAmount(current, take));
            current.setAmount(current.getAmount() - take);
        } else if (empty(current)) {
            int put = click == ClickType.RIGHT ? 1 : cursor.getAmount();
            h.deposited[slot] = copyAmount(cursor, put);
            cursor.setAmount(cursor.getAmount() - put);
            p.setItemOnCursor(empty(cursor) ? null : cursor);
        } else if (current.isSimilar(cursor)) {
            int room = Math.max(0, current.getMaxStackSize() - current.getAmount());
            int put = Math.min(room, click == ClickType.RIGHT ? 1 : cursor.getAmount());
            current.setAmount(current.getAmount() + put);
            cursor.setAmount(cursor.getAmount() - put);
            p.setItemOnCursor(empty(cursor) ? null : cursor);
        } else if (click == ClickType.LEFT) {
            h.deposited[slot] = cursor.clone(); p.setItemOnCursor(current);
        }
        renderSlot(h, slot);
    }

    /** Shift-click from the player inventory into the tray without moving placeholders. */
    private static int insert(Holder h, ItemStack source) {
        int left = source.getAmount();
        for (int pass = 0; pass < 2 && left > 0; pass++) for (int i = 0; i < INPUTS && left > 0; i++) {
            ItemStack current = h.deposited[i];
            if (pass == 0 && !empty(current) && current.isSimilar(source)) {
                int put = Math.min(left, Math.max(0, current.getMaxStackSize() - current.getAmount()));
                current.setAmount(current.getAmount() + put); left -= put; renderSlot(h, i);
            } else if (pass == 1 && empty(current)) {
                int put = Math.min(left, source.getMaxStackSize());
                h.deposited[i] = copyAmount(source, put); left -= put; renderSlot(h, i);
            }
        }
        return left;
    }
    private void sell(Player player, Holder h, boolean closing) {
        List<ItemStack> deposited = new ArrayList<>();
        for (ItemStack stack : h.deposited) if (!empty(stack)) deposited.add(stack);
        // Closing an empty tray is not an attempted sale and should be silent.
        if (closing && deposited.isEmpty()) return;
        if (!player.hasPermission("veltryx.sell")) { messages.send(player, "general.no-permission"); return; }
        String singleItem = deposited.size() == 1 ? PriceTable.displayName(deposited.get(0).getType().name()) : "";
        if (sellService != null) {
            SellService.Result result = sellService.sell(player, deposited);
            if (result.ok()) SellNotices.show(player, messages, "shop.sold-all",
                    Map.of("balance", SellNotices.compact(sellService.balance(player))), result.earned());
            else if (deposited.isEmpty()) messages.send(player, "shop.nothing");
            else if ("sell.nothing-sellable".equals(result.failKey())) messages.send(player, "sell.nothing-sellable");
            else messages.send(player, result.failKey());
            if (!closing) for (int i = 0; i < INPUTS; i++) renderSlot(h, i);
            return;
        }
        ShopService.SellResult result = shop.sellDeposited(player, deposited);
        if (result.ok() && deposited.size() == 1) {
            SellNotices.show(player, messages, "shop.sold", Map.of("count", Integer.toString(result.sold()),
                    "item", singleItem,
                    "balance", SellNotices.compact(shop.balance(player))), result.earnedCents());
        } else if (result.ok()) SellNotices.show(player, messages, "shop.sold-all",
                Map.of("balance", SellNotices.compact(shop.balance(player))), result.earnedCents());
        else if (deposited.isEmpty()) messages.send(player, "shop.nothing");
        else if (shop.prices().size() == 0) messages.send(player, "shop.unavailable");
        else if ("shop.transaction-error".equals(result.failKey())) messages.send(player, "shop.transaction-error");
        else messages.send(player, closing ? "sell.legacy-no-sell-closed" : "shop.no-sell");
        if (!closing) for (int i = 0; i < INPUTS; i++) renderSlot(h, i);
    }
    @EventHandler public void onDrag(InventoryDragEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder)) return;
        for (int slot : event.getRawSlots()) if (slot < 54) { event.setCancelled(true); return; }
    }
    @EventHandler public void onClose(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Holder h && event.getPlayer() instanceof Player p
                && h.owner.equals(p.getUniqueId())) finish(p, h);
    }
    @EventHandler public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (pendingReturns.containsKey(player.getUniqueId()) || reviewReturns.containsKey(player.getUniqueId()))
            PlatformScheduler.runForPlayer(player, () -> retryReturns(player));
    }
    @EventHandler public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        retryReturns(player);
        Holder h = open.get(player.getUniqueId());
        if (h != null) finish(player, h);
    }
    /** Settle once even when both close and quit fire, then return what remains. */
    private void finish(Player player, Holder h) {
        synchronized (h) {
            if (h.finished) return;
            h.finished = true;
        }
        // A late close of an older tray must not untrack a newer one.
        open.remove(h.owner, h);
        try {
            sell(player, h, true);
        } catch (RuntimeException ex) {
            LOG.log(Level.SEVERE, "Closed-tray settlement encountered an error; returning any remaining items", ex);
        } finally {
            List<ItemStack> remaining = new ArrayList<>();
            for (int i = 0; i < INPUTS; i++) {
                ItemStack stack = h.deposited[i]; h.deposited[i] = null;
                if (!empty(stack)) remaining.add(stack);
            }
            returnStacks(player, remaining, false);
        }
    }

    private void retryReturns(Player player) {
        UUID owner = player.getUniqueId();
        List<ItemStack> pending = pendingReturns.remove(owner);
        if (pending != null) returnStacks(player, pending, true);
        else if (reviewReturns.containsKey(owner)) notice(player, ReturnNotice.REVIEW);
    }

    private static void retain(Map<UUID, List<ItemStack>> destination, UUID owner, List<ItemStack> stacks) {
        if (stacks.isEmpty()) return;
        destination.compute(owner, (id, previous) -> {
            List<ItemStack> all = previous == null ? new ArrayList<>() : new ArrayList<>(previous);
            all.addAll(stacks);
            return List.copyOf(all);
        });
    }

    /** Return each stack independently, retaining only proven-undelivered overflow for retry. */
    private void returnStacks(Player player, List<ItemStack> stacks, boolean retry) {
        List<ItemStack> pending = new ArrayList<>(), review = new ArrayList<>();
        for (ItemStack stack : stacks) {
            List<ItemStack> overflow = insertReturn(player, stack);
            if (overflow == null) { review.add(stack); continue; }
            for (ItemStack left : overflow) if (!empty(left)) {
                switch (dropReturn(player, left)) {
                    case RETRY -> pending.add(left);
                    case REVIEW -> review.add(left);
                    case DELIVERED -> { }
                }
            }
        }
        UUID owner = player.getUniqueId();
        retain(pendingReturns, owner, pending);
        retain(reviewReturns, owner, review);
        if (!pending.isEmpty()) notice(player, ReturnNotice.PENDING);
        if (!review.isEmpty() || (retry && reviewReturns.containsKey(owner))) notice(player, ReturnNotice.REVIEW);
        if (retry && pending.isEmpty() && !reviewReturns.containsKey(owner)) notice(player, ReturnNotice.RECOVERED);
    }

    private enum ReturnNotice { PENDING, RECOVERED, REVIEW }

    private void notice(Player player, ReturnNotice notice) {
        try {
            if (!player.isOnline()) return;
            switch (notice) {
                case PENDING -> messages.send(player, "sell.return-pending");
                case RECOVERED -> messages.send(player, "sell.return-recovered");
                case REVIEW -> messages.send(player, "sell.return-review");
            }
        } catch (RuntimeException ex) { LOG.log(Level.WARNING, "Could not notify a player about a sell-tray return", ex); }
    }

    /**
     * Null means an inventory failure left an unknown outcome. Otherwise the
     * result is precisely the part that still needs a world drop or retry.
     */
    private List<ItemStack> insertReturn(Player player, ItemStack stack) {
        PlayerInventory inventory;
        ItemStack[] before;
        try {
            inventory = player.getInventory();
            before = inventory.getStorageContents().clone();
            for (int i = 0; i < before.length; i++) if (before[i] != null) before[i] = before[i].clone();
        } catch (RuntimeException ex) {
            LOG.log(Level.WARNING, "Could not inspect inventory for a sell-tray return; trying a drop", ex);
            return List.of(stack);
        }
        try {
            // addItem may change its argument; never pass our retained copy.
            return new ArrayList<>(inventory.addItem(stack.clone()).values());
        } catch (RuntimeException ex) {
            try {
                int added = insertedAmount(before, inventory.getStorageContents(), stack);
                if (added >= 0) {
                    LOG.log(Level.WARNING, "Inventory return failed; accounted for the inserted amount", ex);
                    if (added == stack.getAmount()) return List.of();
                    return List.of(copyAmount(stack, stack.getAmount() - added));
                }
            } catch (RuntimeException inspect) { ex.addSuppressed(inspect); }
            LOG.log(Level.SEVERE, "Uncertain sell-tray return for " + player.getUniqueId() + " ("
                    + stack.getAmount() + "x " + stack.getType() + "); administrator review required", ex);
            return null;
        }
    }

    /** Verify that the only inventory changes are additions of this exact stack. */
    private static int insertedAmount(ItemStack[] before, ItemStack[] after, ItemStack stack) {
        if (after == null || before.length != after.length) return -1;
        long added = 0;
        for (int i = 0; i < before.length; i++) {
            ItemStack old = before[i], current = after[i];
            if (empty(old) && empty(current)) continue;
            if (!empty(old) && !empty(current) && old.getAmount() == current.getAmount() && old.isSimilar(current)) continue;
            if (empty(current) || !current.isSimilar(stack) || (!empty(old) && !old.isSimilar(stack))) return -1;
            int previous = empty(old) ? 0 : old.getAmount();
            if (current.getAmount() < previous) return -1;
            added += current.getAmount() - previous;
            if (added > stack.getAmount()) return -1;
        }
        return (int) added;
    }

    private enum DropResult { DELIVERED, RETRY, REVIEW }

    /** Spawn at the player's exact region location and protect the item before spawn events run. */
    private DropResult dropReturn(Player player, ItemStack stack) {
        org.bukkit.entity.Item[] created = { null };
        try {
            var drop = player.getWorld().dropItem(player.getLocation(), stack.clone(), item -> {
                created[0] = item;
                item.setOwner(player.getUniqueId());
                item.setUnlimitedLifetime(true);
            });
            if (drop == null) drop = created[0];
            if (drop != null && drop.isValid()) return DropResult.DELIVERED;
            // Paper can return an invalid entity if an ItemSpawnEvent was cancelled.
            LOG.warning("Sell-tray overflow spawn was cancelled for " + player.getUniqueId() + "; return will be retried");
            return DropResult.RETRY;
        } catch (RuntimeException ex) {
            if (created[0] != null) {
                try {
                    if (created[0].isValid()) {
                        LOG.log(Level.WARNING, "Sell-tray drop spawned despite an error; not retrying it", ex);
                        return DropResult.DELIVERED;
                    }
                } catch (RuntimeException inspect) {
                    ex.addSuppressed(inspect);
                    LOG.log(Level.SEVERE, "Uncertain sell-tray drop for " + player.getUniqueId() + "; administrator review required", ex);
                    return DropResult.REVIEW;
                }
            }
            LOG.log(Level.WARNING, "Could not spawn sell-tray overflow; return will be retried", ex);
            return DropResult.RETRY;
        }
    }
}
