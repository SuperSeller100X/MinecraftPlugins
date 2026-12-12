package dev.superseller.veltryx.bounty;

import dev.superseller.veltryx.model.Bounty;
import dev.superseller.veltryx.util.Money;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

/** Read-only, paginated leaderboard of active bounties. */
public final class BountyGui implements Listener {
    private static final class Holder implements InventoryHolder {
        int page; Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }
    private final BountyService service;
    public BountyGui(BountyService service) { this.service = service; }
    public void open(Player player, int page) {
        PlatformScheduler.runForPlayer(player, () -> {
            if (!player.hasPermission("veltryx.bounty")) return;
            List<Bounty> all = service.all();
            int pages = Math.max(1, (all.size() + 44) / 45);
            Holder holder = new Holder(); holder.page = Math.max(0, Math.min(page, pages - 1));
            Inventory inv = Bukkit.createInventory(holder, 54, Txt.legacy("§8Bounties")); holder.inventory = inv;
            for (int i = 0; i < 45 && holder.page * 45 + i < all.size(); i++) {
                Bounty bounty = all.get(holder.page * 45 + i);
                ItemStack head = new ItemStack(Material.PLAYER_HEAD);
                ItemMeta meta = head.getItemMeta();
                if (meta instanceof SkullMeta skull) skull.setOwningPlayer(Bukkit.getOfflinePlayer(bounty.target()));
                if (meta != null) {
                    meta.displayName(Txt.legacy("§e" + bounty.targetName()));
                    meta.lore(Txt.legacy(List.of("§7Bounty: §a$" + Money.formatNumber(bounty.amount()),
                            "§7Defeat this player to claim it.")));
                    head.setItemMeta(meta);
                }
                inv.setItem(i, head);
            }
            if (all.isEmpty()) inv.setItem(22, icon(Material.PAPER, "§7No active bounties"));
            if (holder.page > 0) inv.setItem(45, icon(Material.ARROW, "§ePrevious page"));
            inv.setItem(49, icon(Material.PAPER, "§7Page " + (holder.page + 1) + "/" + pages));
            if (holder.page + 1 < pages) inv.setItem(53, icon(Material.ARROW, "§eNext page"));
            player.openInventory(inv);
        });
    }
    private static ItemStack icon(Material material, String name) {
        ItemStack stack = new ItemStack(material); ItemMeta meta = stack.getItemMeta();
        if (meta != null) { meta.displayName(Txt.legacy(name)); stack.setItemMeta(meta); } return stack;
    }
    @EventHandler(ignoreCancelled = true) public void onClick(InventoryClickEvent event) {
        if (event.isCancelled()) return;
        if (!(event.getInventory().getHolder() instanceof Holder h)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player p) || event.getClickedInventory() == null
                || event.getClickedInventory().getHolder() != h) return;
        if (event.getSlot() == 45) open(p, h.page - 1);
        else if (event.getSlot() == 53) open(p, h.page + 1);
    }
    @EventHandler public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }
}
