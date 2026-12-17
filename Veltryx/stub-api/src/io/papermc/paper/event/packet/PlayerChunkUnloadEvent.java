package io.papermc.paper.event.packet;

import org.bukkit.Chunk;
import org.bukkit.entity.Player;
import org.bukkit.event.world.ChunkEvent;

/** Compile stub. Fired when a player's client receives a chunk unload. */
public class PlayerChunkUnloadEvent extends ChunkEvent {
    private final Player player;
    public PlayerChunkUnloadEvent(Chunk chunk, Player player) { super(chunk); this.player = player; }
    public Player getPlayer() { return player; }
}
