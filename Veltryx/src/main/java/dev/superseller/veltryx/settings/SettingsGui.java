package dev.superseller.veltryx.settings;

import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;

/** /settings: independent, persisted player preferences. */
public final class SettingsGui implements Listener, CommandExecutor, TabCompleter {
    private static final class Holder implements InventoryHolder {
        private Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }
    private final PreferencesStore store;
    private final SettingsListener settings;
    private final Messages messages;
    private final dev.superseller.veltryx.util.VirtualSignPrompt sign;

    public SettingsGui(PreferencesStore store, SettingsListener settings, Messages messages) {
        this(store, settings, messages, null);
    }
    public SettingsGui(PreferencesStore store, SettingsListener settings, Messages messages,
                       dev.superseller.veltryx.util.VirtualSignPrompt sign) {
        this.store = store; this.settings = settings; this.messages = messages; this.sign = sign;
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage(messages.render("general.players-only")); return true; }
        if (!player.hasPermission("veltryx.settings")) { messages.send(player, "general.no-permission", Map.of()); return true; }
        open(player); return true;
    }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return List.of();
    }
    public void open(Player player) {
        PlatformScheduler.runForPlayer(player, () -> {
            PreferencesStore.Preferences p = store.get(player.getUniqueId());
            Holder h = new Holder();
            Inventory inv = Bukkit.createInventory(h, 27, Txt.legacy("§8Settings"));
            h.inventory = inv;
            for (int i = 0; i < 27; i++) inv.setItem(i, icon("GRAY_STAINED_GLASS_PANE", "§7 ", List.of()));
            inv.setItem(11, icon("ZOMBIE_HEAD", "§bNatural mob spawning: " + state(!p.mobsDisabled()),
                    List.of("§7Toggle natural spawns attributed to you.",
                            "§7Other players may still spawn mobs nearby.", "§eClick to toggle")));
            inv.setItem(13, icon("PHANTOM_MEMBRANE", "§bPhantom spawning: " + state(!p.phantomsDisabled() && !p.mobsDisabled()),
                    List.of("§7Your phantom preference: " + state(!p.phantomsDisabled()),
                            "§7Disabling all mobs also stops phantoms.", "§eClick to toggle")));
            inv.setItem(15, icon("ENDER_EYE", "§bNight vision: " + state(p.nightVision()),
                    List.of("§7Permanent night vision while enabled.", "§eClick to toggle")));
            String confirm = switch (p.auctionConfirmation()) {
                case ON -> "§aON";
                case OFF -> "§cOFF";
                case PERCENT -> "§e" + p.auctionPercent() + "% of balance";
            };
            inv.setItem(22, icon("GOLD_INGOT", "§bAuction confirmation: " + confirm,
                    List.of("§7ON asks before every purchase.", "§7OFF buys immediately.",
                            "§7% asks when price reaches that share of your balance.",
                            "§eClick to cycle; right-click to set %.")));
            player.openInventory(inv);
        });
    }
    private static String state(boolean on) { return on ? "§aON" : "§cOFF"; }
    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent e) {
        if (e.isCancelled() || !(e.getInventory().getHolder() instanceof Holder h)) return;
        e.setCancelled(true);
        if (!(e.getWhoClicked() instanceof Player player) || e.getClickedInventory() == null
                || e.getClickedInventory().getHolder() != h) return;
        if (!player.hasPermission("veltryx.settings")) { messages.send(player, "general.no-permission"); return; }
        PreferencesStore.Preferences p = store.get(player.getUniqueId());
        String setting;
        String enabled;
        switch (e.getSlot()) {
            case 11 -> { p = p.toggleMobs(); setting = "Natural mob spawning"; enabled = p.mobsDisabled() ? "OFF" : "ON"; }
            case 13 -> {
                p = p.togglePhantoms(); setting = "Phantom spawning";
                enabled = p.phantomsDisabled() ? "OFF" : p.mobsDisabled() ? "ON (when natural mob spawning is enabled)" : "ON";
            }
            case 15 -> { p = p.toggleNightVision(); setting = "Night vision"; enabled = p.nightVision() ? "ON" : "OFF"; }
            case 22 -> {
                if (e.isRightClick() || p.auctionConfirmation() == PreferencesStore.ConfirmationMode.OFF) {
                    askPercent(player); return;
                }
                var next = p.auctionConfirmation() == PreferencesStore.ConfirmationMode.ON
                        ? PreferencesStore.ConfirmationMode.OFF : PreferencesStore.ConfirmationMode.ON;
                p = p.withAuction(next, p.auctionPercent()); setting = "Auction confirmation"; enabled = next.name();
            }
            default -> { return; }
        }
        store.set(player.getUniqueId(), p);
        settings.updateNightVision(player);
        messages.send(player, "settings.updated", Map.of("setting", setting, "state", enabled));
        open(player);
    }
    private void askPercent(Player player) {
        if (sign == null) return;
        sign.ask(player, "Enter % (1-100)", input -> {
            if (!player.hasPermission("veltryx.settings")) { messages.send(player, "general.no-permission"); return; }
            try {
                int value = Integer.parseInt(input.trim().replace("%", ""));
                if (value < 1 || value > 100) throw new NumberFormatException();
                PreferencesStore.Preferences current = store.get(player.getUniqueId());
                store.set(player.getUniqueId(), current.withAuction(PreferencesStore.ConfirmationMode.PERCENT, value));
                messages.send(player, "settings.updated", Map.of("setting", "Auction confirmation", "state", value + "%"));
            } catch (NumberFormatException ex) { messages.send(player, "settings.invalid-percent"); }
            open(player);
        }, () -> open(player));
    }
    @EventHandler public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Holder) e.setCancelled(true);
    }
    private static ItemStack icon(String material, String name, List<String> lore) {
        Material type = Material.matchMaterial(material);
        ItemStack stack = new ItemStack(type == null ? Material.PAPER : type);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) { meta.displayName(Txt.legacy(name)); meta.lore(Txt.legacy(lore)); stack.setItemMeta(meta); }
        return stack;
    }
}
