package dev.superseller.veltryx.christmas;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.Txt;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

/** A 24-door calendar; every click rechecks today's real date and ownership. */
public final class AdventCommand implements CommandExecutor, Listener {
    private static final class Holder implements InventoryHolder {
        final UUID owner; final int year; Inventory inventory;
        Holder(UUID owner, int year) { this.owner = owner; this.year = year; }
        public Inventory getInventory() { return inventory; }
    }
    private final ChristmasClock clock;
    private final AdventService advent;
    private final Messages messages;
    private final CandyCaneService candy;
    public AdventCommand(ChristmasClock clock, AdventService advent, Messages messages) {
        this(clock, advent, messages, null);
    }
    public AdventCommand(ChristmasClock clock, AdventService advent, Messages messages, CandyCaneService candy) {
        this.clock = clock; this.advent = advent; this.messages = messages; this.candy = candy;
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { messages.send(sender, "general.players-only"); return true; }
        if (!player.hasPermission("veltryx.adventcalendar")) { messages.send(player, "general.no-permission"); return true; }
        // Pending physical rewards can be picked up year-round after making inventory space.
        boolean hadPending = candy != null && candy.pending(player.getUniqueId()) > 0;
        if (hadPending) candy.deliver(player);
        if (!clock.adventOpen()) {
            if (!hadPending) messages.send(player, "advent.not-christmas");
            return true;
        }
        Holder holder = new Holder(player.getUniqueId(), clock.today().getYear());
        holder.inventory = Bukkit.createInventory(holder, 27, Txt.legacy("§4§lAdvent §f§lCalendar"));
        render(holder); player.openInventory(holder.inventory); return true;
    }
    private void render(Holder holder) {
        for (int day = 1; day <= 24; day++) {
            AdventService.Status status = advent.status(holder.owner, day);
            String color = switch (status) {
                case AVAILABLE -> "LIME_STAINED_GLASS_PANE";
                case CLAIMED -> "GRAY_STAINED_GLASS_PANE";
                default -> "RED_STAINED_GLASS_PANE";
            };
            String reward = day == 24 ? "§cChristmas §fHat collectible" : "§d" + AdventService.shardReward(day) + " shards";
            String instruction = switch (status) {
                case AVAILABLE -> "§aClick to claim";
                case CLAIMED -> "§7Already claimed";
                case FUTURE -> "§7Not available yet";
                case EXPIRED -> "§7This door has expired";
                case PLAYTIME_REQUIRED -> "§ePlay 15 minutes today to catch up";
                default -> "§cUnavailable";
            };
            List<String> lore = AdventService.candyReward(day)
                    ? List.of(reward, "§c+ 1 Candy Cane", instruction) : List.of(reward, instruction);
            holder.inventory.setItem(day - 1, icon(color, day, "§cDay §f" + day, lore));
        }
        for (int i = 24; i < 27; i++) holder.inventory.setItem(i, icon("GRAY_STAINED_GLASS_PANE", 1, "§7 ", List.of()));
    }
    private static ItemStack icon(String name, int amount, String title, List<String> lore) {
        Material type = Material.matchMaterial(name);
        ItemStack item = new ItemStack(type == null ? Material.PAPER : type, amount);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) { meta.displayName(Txt.legacy(title)); meta.lore(Txt.legacy(lore)); item.setItemMeta(meta); }
        return item;
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Holder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || !holder.owner.equals(player.getUniqueId())) return;
        if (!clock.adventOpen() || holder.year != clock.today().getYear()) {
            messages.send(player, "advent.not-christmas");
            dev.superseller.veltryx.util.PlatformScheduler.runForPlayer(player, player::closeInventory); return;
        }
        int day = event.getRawSlot() + 1;
        if (day < 1 || day > 24) return;
        AdventService.Status result = advent.claim(holder.owner, day);
        switch (result) {
            case AVAILABLE -> {
                if (day == 24) messages.send(player, "advent.hat");
                else messages.send(player, "advent.shards", Map.of("amount", Long.toString(AdventService.shardReward(day))));
                if (candy != null && AdventService.candyReward(day)) candy.deliver(player);
            }
            case CLAIMED -> messages.send(player, "advent.claimed");
            case FUTURE -> messages.send(player, "advent.future");
            case EXPIRED -> messages.send(player, "advent.expired");
            case PLAYTIME_REQUIRED -> {
                long remaining = Math.max(0L, ChristmasProgress.REQUIRED_MILLIS - advent.catchupMillis(holder.owner));
                messages.send(player, "advent.playtime", Map.of("seconds", Long.toString((remaining + 999) / 1000)));
            }
            case CLOSED -> messages.send(player, "advent.not-christmas");
            case UNAVAILABLE -> messages.send(player, "advent.unavailable");
        }
        render(holder);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onDrag(InventoryDragEvent event) {
        if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true);
    }
}
