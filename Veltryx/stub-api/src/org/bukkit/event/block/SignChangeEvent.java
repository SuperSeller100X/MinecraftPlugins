package org.bukkit.event.block;

public class SignChangeEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public org.bukkit.entity.Player getPlayer() { return null; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
}
