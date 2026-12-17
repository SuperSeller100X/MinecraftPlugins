package dev.superseller.veltryx.market;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.model.AhListing;
import dev.superseller.veltryx.settings.PreferencesStore;
import dev.superseller.veltryx.util.Money;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;
import dev.superseller.veltryx.util.VirtualSignPrompt;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Minimal listing browser and a paginated, item-depositing "Your listings" view. */
public final class AuctionGui implements Listener {
    public enum Sort {
        AZ("A–Z"), ZA("Z–A"), PRICE_LOW("Lowest price"), PRICE_HIGH("Highest price");
        final String label; Sort(String label) { this.label = label; }
        Sort next() { return values()[(ordinal() + 1) % values().length]; }
    }
    private static final class Holder implements InventoryHolder {
        final UUID owner; final boolean mine; final String query; final Sort sort; final int page;
        List<AhListing> view = List.of(); Inventory inventory; boolean transitioning;
        Holder(UUID owner, boolean mine, String query, Sort sort, int page) {
            this.owner = owner; this.mine = mine; this.query = query; this.sort = sort; this.page = page;
        }
        @Override public Inventory getInventory() { return inventory; }
    }
    private static final class Confirmation implements InventoryHolder {
        final UUID owner; final AhListing listing; final String query; final Sort sort; final int page;
        Inventory inventory; boolean transitioning;
        Confirmation(UUID owner, AhListing listing, String query, Sort sort, int page) {
            this.owner = owner; this.listing = listing; this.query = query; this.sort = sort; this.page = page;
        }
        @Override public Inventory getInventory() { return inventory; }
    }
    private final AhService service;
    private final EconomyService economy;
    private final Messages messages;
    private final PreferencesStore preferences;
    private final VirtualSignPrompt sign;
    public AuctionGui(AhService service, EconomyService economy, Messages messages,
                      PreferencesStore preferences, VirtualSignPrompt sign) {
        this.service = service; this.economy = economy; this.messages = messages; this.preferences = preferences; this.sign = sign;
    }
    public void open(Player player, boolean mine, int page) { open(player, mine, page, "", Sort.AZ); }
    private void open(Player player, boolean mine, int page, String query, Sort sort) {
        PlatformScheduler.runForPlayer(player, () -> {
            if (!player.hasPermission("veltryx.ah")) { messages.send(player, "general.no-permission"); return; }
            long now = System.currentTimeMillis();
            List<AhListing> view = new ArrayList<>(mine ? service.listingsOf(player.getUniqueId()) : service.liveListings(now));
            if (!mine && !query.isBlank()) view.removeIf(listing -> !matches(listing, query));
            if (!mine) view.sort(comparator(sort));
            // A full last page still needs an empty page for the next deposit.
            int pages = mine ? view.size() / 45 + 1 : Math.max(1, (view.size() + 44) / 45);
            int current = Math.max(0, Math.min(page, pages - 1));
            Holder holder = new Holder(player.getUniqueId(), mine, query, sort, current); holder.view = List.copyOf(view);
            Inventory inventory = Bukkit.createInventory(holder, 54, Txt.legacy(mine ? "§8Your listings" : "§8Auction house"));
            holder.inventory = inventory;
            for (int i = 0; i < 45 && current * 45 + i < view.size(); i++) {
                AhListing listing = view.get(current * 45 + i);
                inventory.setItem(i, listingIcon(listing, player.getUniqueId(), mine, now));
            }
            if (current > 0) inventory.setItem(45, icon(Material.ARROW, "§ePrevious page", List.of()));
            if (mine) {
                inventory.setItem(47, icon(Material.PAPER, "§eHow to list", List.of(
                        "§7Place an item in an empty slot", "§7or shift-click from your inventory.",
                        "§7Enter the total price on the sign.", "§7Click an active listing to reclaim it.",
                        "§7Shift-click a draft to reclaim it.")));
                inventory.setItem(49, icon(Material.GOLD_INGOT, "§6Your balance: §a$" + Money.formatCompact(economy.getBalanceExact(player.getUniqueId())),
                        List.of("§7Page " + (current + 1) + "/" + pages)));
                inventory.setItem(51, icon(Material.CHEST, "§eBrowse auctions", List.of()));
            } else {
                inventory.setItem(47, icon(Material.COMPASS, "§eSearch items", List.of(
                        "§7Current: " + (query.isBlank() ? "all items" : query), "§eClick to search on a sign.", "§7Blank clears the search.")));
                inventory.setItem(49, icon(Material.HOPPER, "§eSort: §f" + sort.label,
                        List.of("§7A–Z, Z–A, lowest or highest price", "§eClick to change", "§7Page " + (current + 1) + "/" + pages)));
                inventory.setItem(51, icon(Material.CHEST, "§eYour listings", List.of("§7List, reclaim and price your items.")));
            }
            if (current + 1 < pages) inventory.setItem(53, icon(Material.ARROW, "§eNext page", List.of()));
            player.openInventory(inventory);
        });
    }
    private Comparator<AhListing> comparator(Sort sort) {
        Comparator<AhListing> name = Comparator.comparing(this::name, String.CASE_INSENSITIVE_ORDER);
        Comparator<AhListing> price = Comparator.comparing(AhListing::priceExactCents);
        Comparator<AhListing> selected = switch (sort) {
            case AZ -> name; case ZA -> name.reversed(); case PRICE_LOW -> price; case PRICE_HIGH -> price.reversed();
        };
        return selected.thenComparing(AhListing::id);
    }
    private String name(AhListing listing) {
        ItemStack item = service.listingItem(listing);
        ItemMeta meta = item == null ? null : item.getItemMeta();
        if (meta != null && meta.displayName() != null)
            return PlainTextComponentSerializer.plainText().serialize(meta.displayName());
        if (meta != null && meta.hasItemName())
            return PlainTextComponentSerializer.plainText().serialize(meta.itemName());
        return AhService.displayName(listing.material());
    }
    private boolean matches(AhListing listing, String query) {
        String q = query.toLowerCase(Locale.ROOT).replace('_', ' ').trim();
        return name(listing).toLowerCase(Locale.ROOT).contains(q)
                || listing.material().toLowerCase(Locale.ROOT).replace('_', ' ').contains(q);
    }
    private ItemStack listingIcon(AhListing listing, UUID viewer, boolean mine, long now) {
        ItemStack source = service.listingItem(listing);
        if (source == null) return icon(Material.BARRIER, "§cListing unavailable", List.of("§7Contact an administrator."));
        ItemStack stack = source.clone(); ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            List<Component> lore = meta.lore() == null ? new ArrayList<>() : new ArrayList<>(meta.lore());
            if (!lore.isEmpty()) lore.add(Component.empty());
            lore.add(Txt.legacy("§7Seller: §f" + listing.sellerName()));
            lore.add(Txt.legacy("§7Amount: §f" + listing.amount()));
            if (listing.isDraft()) {
                lore.add(Txt.legacy("§eAwaiting price — click to price."));
                lore.add(Txt.legacy("§7Shift-click to reclaim."));
            } else {
                lore.add(Txt.legacy("§7Total price: §a$" + Money.formatNumber(listing.priceExactCents())));
                lore.add(Txt.legacy(mine ? (listing.isLiveAt(now) ? "§eClick to cancel and reclaim." : "§cExpired — click to reclaim.")
                        : listing.seller().equals(viewer) ? "§7Your listing" : "§eClick to buy."));
            }
            meta.lore(lore); stack.setItemMeta(meta);
        }
        return stack;
    }
    private static ItemStack icon(Material type, String name, List<String> lore) {
        ItemStack item = new ItemStack(type); ItemMeta meta = item.getItemMeta();
        if (meta != null) { meta.displayName(Txt.legacy(name)); meta.lore(Txt.legacy(lore)); item.setItemMeta(meta); }
        return item;
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (event.getInventory().getHolder() instanceof Confirmation confirmation) { onConfirmation(event, confirmation); return; }
        if (!(event.getInventory().getHolder() instanceof Holder holder)) return;
        if (!(event.getWhoClicked() instanceof Player player) || !holder.owner.equals(player.getUniqueId()) || holder.transitioning) {
            event.setCancelled(true); return;
        }
        if (!player.hasPermission("veltryx.ah")) { event.setCancelled(true); messages.send(player, "general.no-permission"); return; }
        if (event.getAction() == InventoryAction.COLLECT_TO_CURSOR || event.getClick() == ClickType.DOUBLE_CLICK) {
            event.setCancelled(true); return;
        }
        Inventory clicked = event.getClickedInventory();
        if (clicked == null) return;
        if (clicked.getHolder() != holder) {
            if (event.isShiftClick()) {
                event.setCancelled(true);
                if (!holder.mine || event.getSlot() < 0 || event.getSlot() >= 36) return;
                ItemStack source = clicked.getItem(event.getSlot());
                if (empty(source)) return;
                ItemStack snapshot = source.clone(); clicked.setItem(event.getSlot(), null);
                AhService.Result draft = service.createDraft(player, snapshot);
                if (!draft.ok()) { clicked.setItem(event.getSlot(), snapshot); messages.send(player, draft.templateKey(), draft.values()); return; }
                holder.transitioning = true; askPrice(player, draft.values().get("id"), holder.page); return;
            }
            return;
        }
        event.setCancelled(true);
        int slot = event.getSlot();
        if (slot == 45 || slot == 53) {
            holder.transitioning = true; open(player, holder.mine, holder.page + (slot == 45 ? -1 : 1), holder.query, holder.sort); return;
        }
        if (slot == 51) { holder.transitioning = true; open(player, !holder.mine, 0, holder.query, holder.sort); return; }
        if (!holder.mine && slot == 49) { holder.transitioning = true; open(player, false, 0, holder.query, holder.sort.next()); return; }
        if (!holder.mine && slot == 47) {
            holder.transitioning = true;
            sign.ask(player, "Search items", text -> open(player, false, 0, text, holder.sort),
                    () -> open(player, false, 0, "", holder.sort)); return;
        }
        if (slot < 0 || slot >= 45) return;
        int index = holder.page * 45 + slot;
        if (index >= holder.view.size()) {
            if (!holder.mine || empty(event.getCursor()) || event.isShiftClick()) return;
            ItemStack snapshot = event.getCursor().clone();
            event.getView().setCursor(null);
            AhService.Result draft = service.createDraft(player, snapshot);
            if (!draft.ok()) { event.getView().setCursor(snapshot); messages.send(player, draft.templateKey(), draft.values()); return; }
            holder.transitioning = true; askPrice(player, draft.values().get("id"), holder.page); return;
        }
        AhListing listing = holder.view.get(index);
        holder.transitioning = true;
        if (holder.mine) {
            if (listing.isDraft() && !event.isShiftClick()) askPrice(player, listing.id(), holder.page);
            else { result(player, service.reclaim(player, listing.id())); open(player, true, holder.page, holder.query, holder.sort); }
        } else if (listing.seller().equals(player.getUniqueId())) open(player, true, 0, holder.query, holder.sort);
        else {
            AhService.PurchaseAttempt attempt = service.buyOrConfirm(player, listing, preferences.get(player.getUniqueId()));
            if (attempt.confirmationRequired()) confirm(player, listing, holder);
            else { result(player, attempt.result()); open(player, false, holder.page, holder.query, holder.sort); }
        }
    }
    private static boolean empty(ItemStack stack) { return stack == null || stack.getAmount() <= 0 || stack.getType().isAir(); }
    private void askPrice(Player player, String id, int page) {
        sign.ask(player, "Total price", input -> {
            if (!player.hasPermission("veltryx.ah")) { messages.send(player, "general.no-permission"); return; }
            BigInteger price = Money.parseExact(input);
            if (price == null || price.signum() <= 0) messages.send(player, "general.invalid-amount", Map.of("input", input));
            else result(player, service.publishDraft(player, id, price));
            open(player, true, page);
        }, () -> {
            AhService.Result returned = service.reclaim(player, id);
            result(player, returned); open(player, true, page);
        });
    }
    private void confirm(Player player, AhListing listing, Holder from) {
        PlatformScheduler.runForPlayer(player, () -> {
            Confirmation holder = new Confirmation(player.getUniqueId(), listing, from.query, from.sort, from.page);
            Inventory inv = Bukkit.createInventory(holder, 27, Txt.legacy("§8Confirm purchase")); holder.inventory = inv;
            inv.setItem(11, icon(Material.LIME_STAINED_GLASS_PANE, "§aConfirm purchase", List.of("§7Total: §a$" + Money.formatNumber(listing.priceExactCents()))));
            inv.setItem(13, listingIcon(listing, player.getUniqueId(), false, System.currentTimeMillis()));
            inv.setItem(15, icon(Material.RED_STAINED_GLASS_PANE, "§cCancel", List.of()));
            player.openInventory(inv);
        });
    }
    private void onConfirmation(InventoryClickEvent event, Confirmation h) {
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !h.owner.equals(player.getUniqueId()) || h.transitioning
                || event.getClickedInventory() == null || event.getClickedInventory().getHolder() != h) return;
        if (!player.hasPermission("veltryx.ah")) { messages.send(player, "general.no-permission"); return; }
        if (event.getSlot() != 11 && event.getSlot() != 15) return;
        h.transitioning = true;
        if (event.getSlot() == 11) result(player, service.buyExpected(player, h.listing));
        open(player, false, h.page, h.query, h.sort);
    }
    private void result(Player player, AhService.Result result) { messages.send(player, result.templateKey(), result.values()); }
    @EventHandler public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder
                || event.getView().getTopInventory().getHolder() instanceof Confirmation) {
            for (int slot : event.getRawSlots()) if (slot < event.getView().getTopInventory().getSize()) { event.setCancelled(true); return; }
        }
    }
}
