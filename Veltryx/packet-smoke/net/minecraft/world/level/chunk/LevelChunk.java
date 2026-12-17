package net.minecraft.world.level.chunk;
public class LevelChunk {
    public final net.minecraft.world.level.ChunkPos pos;
    public final byte[] biomes;
    public LevelChunk(int x,int z,byte[] biomes){pos=new net.minecraft.world.level.ChunkPos(x,z);this.biomes=biomes;}
}
