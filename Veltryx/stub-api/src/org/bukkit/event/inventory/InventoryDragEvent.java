package org.bukkit.event.inventory;
import java.util.Set;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.Event;
import org.bukkit.inventory.InventoryView;
public class InventoryDragEvent extends Event implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public HumanEntity getWhoClicked() { return null; }
    public InventoryView getView() { return null; }
    public Set<Integer> getRawSlots() { return Set.of(); }
    public org.bukkit.inventory.ItemStack getOldCursor() { return null; }
    public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    public boolean isCancelled() { return cancelled; }
}
