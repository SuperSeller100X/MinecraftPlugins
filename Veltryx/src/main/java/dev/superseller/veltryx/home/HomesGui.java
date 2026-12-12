package dev.superseller.veltryx.home;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.model.HomeLocation;
import dev.superseller.veltryx.util.Money;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** HomesGUI-style slot overview, confirmation dialogs and a persistent icon picker. */
public final class HomesGui implements Listener {
    private abstract static class Holder implements InventoryHolder {
        final UUID owner; Inventory inventory; boolean transitioning;
        Holder(UUID owner) { this.owner = owner; }
        @Override public Inventory getInventory() { return inventory; }
    }
    public static final class OverviewHolder extends Holder {
        final int page, capacity; final long nextPrice;
        final Map<Integer, HomeLocation> shown = new HashMap<>();
        OverviewHolder(UUID owner, int page, int capacity, long nextPrice) {
            super(owner); this.page=page; this.capacity=capacity; this.nextPrice=nextPrice;
        }
    }
    private static final class ConfirmHolder extends Holder {
        final HomeLocation expected; final int page; final boolean delete;
        ConfirmHolder(UUID owner, HomeLocation expected, int page, boolean delete) {
            super(owner); this.expected=expected; this.page=page; this.delete=delete;
        }
    }
    public static final class DetailHolder extends Holder {
        final HomeLocation expected;
        DetailHolder(UUID owner, HomeLocation expected) { super(owner); this.expected=expected; }
    }
    public static final class IconHolder extends Holder {
        final HomeLocation expected; final int page, homePage; final boolean detail;
        final List<Material> materials = new ArrayList<>();
        IconHolder(UUID owner, HomeLocation expected, int page, int homePage, boolean detail) {
            super(owner); this.expected=expected; this.page=page; this.homePage=homePage; this.detail=detail;
        }
    }
    private static final class RenamePending {
        final HomeLocation expected;
        final java.util.concurrent.atomic.AtomicBoolean claimed = new java.util.concurrent.atomic.AtomicBoolean();
        RenamePending(HomeLocation expected) { this.expected=expected; }
    }
    private final Map<UUID, RenamePending> pendingRenames = new ConcurrentHashMap<>();
    private java.util.function.Consumer<Player> cancelOtherPrompt = player -> { };
    private final HomeService service;
    private final Messages messages;

    public HomesGui(HomeService service, EconomyService economy, Messages messages, VeltryxConfig config) {
        this.service=service; this.messages=messages;
    }
    public void attachPromptCancellation(java.util.function.Consumer<Player> cancel) { this.cancelOtherPrompt=cancel; }
    public void cancelPendingRename(Player player) {
        RenamePending pending = pendingRenames.remove(player.getUniqueId());
        if (pending != null) messages.send(player, "home.rename-cancelled", Map.of("name", pending.expected.name()));
    }
    public void open(Player player) { open(player, 0); }
    private void open(Player player, int requestedPage) {
        schedule(player, () -> {
            if (!player.hasPermission("veltryx.home")) { messages.send(player, "general.no-permission"); return; }
            int capacity = service.availableSlots(player);
            List<HomeLocation> homes = service.list(player.getUniqueId());
            int pages = Math.max(1, (capacity + 44) / 45);
            int page = Math.max(0, Math.min(requestedPage, pages - 1));
            long price = service.nextPrice(player);
            OverviewHolder h = new OverviewHolder(player.getUniqueId(), page, capacity, price);
            Inventory inv = Bukkit.createInventory(h, 54, Txt.legacy("§8§lYour Homes §7(" + (page+1) + "/" + pages + ")"));
            h.inventory=inv; fill(inv);
            Map<Integer, HomeLocation> bySlot = new HashMap<>();
            for (HomeLocation home : homes) bySlot.put(home.slot(), home);
            for (int i=0; i<45; i++) {
                int number = page*45+i+1;
                if (number > capacity) break;
                HomeLocation home = bySlot.get(number);
                if (home == null) {
                    inv.setItem(i, item(Material.GRAY_BED, "§eSet home #" + number,
                            List.of("§7This slot is unlocked.", "§aClick to save your current location.")));
                } else {
                    h.shown.put(number, home);
                    List<String> lore = new ArrayList<>();
                    if (!home.name().equals(String.valueOf(number))) lore.add("§7Name: §f" + home.name());
                    lore.add("§7World: §f" + home.world());
                    lore.add(String.format(java.util.Locale.ROOT, "§7Position: §f%.1f, %.1f, %.1f", home.x(), home.y(), home.z()));
                    lore.add("§aLeft-click: teleport"); lore.add("§eRight-click: update");
                    lore.add("§cShift-left: delete"); lore.add("§bShift-right: icon / rename");
                    inv.setItem(i, item(iconOf(home), "§6Home #" + number, lore));
                }
            }
            if (page > 0) inv.setItem(45, item(Material.ARROW, "§ePrevious page", List.of()));
            inv.setItem(48, item(Material.BOOK, "§bHome information", List.of(
                    "§7Saved: §f" + homes.size(), "§7Unlocked: §f" + capacity,
                    "§7Purchased: §f" + service.purchasedSlots(player), "§7Next: §f$" + Money.formatNumber(price))));
            inv.setItem(49, item(Material.EMERALD, "§aBuy a permanent home slot", List.of(
                    "§7Next slot: §f$" + Money.formatNumber(price), "§7Deleting a home keeps its slot.", "§eClick to buy one.")));
            inv.setItem(50, item(Material.BARRIER, "§cClose", List.of()));
            if (page + 1 < pages) inv.setItem(53, item(Material.ARROW, "§eNext page", List.of()));
            player.openInventory(inv);
        });
    }

