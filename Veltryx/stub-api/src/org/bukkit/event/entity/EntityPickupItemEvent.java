package org.bukkit.event.entity;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.event.Event;
public class EntityPickupItemEvent extends Event implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public Entity getEntity() { return null; }
    public Item getItem() { return null; }
    public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    public boolean isCancelled() { return cancelled; }
}
