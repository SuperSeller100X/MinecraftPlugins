package org.bukkit.craftbukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
public class CraftChunk implements Chunk {
    final World world;final LevelChunk handle;
    public CraftChunk(World world,LevelChunk handle){this.world=world;this.handle=handle;}
    public LevelChunk getHandle(ChunkStatus status){return handle;}
    public int getX(){return handle.pos.x();}public int getZ(){return handle.pos.z();}public World getWorld(){return world;}
}
