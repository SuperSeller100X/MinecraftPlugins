package org.bukkit.event.block;
import org.bukkit.block.Block;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
/** Compile-only block burn event. */
public class BlockBurnEvent extends Event implements Cancellable {
    public Block getBlock() { return null; }
    public void setCancelled(boolean value) { }
    public boolean isCancelled() { return false; }
}
