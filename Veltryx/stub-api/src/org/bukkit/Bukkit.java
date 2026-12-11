package org.bukkit;

import java.util.Collection;
import java.util.UUID;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.scheduler.BukkitScheduler;
import net.kyori.adventure.text.Component;

public final class Bukkit {
    private Bukkit() {}
    // Hooks used exclusively by the offline GUI tests; these stubs are never packaged.
    public static org.bukkit.scheduler.BukkitScheduler testScheduler;
    public static java.util.function.BiFunction<InventoryHolder, Integer, Inventory> testInventoryFactory;
    public static java.util.Collection<? extends Player> testOnlinePlayers = java.util.List.of();
    public static java.util.List<World> testWorlds = java.util.List.of();
    public static java.util.function.Function<String, OfflinePlayer> testOfflinePlayerLookup;
    public static java.util.function.Function<World, org.bukkit.map.MapView> testMapFactory;
    public static java.util.function.Function<NamespacedKey, org.bukkit.loot.LootTable> testLootFactory;
    public static org.bukkit.loot.LootTable getLootTable(NamespacedKey key) { return testLootFactory == null ? null : testLootFactory.apply(key); }
    public static org.bukkit.map.MapView createMap(World world) { return testMapFactory == null ? null : testMapFactory.apply(world); }
    public static java.util.function.BiPredicate<Integer, Integer> testRegionOwnership;
    public static boolean isOwnedByCurrentRegion(World world, int chunkX, int chunkZ) {
        return testRegionOwnership == null || testRegionOwnership.test(chunkX, chunkZ);
    }
    public static java.util.function.Predicate<org.bukkit.entity.Entity> testEntityOwnership;
    public static boolean isOwnedByCurrentRegion(org.bukkit.entity.Entity entity) {
        return testEntityOwnership == null || testEntityOwnership.test(entity);
    }
    public static Server getServer() { return null; }
    public static String getMinecraftVersion() { return "26.3"; }
    public static Collection<? extends Player> getOnlinePlayers() { return testOnlinePlayers; }
    public static java.util.List<World> getWorlds() { return testWorlds; }
    public static org.bukkit.scoreboard.ScoreboardManager testScoreboardManager;
    public static org.bukkit.scoreboard.ScoreboardManager getScoreboardManager() { return testScoreboardManager; }
    public static java.util.function.Function<String, World> testWorldLookup;
    public static java.util.function.Function<UUID, World> testWorldUuidLookup;
    public static World getWorld(String name) { return testWorldLookup == null ? null : testWorldLookup.apply(name); }
    public static World getWorld(UUID id) { return testWorldUuidLookup == null ? null : testWorldUuidLookup.apply(id); }
    public static Player getPlayerExact(String name) { for (Player p : testOnlinePlayers) if (p.getName().equals(name)) return p; return null; }
    public static Player getPlayer(UUID id) { for (Player p : testOnlinePlayers) if (p.getUniqueId().equals(id)) return p; return null; }
    @Deprecated public static OfflinePlayer getOfflinePlayer(String name) { return testOfflinePlayerLookup == null ? null : testOfflinePlayerLookup.apply(name); }
    public static OfflinePlayer getOfflinePlayer(java.util.UUID id) { return null; }
    public static ConsoleCommandSender testConsoleSender;
    public static java.util.function.BiPredicate<org.bukkit.command.CommandSender, String> testCommandDispatcher;
    public static ConsoleCommandSender getConsoleSender() { return testConsoleSender; }
    public static boolean dispatchCommand(org.bukkit.command.CommandSender sender, String command) {
        return testCommandDispatcher != null && testCommandDispatcher.test(sender, command);
    }
    public static BukkitScheduler getScheduler() { return testScheduler; }
    public static double[] getTPS() { return null; }
    public static Inventory createInventory(InventoryHolder owner, int size, Component title) { return testInventoryFactory == null ? null : testInventoryFactory.apply(owner, size); }
}
