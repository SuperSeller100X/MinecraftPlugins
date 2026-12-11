package org.bukkit.event.entity;
public class ProjectileLaunchEvent extends EntityEvent implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    @Override public org.bukkit.entity.Projectile getEntity() { return null; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
}
