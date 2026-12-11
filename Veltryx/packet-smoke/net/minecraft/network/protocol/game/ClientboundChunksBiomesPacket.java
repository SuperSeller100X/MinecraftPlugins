package net.minecraft.network.protocol.game;
import java.util.List;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
public record ClientboundChunksBiomesPacket(List<ChunkBiomeData> chunkBiomeData) implements Packet {
    public record ChunkBiomeData(ChunkPos pos,byte[] buffer) {
        public ChunkBiomeData(LevelChunk chunk){this(chunk.pos,chunk.biomes.clone());}
    }
}