    private void openConfirm(Player player, HomeLocation home, int page, boolean delete) {
        schedule(player, () -> {
            ConfirmHolder h = new ConfirmHolder(player.getUniqueId(), home, page, delete);
            Inventory inv = Bukkit.createInventory(h, 9, Txt.legacy((delete ? "§cDelete" : "§eUpdate") + " home #" + home.slot() + "?"));
            h.inventory=inv;
            inv.setItem(3, item(Material.LIME_WOOL, "§aConfirm", List.of(delete
                    ? "§7Your purchased slot remains unlocked." : "§7Replace this location with where you stand.")));
            inv.setItem(5, item(Material.RED_WOOL, "§cCancel", List.of()));
            player.openInventory(inv);
        });
    }

    /** Legacy management screen remains available for name-based integrations. */
    public void openDetail(Player player, String reference) {
        schedule(player, () -> {
            if (!player.hasPermission("veltryx.home")) { messages.send(player, "general.no-permission"); return; }
            service.availableSlots(player);
            HomeLocation home = service.find(player.getUniqueId(), reference);
            if (home == null) { open(player); return; }
            DetailHolder h = new DetailHolder(player.getUniqueId(), home);
            Inventory inv = Bukkit.createInventory(h, 27, Txt.legacy("§8Home #" + home.slot())); h.inventory=inv;
            inv.setItem(4, item(iconOf(home), "§b" + home.name(), List.of("§7Slot #" + home.slot())));
            inv.setItem(10, item(Material.ENDER_PEARL, "§aTeleport", List.of()));
            inv.setItem(12, item(Material.WRITABLE_BOOK, "§eRename", List.of("§7Type the new name in chat.")));
            inv.setItem(14, item(Material.COMPASS, "§bChange icon", List.of()));
            inv.setItem(16, item(Material.BARRIER, "§cDelete", List.of()));
            inv.setItem(22, item(Material.ARROW, "§7Back", List.of()));
            player.openInventory(inv);
        });
    }
    public void openIcons(Player player, String reference, int page) {
        schedule(player, () -> {
            service.availableSlots(player);
            HomeLocation home = service.find(player.getUniqueId(), reference);
            if (home == null) { open(player); return; }
            openIcons(player, home, page, (home.slot()-1)/45, true);
        });
    }
    private void openIcons(Player player, HomeLocation home, int requestedPage, int homePage, boolean detail) {
        schedule(player, () -> {
            if (!service.unchanged(player, home)) { messages.send(player, "home.changed"); open(player, homePage); return; }
            List<Material> all = new ArrayList<>();
            for (Material m : Material.values()) if (m.isItem() && m != Material.AIR) all.add(m);
            int pages = Math.max(1, (all.size()+44)/45);
            int page = Math.max(0, Math.min(requestedPage, pages-1));
            IconHolder h = new IconHolder(player.getUniqueId(), home, page, homePage, detail);
            Inventory inv = Bukkit.createInventory(h, 54, Txt.legacy("§8Icon for home #" + home.slot() + " §7(" + (page+1) + "/" + pages + ")"));
            h.inventory=inv; fill(inv);
            for (int i=0; i<45 && page*45+i<all.size(); i++) {
                Material m=all.get(page*45+i); h.materials.add(m);
                inv.setItem(i, item(m, "§f" + m.name(), List.of("§eClick to use this icon.")));
            }
            if (page>0) inv.setItem(45, item(Material.ARROW, "§ePrevious page", List.of()));
            inv.setItem(47, item(Material.WRITABLE_BOOK, "§eManage or rename", List.of("§7Open this home's manage screen.")));
            inv.setItem(48, item(Material.LIME_DYE, "§aDefault icon", List.of()));
            inv.setItem(49, item(Material.BARRIER, "§cBack", List.of()));
            if (page+1<pages) inv.setItem(53, item(Material.ARROW, "§eNext page", List.of()));
            player.openInventory(inv);
        });
    }

