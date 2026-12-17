package org.bukkit.event.vehicle;

public class VehicleEnterEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public org.bukkit.entity.Entity getEntered() { return null; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
}
