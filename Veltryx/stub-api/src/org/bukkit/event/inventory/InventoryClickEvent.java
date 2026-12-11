package org.bukkit.event.inventory;

import org.bukkit.entity.Entity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

public class InventoryClickEvent extends Event implements Cancellable {
    private boolean cancelled;
    public Inventory getInventory() { return null; }
    public Inventory getClickedInventory() { return null; }
    public ItemStack getCurrentItem() { return null; }
    public ItemStack getCursor() { return null; }
    public InventoryAction getAction() { return InventoryAction.NOTHING; }
    public ClickType getClick() { return ClickType.LEFT; }
    public boolean isRightClick() { return false; }
    public boolean isShiftClick() { return false; }
    public int getSlot() { return 0; }
    public int getRawSlot() { return 0; }
    public int getHotbarButton() { return -1; }
    public org.bukkit.inventory.InventoryView getView() { return null; }
    public org.bukkit.entity.HumanEntity getWhoClicked() { return null; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public boolean isCancelled() { return cancelled; }
}
