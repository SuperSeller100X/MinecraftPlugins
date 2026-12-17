package org.bukkit.event.block;

import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;

/** Compile-only piston event base. */
public class BlockPistonEvent extends Event implements Cancellable {
    private boolean cancelled;
    public Block getBlock() { return null; }
    public BlockFace getDirection() { return BlockFace.SELF; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
    @Override public boolean isCancelled() { return cancelled; }
}
