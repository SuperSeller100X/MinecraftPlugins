package org.bukkit.entity;

import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.Plugin;

public interface Player extends HumanEntity, OfflinePlayer, org.bukkit.command.CommandSender {
    int getPing();
    default java.util.Set<Long> getSentChunkKeys() { return java.util.Set.of(); }
    default boolean isChunkSent(long key) { return getSentChunkKeys().contains(key); }
    default org.bukkit.WeatherType getPlayerWeather() { return null; }
    default void setPlayerWeather(org.bukkit.WeatherType type) {}
    default void resetPlayerWeather() {}
    GameMode getGameMode();
    boolean isFlying();
    org.bukkit.inventory.PlayerInventory getInventory();
    boolean isSwimming();
    Location getEyeLocation();
    void kick(Component reason);
    void sendActionBar(Component message);
    default java.util.Locale locale() { return java.util.Locale.ENGLISH; }
    default Component playerListName() { return Component.text(getName()); }
    default void openBook(net.kyori.adventure.inventory.Book book) {}
    default void showBossBar(net.kyori.adventure.bossbar.BossBar bar) {}
    default void hideBossBar(net.kyori.adventure.bossbar.BossBar bar) {}
    default Iterable<? extends net.kyori.adventure.bossbar.BossBar> activeBossBars() { return java.util.List.of(); }
    void setScoreboard(org.bukkit.scoreboard.Scoreboard scoreboard);
    org.bukkit.scoreboard.Scoreboard getScoreboard();
    void hideEntity(org.bukkit.plugin.Plugin plugin, Entity entity);
    void showEntity(org.bukkit.plugin.Plugin plugin, Entity entity);
    boolean canSee(Entity entity);
    default void startRiptideAttack(int duration, float damage, org.bukkit.inventory.ItemStack item) {}
    default void playSound(Location location, String sound, float volume, float pitch) {}
    default void openVirtualSign(io.papermc.paper.math.Position pos, org.bukkit.block.sign.Side side) {}
    default void sendSignChange(Location location, String[] lines) {}
    default void updateInventory() {}
    default boolean isSprinting() { return false; }
    void closeInventory();
    org.bukkit.inventory.InventoryView openInventory(Inventory inventory);
    CompletableFuture<Boolean> teleportAsync(Location location);
    void sendBlockChange(Location location, org.bukkit.block.data.BlockData block);
    default void sendBlockUpdate(Location location, org.bukkit.block.TileState state) {}
    void hidePlayer(Plugin plugin, Player player);
    void showPlayer(Plugin plugin, Player player);
}
