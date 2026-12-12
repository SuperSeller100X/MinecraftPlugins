package dev.superseller.veltryx.christmas;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.IdMapper;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.Strategy;

/**
 * Optional integration against an unpacked real Paper 26.3 server and its
 * libraries. This exercises actual NMS palette and packet classes, but is not
 * a running server or Minecraft-client test. Nothing here is packaged.
 */
public final class RealSnowNmsTest {
    private static int passed;
    public static void main(String[] args) throws Exception {
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        new SnowPacketBridge(); // resolves CraftChunk, packet and connection methods
        check("packet and bridge load from real Paper", ClientboundChunksBiomesPacket.class
                .getProtectionDomain().getCodeSource().getLocation().toString().contains("paper-26.3.jar"));
        Class.forName("net.minecraft.core.RegistryAccess").getMethod("lookupOrThrow", Class.forName("net.minecraft.resources.ResourceKey"));
        Class.forName("net.minecraft.core.Registry").getMethod("getKey", Object.class);
        Class.forName("net.minecraft.world.level.Level").getMethod("registryAccess");
        passed += 3;

        int count = 96, snow = 2, desert = 1, globalBits = 7;
        Object[] ids = new Object[count]; IdMapper<Object> registry = new IdMapper<>();
        for (int i = 0; i < count; i++) { ids[i] = new Object(); registry.add(ids[i]); }
        Strategy<Object> strategy = Strategy.createForBiomes(registry);
        int[] unique = {1, 2, 3, 4, 5, 8, 9, 17, 32, 64};
        int[][] expected = new int[unique.length][64];
        FriendlyByteBuf encoded = new FriendlyByteBuf(Unpooled.buffer());
        boolean[] seenWidths = new boolean[8];
        for (int section = 0; section < unique.length; section++) {
            PalettedContainer<Object> container = new PalettedContainer<>(ids[0], strategy);
            for (int y = 0, i = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++, i++) {
                int id = (i * 7 + section) % unique[section];
                container.set(x, y, z, ids[id]);
                expected[section][i] = id == desert ? desert : snow;
            }
            int before = encoded.writerIndex(); container.write(encoded);
            int width = encoded.getUnsignedByte(before); if (width < seenWidths.length) seenWidths[width] = true;
        }
        check("actual NMS produced singleton, indirect and direct palettes",
                seenWidths[0] && seenWidths[1] && seenWidths[2] && seenWidths[3] && seenWidths[globalBits]);
        byte[] source = new byte[encoded.readableBytes()]; encoded.getBytes(encoded.readerIndex(), source);
        byte[] copy = source.clone(); byte[] overlay = SnowBiomeCodec.overlay(source, globalBits, count, snow, desert);
        check("codec leaves original real NMS bytes untouched", Arrays.equals(source, copy));
        FriendlyByteBuf decoded = new FriendlyByteBuf(Unpooled.wrappedBuffer(overlay));
        for (int section = 0; section < unique.length; section++) {
            PalettedContainer<Object> container = new PalettedContainer<>(ids[0], strategy);
            container.read(decoded);
            for (int y = 0, i = 0; y < 4; y++) for (int z = 0; z < 4; z++) for (int x = 0; x < 4; x++, i++)
                check("NMS decoded cell section=" + section + " index=" + i,
                        registry.getId(container.get(x, y, z)) == expected[section][i]);
        }
        check("NMS consumed all biome sections", !decoded.isReadable());
        var biome = new ClientboundChunksBiomesPacket.ChunkBiomeData(new ChunkPos(-7, 11), overlay);
        var packet = new ClientboundChunksBiomesPacket(List.of(biome));
        ByteBuf wire = Unpooled.buffer(); ClientboundChunksBiomesPacket.STREAM_CODEC.encode(wire, packet);
        var roundTrip = ClientboundChunksBiomesPacket.STREAM_CODEC.decode(wire).chunkBiomeData().get(0);
        check("real biome packet stream preserves coordinates", roundTrip.pos().x() == -7 && roundTrip.pos().z() == 11);
        check("real biome packet stream preserves overlay bytes", Arrays.equals(roundTrip.buffer(), overlay));
        net.minecraft.server.Bootstrap.STDOUT.println("Actual Paper 26.3 NMS biome and reflection integration: " + passed + " passed.");
    }
    private static void check(String message, boolean condition) {
        if (!condition) throw new AssertionError(message); passed++;
    }
}
