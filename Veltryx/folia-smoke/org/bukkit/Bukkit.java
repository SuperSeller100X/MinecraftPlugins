package org.bukkit;

import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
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
    public static BukkitScheduler testFallback;
    public static Collection<? extends Player> testPlayers = List.of();
    public static Predicate<Entity> testOwnership;
    public static GlobalRegionScheduler getGlobalRegionScheduler() { return testGlobal; }
    public static BukkitScheduler getScheduler() { return testFallback; }
    public static Collection<? extends Player> getOnlinePlayers() { return testPlayers; }
    public static Player getPlayerExact(String name) {
        for (Player player : testPlayers) if (player.getName().equals(name)) return player;
        return null;
    }
    @Deprecated public static OfflinePlayer getOfflinePlayer(String name) { return null; }
    public static boolean isOwnedByCurrentRegion(Entity entity) { return testOwnership.test(entity); }
}
