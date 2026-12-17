package org.bukkit.event.entity;
import org.bukkit.block.Block;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
/** Compile-only entity block-change event. */
public class EntityChangeBlockEvent extends Event implements Cancellable {
    public Block getBlock() { return null; }
    public void setCancelled(boolean value) { }
    public boolean isCancelled() { return false; }
}
