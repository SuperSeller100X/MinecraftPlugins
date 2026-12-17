package org.bukkit.entity;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

/** Minimal Player with Paper's entity scheduler for the isolated Folia smoke test. */
public interface Player extends HumanEntity, OfflinePlayer, CommandSender {
    EntityScheduler getScheduler();
    boolean isSprinting();
    java.util.Set<Long> getSentChunkKeys();
    boolean isChunkSent(long key);
    org.bukkit.WeatherType getPlayerWeather();
    void setPlayerWeather(org.bukkit.WeatherType type);
    void resetPlayerWeather();
    java.util.Locale locale();
    net.kyori.adventure.text.Component playerListName();
    java.util.concurrent.CompletableFuture<Boolean> teleportAsync(org.bukkit.Location location);
    void sendActionBar(net.kyori.adventure.text.Component message);
    void sendBlockChange(org.bukkit.Location location, org.bukkit.block.data.BlockData data);
    boolean canSee(org.bukkit.entity.Entity entity);
    void openBook(net.kyori.adventure.inventory.Book book);
    void showBossBar(BossBar bar);
    void hideBossBar(BossBar bar);
    Iterable<? extends BossBar> activeBossBars();
}
