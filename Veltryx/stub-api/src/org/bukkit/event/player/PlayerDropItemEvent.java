package org.bukkit.event.player;

public class PlayerDropItemEvent extends PlayerEvent implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public org.bukkit.entity.Item getItemDrop() { return null; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
}
