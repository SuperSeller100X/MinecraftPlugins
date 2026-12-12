package dev.superseller.veltryx.skins;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Players;
import dev.superseller.veltryx.util.Txt;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Read-only owned-skins menu, held-item equip, and OP-only grant management. */
public final class SkinCommands implements CommandExecutor, TabCompleter, Listener {
    private static final class Holder implements InventoryHolder {
        final UUID owner;
        final int page;
        final List<SkinCatalog.Entry> entries;
        Inventory inventory;
        volatile boolean pending;
        Holder(UUID owner, int page, List<SkinCatalog.Entry> entries) {
            this.owner = owner; this.page = page; this.entries = entries;
        }
        @Override public Inventory getInventory() { return inventory; }
    }
    private final SkinService skins;
    private final Messages messages;
    public SkinCommands(SkinService skins, Messages messages) { this.skins = skins; this.messages = messages; }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        boolean menuOnly = label.equalsIgnoreCase("skins") || label.equalsIgnoreCase("veltryx:skins");
        if (args.length == 0) {
            if (!(sender instanceof Player player)) { messages.send(sender, "general.players-only"); return true; }
            if (!player.hasPermission("veltryx.skins")) { messages.send(player, "general.no-permission"); return true; }
            open(player, 0); return true;
        }
        if (menuOnly) { messages.send(sender, "skins.usage"); return true; }
        if (args[0].equalsIgnoreCase("equip")) {
            if (!(sender instanceof Player player)) { messages.send(sender, "general.players-only"); return true; }
            if (!player.hasPermission("veltryx.skins")) { messages.send(player, "general.no-permission"); return true; }
            if (args.length < 2) { messages.send(sender, "skins.usage"); return true; }
            String name = String.join(" ", Arrays.copyOfRange(args, 1, args.length));
            apply(player, name); return true;
        }
        boolean give = args[0].equalsIgnoreCase("give"), revoke = args[0].equalsIgnoreCase("revoke");
        if (!give && !revoke) { messages.send(sender, "skins.usage"); return true; }
        if (!sender.isOp()) { messages.send(sender, "general.no-permission"); return true; }
        if (args.length < 3) { messages.send(sender, "skins.usage"); return true; }
        SkinCatalog.Entry entry = skins.catalog().find(String.join(" ", Arrays.copyOfRange(args, 2, args.length)));
        if (entry == null) { messages.send(sender, "skins.unknown"); return true; }
        OfflinePlayer target = Players.offline(args[1]);
        if (target == null) { messages.send(sender, "general.player-not-found", Map.of("input", args[1])); return true; }
        if (give && entry.ogOnly() && !skins.hasOg(target.getUniqueId())) {
            messages.send(sender, "skins.og-only"); return true;
        }
        SkinOwnershipStore.Result result = give ? skins.ownership().grant(target.getUniqueId(), entry.id())
                : skins.ownership().revoke(target.getUniqueId(), entry.id());
        Map<String, String> values = Map.of("player", Players.name(target, args[1]), "skin", entry.name());
        switch (result) {
            case SAVED -> messages.send(sender, give ? "skins.granted" : "skins.revoked", values);
            case ALREADY_OWNED -> messages.send(sender, "skins.already-granted", values);
            case NOT_OWNED -> messages.send(sender, "skins.not-granted", values);
            case UNAVAILABLE -> messages.send(sender, "skins.unavailable");
        }
        return true;
    }
    private void apply(Player player, String id) { reportApply(player, id, skins.apply(player, id)); }
    private void apply(Player player, SkinCatalog.Entry entry) {
        reportApply(player, entry.id(), skins.applyIfUnchanged(player, entry));
    }
    private void reportApply(Player player, String id, SkinService.Result result) {
        SkinCatalog.Entry entry = skins.catalog().find(id);
        switch (result) {
            case APPLIED -> messages.send(player, "skins.applied", Map.of("skin", entry == null ? id : entry.name()));
            case UNAVAILABLE, FAILED -> messages.send(player, "skins.unavailable");
            case UNKNOWN -> messages.send(player, "skins.unknown");
            case NOT_OWNED -> messages.send(player, "skins.not-owned");
            case OG_ONLY -> messages.send(player, "skins.og-only");
            case WRONG_ITEM -> messages.send(player, "skins.wrong-item", Map.of("material", entry == null ? "item" : entry.material().name()));
            case PROTECTED -> messages.send(player, "skins.protected");
            case CHANGED -> messages.send(player, "skins.changed");
        }
    }
    private void open(Player player, int requestedPage) {
        if (!skins.ownership().available()) { messages.send(player, "skins.unavailable"); return; }
        List<SkinCatalog.Entry> entries = skins.availableTo(player.getUniqueId());
        int page = Math.max(0, Math.min(requestedPage, Math.max(0, (entries.size() - 1) / 45)));
        Holder holder = new Holder(player.getUniqueId(), page, entries);
        holder.inventory = Bukkit.createInventory(holder, 54, Txt.legacy("§8Your item skins"));
        for (int i = 0; i < 45 && page * 45 + i < entries.size(); i++) {
            SkinCatalog.Entry entry = entries.get(page * 45 + i);
            ItemStack icon = new ItemStack(entry.material());
            ItemMeta meta = icon.getItemMeta();
            if (meta == null) continue;
            meta.displayName(Txt.legacy("§b" + entry.name()));
            meta.lore(Txt.legacy(List.of("§7Hold a " + entry.material().name() + " in your main hand.", "§eClick to apply this skin.")));
            meta.setItemModel(entry.model());
            if (icon.setItemMeta(meta)) holder.inventory.setItem(i, icon);
        }
        if (entries.isEmpty()) holder.inventory.setItem(22, icon(Material.BARRIER, "§cNo owned skins", List.of("§7Ask an operator or unlock a rank skin.")));
        if (page > 0) holder.inventory.setItem(45, icon(Material.ARROW, "§ePrevious page", List.of()));
        if ((page + 1) * 45 < entries.size()) holder.inventory.setItem(53, icon(Material.ARROW, "§eNext page", List.of()));
        player.openInventory(holder.inventory);
    }
    private static ItemStack icon(Material material, String title, List<String> lore) {
        ItemStack result = new ItemStack(material); ItemMeta meta = result.getItemMeta();
        if (meta != null) { meta.displayName(Txt.legacy(title)); meta.lore(Txt.legacy(lore)); result.setItemMeta(meta); }
        return result;
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder)) return;
        event.setCancelled(true); // Includes bottom inventory, shift-click, hotbar swaps and drops.
        if (!(event.getWhoClicked() instanceof Player player) || !holder.owner.equals(player.getUniqueId())
                || holder.pending || !player.hasPermission("veltryx.skins")) return;
        if (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
        int slot = event.getRawSlot(), index = holder.page * 45 + slot;
        SkinCatalog.Entry entry = slot >= 0 && slot < 45 && index < holder.entries.size() ? holder.entries.get(index) : null;
        boolean previous = slot == 45 && holder.page > 0;
        boolean next = slot == 53 && (holder.page + 1) * 45 < holder.entries.size();
        if (entry == null && !previous && !next) return;
        holder.pending = true;
        // The cancellable scheduler refuses a global-thread fallback on Folia.
        // Its retirement callback may run off-region, so it only clears a flag.
        PlatformScheduler.Cancellable scheduled = PlatformScheduler.tryRunForPlayerCancellable(player, () -> {
            try {
                if (!player.hasPermission("veltryx.skins") || player.getOpenInventory() == null
                        || player.getOpenInventory().getTopInventory() != holder.inventory) return;
                if (previous || next) { open(player, holder.page + (previous ? -1 : 1)); return; }
                // The service atomically rechecks the preview, rank and grant.
                apply(player, entry);
            } finally { holder.pending = false; }
        }, () -> holder.pending = false);
        if (scheduled == null) { holder.pending = false; messages.send(player, "skins.unavailable"); }
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String label, String[] args) {
        if (label.equalsIgnoreCase("skins") || label.equalsIgnoreCase("veltryx:skins") || args.length == 0) return List.of();
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            if (sender instanceof Player && sender.hasPermission("veltryx.skins")) options.add("equip");
            if (sender.isOp()) options.addAll(List.of("give", "revoke"));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("equip") && sender instanceof Player player
                && player.hasPermission("veltryx.skins")) {
            for (SkinCatalog.Entry entry : skins.availableTo(player.getUniqueId())) options.add(entry.id());
        } else if (sender.isOp() && (args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("revoke"))) {
            if (args.length == 2) for (Player player : Bukkit.getOnlinePlayers()) options.add(player.getName());
            else if (args.length == 3) for (SkinCatalog.Entry entry : skins.catalog().entries()) options.add(entry.id());
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(value -> !value.toLowerCase(Locale.ROOT).startsWith(prefix));
        return options;
    }
}
