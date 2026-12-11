package org.bukkit.entity;

import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;

/** Minimal Player with Paper's entity scheduler for the isolated Folia smoke test. */
public interface Player extends HumanEntity, OfflinePlayer, CommandSender {
    EntityScheduler getScheduler();
    java.util.Locale locale();
    void openBook(net.kyori.adventure.inventory.Book book);
    void showBossBar(BossBar bar);
    void hideBossBar(BossBar bar);
    Iterable<? extends BossBar> activeBossBars();
}
