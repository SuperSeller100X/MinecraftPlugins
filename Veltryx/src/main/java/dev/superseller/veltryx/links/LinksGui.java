package dev.superseller.veltryx.links;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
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

/** A read-only menu whose URLs are entirely supplied by the server owner. */
public final class LinksGui implements CommandExecutor, Listener {
    private static final class Holder implements InventoryHolder {
        final UUID owner;
        final Map<Integer, LinksCatalog.Entry> entries = new HashMap<>();
        Inventory inventory;
        boolean opening;
        Holder(UUID owner) { this.owner = owner; }
        @Override public Inventory getInventory() { return inventory; }
    }
    private final Path file;
    private final Messages messages;
    private final Logger logger;
    private volatile LinksCatalog catalog = LinksCatalog.empty();

    public LinksGui(Path file, Messages messages, Logger logger) {
        this.file = file; this.messages = messages; this.logger = logger;
    }
    /** Failed edits leave the last valid catalog active. */
    public void reload() {
        try { catalog = LinksCatalog.load(file); }
        catch (java.io.IOException | org.bukkit.configuration.InvalidConfigurationException | IllegalArgumentException ex) {
            logger.log(Level.SEVERE, "Could not load links.yml; keeping the previous links", ex);
        }
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { messages.send(sender, "general.players-only"); return true; }
        if (!player.hasPermission("veltryx.links")) { messages.send(player, "general.no-permission"); return true; }
        LinksCatalog snapshot = catalog;
        Holder holder = new Holder(player.getUniqueId());
        holder.inventory = Bukkit.createInventory(holder, snapshot.inventorySize(), Txt.legacy("§8Links"));
        for (LinksCatalog.Entry entry : snapshot.entries()) {
            ItemStack icon = new ItemStack(entry.icon());
            ItemMeta meta = icon.getItemMeta();
            if (meta == null) continue;
            meta.displayName(Txt.legacy(colors(entry.name())));
            meta.lore(Txt.legacy(List.of("§7Click to open this link.")));
            if (!icon.setItemMeta(meta)) continue;
            holder.entries.put(entry.slot(), entry);
            holder.inventory.setItem(entry.slot(), icon);
        }
        player.openInventory(holder.inventory);
        return true;
    }
    private static String colors(String value) {
        return value.replaceAll("(?i)&([0-9a-fk-or])", "§$1");
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !holder.owner.equals(player.getUniqueId())
                || holder.opening || !player.hasPermission("veltryx.links")) return;
        if (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
        LinksCatalog.Entry entry = holder.entries.get(event.getRawSlot());
        if (entry == null) return;
        if (!entry.equals(catalog.get(entry.id()))) { messages.send(player, "links.changed"); return; }
        holder.opening = true;
        // Vanilla clients do not allow an inventory packet to open a browser.
        // Close safely next tick and send an OPEN_URL component the player can click.
        if (!PlatformScheduler.tryRunForPlayer(player, () -> {
            if (!player.hasPermission("veltryx.links") || !entry.equals(catalog.get(entry.id()))) {
                messages.send(player, "links.changed"); return;
            }
            if (player.getOpenInventory() != null && player.getOpenInventory().getTopInventory() == holder.inventory)
                player.closeInventory();
            player.sendMessage(Txt.legacy("§eClick to open " + colors(entry.name()) + "§e: §b" + entry.url())
                    .clickEvent(ClickEvent.openUrl(entry.url())));
        })) holder.opening = false;
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }
}
