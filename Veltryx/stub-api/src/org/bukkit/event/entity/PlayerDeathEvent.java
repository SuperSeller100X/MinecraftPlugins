package org.bukkit.event.entity;

import org.bukkit.event.Event;

public class PlayerDeathEvent extends Event implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public org.bukkit.entity.Player getEntity() { return null; }
    public org.bukkit.damage.DamageSource getDamageSource() { return () -> null; }
    public boolean getKeepInventory() { return false; }
    public java.util.List<org.bukkit.inventory.ItemStack> getDrops() { return new java.util.ArrayList<>(); }
    public java.util.List<org.bukkit.inventory.ItemStack> getItemsToKeep() { return new java.util.ArrayList<>(); }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled=value; }
}
