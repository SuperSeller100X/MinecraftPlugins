package org.bukkit.event.player;

public class PlayerInteractEntityEvent extends PlayerEvent implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
}
