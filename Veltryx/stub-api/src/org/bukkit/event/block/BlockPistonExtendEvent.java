package org.bukkit.event.block;

import java.util.List;
import org.bukkit.block.Block;

/** Compile-only piston event. */
public class BlockPistonExtendEvent extends BlockPistonEvent {
    public List<Block> getBlocks() { return List.of(); }
}