    @EventHandler(ignoreCancelled = true) public void onClick(InventoryClickEvent event) {
        if (event.isCancelled()) return;
        try { handleClick(event); }
        catch (RuntimeException ex) {
            event.setCancelled(true);
            java.util.logging.Logger.getLogger(HomesGui.class.getName()).log(
                    java.util.logging.Level.SEVERE, "Could not process home menu", ex);
            if (event.getWhoClicked() instanceof Player player) messages.send(player, "home.storage-error");
        }
    }
    private void handleClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder h)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !h.owner.equals(player.getUniqueId())
                || h.transitioning || event.getClickedInventory() == null || event.getClickedInventory().getHolder() != h) return;
        if (!player.hasPermission("veltryx.home")) { messages.send(player, "general.no-permission"); return; }
        ClickType click=event.getClick();
        if (click!=ClickType.LEFT && click!=ClickType.RIGHT && click!=ClickType.SHIFT_LEFT && click!=ClickType.SHIFT_RIGHT) return;
        int slot=event.getSlot();
        if (h instanceof OverviewHolder overview) {
            if (slot>=0 && slot<45) {
                int number=overview.page*45+slot+1;
                if (number>overview.capacity) return;
                HomeLocation shown=overview.shown.get(number), current=service.slot(player, number);
                if (!java.util.Objects.equals(shown,current)) { h.transitioning=true; messages.send(player,"home.changed"); open(player,overview.page); return; }
                h.transitioning=true;
                if (shown==null) { send(player, service.setSlotIfUnchanged(player, number, null)); open(player,overview.page); }
                else if (click==ClickType.SHIFT_RIGHT) openIcons(player, shown, 0, overview.page, false);
                else if (click==ClickType.SHIFT_LEFT) openConfirm(player, shown, overview.page, true);
                else if (click==ClickType.RIGHT) openConfirm(player, shown, overview.page, false);
                else {
                    HomeService.Result result=service.teleportIfUnchanged(player, shown); send(player,result);
                    if (result.ok()) schedule(player, player::closeInventory); else open(player,overview.page);
                }
            } else if (slot==45 && overview.page>0) { h.transitioning=true; open(player,overview.page-1); }
            else if (slot==53 && (overview.page+1)*45<overview.capacity) { h.transitioning=true; open(player,overview.page+1); }
            else if (slot==49) { h.transitioning=true; send(player,service.purchase(player,1,overview.nextPrice)); open(player,overview.page); }
            else if (slot==50) { h.transitioning=true; PlatformScheduler.runForPlayer(player,player::closeInventory); }
        } else if (h instanceof ConfirmHolder confirm) {
            if (slot==5) { h.transitioning=true; open(player,confirm.page); }
            else if (slot==3) {
                h.transitioning=true;
                send(player, confirm.delete ? service.deleteIfUnchanged(player,confirm.expected)
                        : service.setSlotIfUnchanged(player,confirm.expected.slot(),confirm.expected));
                open(player,confirm.page);
            }
        } else if (h instanceof DetailHolder detail) {
            HomeLocation home=detail.expected;
            if (!service.unchanged(player,home)) { h.transitioning=true; messages.send(player,"home.changed"); open(player); return; }
            if (slot==10) { h.transitioning=true; HomeService.Result result=service.teleportIfUnchanged(player,home); send(player,result); if(result.ok()) PlatformScheduler.runForPlayer(player,player::closeInventory); }
            else if (slot==12) {
                h.transitioning=true;
                // Cancel a queued response immediately; the GUI close itself
                // still has to wait until after the inventory click event.
                cancelOtherPrompt.accept(player); cancelPendingRename(player);
                schedule(player, () -> {
                    if (!service.unchanged(player,home)) { messages.send(player,"home.changed"); open(player); return; }
                    cancelOtherPrompt.accept(player); cancelPendingRename(player); player.closeInventory();
                    pendingRenames.put(player.getUniqueId(),new RenamePending(home));
                    messages.send(player,"home.rename-prompt",Map.of("name",home.name()));
                });
            } else if (slot==14) { h.transitioning=true; openIcons(player,home,0,(home.slot()-1)/45,true); }
            else if (slot==16) { h.transitioning=true; openConfirm(player,home,(home.slot()-1)/45,true); }
            else if (slot==22) { h.transitioning=true; open(player,(home.slot()-1)/45); }
        } else if (h instanceof IconHolder icons) {
            if (!service.unchanged(player,icons.expected)) { h.transitioning=true; messages.send(player,"home.changed"); open(player,icons.homePage); return; }
            if (slot>=0 && slot<icons.materials.size()) {
                h.transitioning=true; send(player,service.setIconIfUnchanged(player,icons.expected,icons.materials.get(slot).name())); returnFromIcons(player,icons);
            } else if (slot==48) { h.transitioning=true; send(player,service.setIconIfUnchanged(player,icons.expected,null)); returnFromIcons(player,icons); }
            else if (slot==47) { h.transitioning=true; openDetail(player,String.valueOf(icons.expected.slot())); }
            else if (slot==45 && icons.page>0) { h.transitioning=true; openIcons(player,icons.expected,icons.page-1,icons.homePage,icons.detail); }
            else if (slot==53) { h.transitioning=true; openIcons(player,icons.expected,icons.page+1,icons.homePage,icons.detail); }
            else if (slot==49) { h.transitioning=true; returnFromIcons(player,icons); }
        }
    }
    private void returnFromIcons(Player player, IconHolder icons) {
        if (icons.detail) openDetail(player,String.valueOf(icons.expected.slot())); else open(player,icons.homePage);
    }
    @EventHandler public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }
    @EventHandler(ignoreCancelled=true) public void onChat(AsyncPlayerChatEvent event) {
        Player player=event.getPlayer(); RenamePending pending=pendingRenames.get(player.getUniqueId());
        if (pending==null) return;
        event.setCancelled(true);
        if (!pending.claimed.compareAndSet(false,true)) return;
        String typed=event.getMessage().trim();
        schedule(player, () -> {
            if (!pendingRenames.remove(player.getUniqueId(),pending)) return;
            if (!player.hasPermission("veltryx.home")) { messages.send(player,"general.no-permission"); return; }
            if (typed.equalsIgnoreCase("cancel")) messages.send(player,"home.rename-cancelled",Map.of("name",pending.expected.name()));
            else send(player,service.renameIfUnchanged(player,pending.expected,typed));
        });
    }
    @EventHandler public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) { pendingRenames.remove(event.getPlayer().getUniqueId()); }
    private void schedule(Player player, Runnable task) {
        PlatformScheduler.runForPlayer(player, () -> {
            try { task.run(); }
            catch (RuntimeException ex) {
                java.util.logging.Logger.getLogger(HomesGui.class.getName()).log(
                        java.util.logging.Level.SEVERE, "Could not open or update home menu", ex);
                messages.send(player, "home.storage-error");
            }
        });
    }
    private void send(Player player, HomeService.Result result) { messages.send(player,result.templateKey(),result.values()); }
    private Material iconOf(HomeLocation home) {
        String icon=service.icon(home.owner(),home.name()); Material material=icon==null?null:Material.matchMaterial(icon);
        return material==null || !material.isItem() ? Material.BLUE_BED : material;
    }
    private static void fill(Inventory inv) { for(int i=0;i<inv.getSize();i++) inv.setItem(i,item(Material.BLACK_STAINED_GLASS_PANE,"§8 ",List.of())); }
    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack stack=new ItemStack(material); ItemMeta meta=stack.getItemMeta();
        if(meta!=null) { meta.displayName(Txt.legacy(name)); meta.lore(Txt.legacy(lore)); stack.setItemMeta(meta); }
        return stack;
    }
}
