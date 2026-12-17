package org.bukkit.event.inventory;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.Event;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
public class InventoryOpenEvent extends Event implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { this.cancelled = value; }
    public HumanEntity getPlayer() { return null; }
    public Inventory getInventory() { return null; }
    public InventoryView getView() { return null; }
}
