package org.bukkit;

import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;

/** Isolated Folia-scheduler double, loaded only by FoliaCountdownTest. */
public final class Bukkit {
    private Bukkit() { }
    public static GlobalRegionScheduler testGlobal;
    public static RegionScheduler testRegion;
    public static java.util.function.BiPredicate<Integer, Integer> testChunkOwnership;
    public static BukkitScheduler testFallback;
    public static Collection<? extends Player> testPlayers = List.of();
    public static java.util.function.BiFunction<org.bukkit.inventory.InventoryHolder, Integer, org.bukkit.inventory.Inventory> testInventoryFactory;
    public static org.bukkit.inventory.Inventory createInventory(org.bukkit.inventory.InventoryHolder holder, int size, net.kyori.adventure.text.Component title) {
        return testInventoryFactory == null ? null : testInventoryFactory.apply(holder, size);
    }
    public static List<World> testWorlds = List.of();
    public static Predicate<Entity> testOwnership;
    public static GlobalRegionScheduler getGlobalRegionScheduler() { return testGlobal; }
    public static RegionScheduler getRegionScheduler() { return testRegion; }
    public static boolean isOwnedByCurrentRegion(World world, int chunkX, int chunkZ) {
        return testChunkOwnership == null || testChunkOwnership.test(chunkX, chunkZ);
    }
    public static BukkitScheduler getScheduler() { return testFallback; }
    public static Collection<? extends Player> getOnlinePlayers() { return testPlayers; }
    public static List<World> getWorlds() { return testWorlds; }
    public static Player getPlayerExact(String name) {
        for (Player player : testPlayers) if (player.getName().equals(name)) return player;
        return null;
    }
    public static Player getPlayer(java.util.UUID id) {
        for (Player player : testPlayers) if (player.getUniqueId().equals(id)) return player;
        return null;
    }
    public static org.bukkit.command.ConsoleCommandSender testConsole;
    public static java.util.function.BiPredicate<org.bukkit.command.CommandSender, String> testCommand;
    public static org.bukkit.command.ConsoleCommandSender getConsoleSender() { return testConsole; }
    public static boolean dispatchCommand(org.bukkit.command.CommandSender sender, String command) {
        return testCommand != null && testCommand.test(sender, command);
    }
    @Deprecated public static OfflinePlayer getOfflinePlayer(String name) { return null; }
    public static boolean isOwnedByCurrentRegion(Entity entity) { return testOwnership == null || testOwnership.test(entity); }
}
