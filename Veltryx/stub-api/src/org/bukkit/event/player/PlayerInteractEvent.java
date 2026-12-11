package org.bukkit.event.player;

import org.bukkit.block.Block;
import org.bukkit.event.Cancellable;
import org.bukkit.event.block.Action;
import org.bukkit.inventory.EquipmentSlot;

public class PlayerInteractEvent extends PlayerEvent implements Cancellable {
    private boolean cancelled;
    public Block getClickedBlock() { return null; }
    public Action getAction() { return null; }
    public EquipmentSlot getHand() { return null; }
    public org.bukkit.inventory.ItemStack getItem() { return null; }
    public Result useItemInHand() { return cancelled ? Result.DENY : Result.DEFAULT; }
    public Result useInteractedBlock() { return cancelled || getClickedBlock() == null ? Result.DENY : Result.ALLOW; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public boolean isCancelled() { return useInteractedBlock() == Result.DENY; }
}
