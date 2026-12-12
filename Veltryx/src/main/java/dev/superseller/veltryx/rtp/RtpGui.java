package dev.superseller.veltryx.rtp;

import java.util.ArrayList;
import java.util.List;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;

/**
 * The {@code /rtp} GUI: pick the Overworld surface, caves, Nether or End.
 * The search finds a suitable block before the teleport countdown.
 */
public final class RtpGui implements Listener {

    private static final int OVERWORLD_SLOT = 11;
    private static final int NETHER_SLOT = 13;
    private static final int END_SLOT = 15;
    private static final int CAVES_SLOT = 20;

    /** Marks the world picker. */
    public static final class Holder implements InventoryHolder {
        private Inventory inventory;

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    private final RtpService service;

    public RtpGui(RtpService service) {
        this.service = service;
    }

    /** Opens the world picker (Folia-safe). */
    public void open(Player player) {
        PlatformScheduler.runForPlayer(player, () -> {
            Holder holder = new Holder();
            Inventory inventory = Bukkit.createInventory(holder, 27, Txt.legacy("§8§lRandom teleport"));
            holder.inventory = inventory;

            inventory.setItem(OVERWORLD_SLOT, item("GRASS_BLOCK", "§aOverworld", List.of(
                    "§7Radius: up to 10 million blocks",
                    "§7Finds a safe block on the surface",
                    "",
                    "§eClick to teleport")));
            inventory.setItem(NETHER_SLOT, item("NETHERRACK", "§cNether", List.of(
                    "§7Radius: 1.25 million blocks (nether scale)",
                    "§7Searches below the bedrock roof",
                    "",
                    "§eClick to teleport")));
            inventory.setItem(END_SLOT, item("END_STONE", "§dEnd", List.of(
                    "§7Radius: up to 10 million blocks",
                    "§7Outer islands — never in the void",
                    "",
                    "§eClick to teleport")));
            inventory.setItem(CAVES_SLOT, item("DEEPSLATE", "§bCaves", List.of(
                    "§7Underground in the Overworld",
                    "§7Finds a safe spot beneath natural rock",
                    "§7Watch out for darkness and mobs!",
                    "",
                    "§eClick to teleport")));
            inventory.setItem(22, item("CLOCK", "§7Teleporting takes 3 seconds", List.of(
                    "§7A safe spot is searched first, then a",
                    "§7short countdown, then you teleport.")));
            player.openInventory(inventory);
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onClick(InventoryClickEvent event) {
        if (event.isCancelled()) return;
        if (!(event.getInventory().getHolder() instanceof Holder holder)) {
            return;
        }
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        if (event.getClickedInventory() == null || event.getClickedInventory().getHolder() != holder) {
            return;
        }
        switch (event.getSlot()) {
            case OVERWORLD_SLOT -> {
                player.closeInventory();
                service.start(player, "overworld");
            }
            case NETHER_SLOT -> {
                player.closeInventory();
                service.start(player, "nether");
            }
            case END_SLOT -> {
                player.closeInventory();
                service.start(player, "end");
            }
            case CAVES_SLOT -> {
                player.closeInventory();
                service.start(player, "caves");
            }
            default -> { }
        }
    }

    private static ItemStack item(String materialName, String name, List<String> lore) {
        Material material = Material.matchMaterial(materialName);
        ItemStack item = new ItemStack(material == null ? Material.PAPER : material, 1);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(Txt.legacy(name));
            List<net.kyori.adventure.text.Component> lines = new ArrayList<>();
            for (String line : lore) {
                lines.add(Txt.legacy(line));
            }
            meta.lore(lines);
            item.setItemMeta(meta);
        }
        return item;
    }
}
