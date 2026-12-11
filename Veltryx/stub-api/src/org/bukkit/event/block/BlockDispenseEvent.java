package org.bukkit.event.block;
public class BlockDispenseEvent extends org.bukkit.event.Event implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    public org.bukkit.inventory.ItemStack getItem() { return null; }
    public void setCancelled(boolean value) { cancelled = value; }
    public boolean isCancelled() { return cancelled; }
}
