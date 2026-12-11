package org.bukkit.event.player;

public class PlayerInteractEntityEvent extends PlayerEvent implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public org.bukkit.inventory.EquipmentSlot getHand() { return org.bukkit.inventory.EquipmentSlot.HAND; }
    public org.bukkit.entity.Entity getRightClicked() { return null; }
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
}
