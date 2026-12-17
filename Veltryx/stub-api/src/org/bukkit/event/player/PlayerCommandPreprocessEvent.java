package org.bukkit.event.player;
public class PlayerCommandPreprocessEvent extends PlayerEvent implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public String getMessage() { return ""; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { this.cancelled = value; }
}
