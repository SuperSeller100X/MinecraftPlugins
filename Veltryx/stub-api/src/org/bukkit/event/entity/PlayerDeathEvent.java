package org.bukkit.event.entity;

import org.bukkit.event.Event;

public class PlayerDeathEvent extends Event implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public org.bukkit.entity.Player getEntity() { return null; }
    public org.bukkit.damage.DamageSource getDamageSource() { return () -> null; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled=value; }
}
