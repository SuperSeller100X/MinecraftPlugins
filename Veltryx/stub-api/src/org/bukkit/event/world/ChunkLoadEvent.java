package org.bukkit.event.world;

import org.bukkit.Chunk;

/** Compile stub. */
public class ChunkLoadEvent extends ChunkEvent {
    private final boolean newChunk;
    public ChunkLoadEvent(Chunk chunk, boolean newChunk) { super(chunk); this.newChunk = newChunk; }
    public boolean isNewChunk() { return newChunk; }
}
