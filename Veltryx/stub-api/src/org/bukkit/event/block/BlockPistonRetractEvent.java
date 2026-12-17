package org.bukkit.event.block;

import java.util.List;
import org.bukkit.block.Block;

/** Compile-only piston event. */
public class BlockPistonRetractEvent extends BlockPistonEvent {
    public List<Block> getBlocks() { return List.of(); }
}
