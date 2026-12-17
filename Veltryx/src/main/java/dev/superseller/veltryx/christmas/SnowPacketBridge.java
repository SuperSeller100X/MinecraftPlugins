package dev.superseller.veltryx.christmas;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.entity.Player;

/** Version-gated, client-only biome packets. Capture a chunk on its region thread. */
final class SnowPacketBridge implements SnowViewService.PacketAdapter {
    private static Class<?> nms(String name) throws ClassNotFoundException { return Class.forName("net.minecraft." + name); }
    static boolean supported() {
        String version = Bukkit.getMinecraftVersion();
        if (!(version.equals("26.3") || version.startsWith("26.3."))) return false;
        try {
            Class<?> data = nms("network.protocol.game.ClientboundChunksBiomesPacket$ChunkBiomeData");
            data.getConstructor(nms("world.level.chunk.LevelChunk"));
            data.getConstructor(nms("world.level.ChunkPos"), byte[].class);
            data.getMethod("buffer"); data.getMethod("pos");
            nms("network.protocol.game.ClientboundChunksBiomesPacket").getConstructor(List.class);
            return true;
        } catch (ReflectiveOperationException | LinkageError ex) { return false; }
    }
    private record RegistryInfo(int count, int bits, int snow, int desert) { }
    private final Constructor<?> dataFromChunk, dataFromBytes, packet;
    private final Method chunkHandle, dataBuffer, dataPos, send;
    private final Object fullStatus;
    private final ConcurrentMap<UUID, RegistryInfo> registries = new ConcurrentHashMap<>();

    SnowPacketBridge() throws ReflectiveOperationException {
        Class<?> status = nms("world.level.chunk.status.ChunkStatus");
        Class<?> data = nms("network.protocol.game.ClientboundChunksBiomesPacket$ChunkBiomeData");
        fullStatus = status.getField("FULL").get(null);
        chunkHandle = Class.forName("org.bukkit.craftbukkit.CraftChunk").getMethod("getHandle", status);
        dataFromChunk = data.getConstructor(nms("world.level.chunk.LevelChunk"));
        dataFromBytes = data.getConstructor(nms("world.level.ChunkPos"), byte[].class);
        dataBuffer = data.getMethod("buffer"); dataPos = data.getMethod("pos");
        packet = nms("network.protocol.game.ClientboundChunksBiomesPacket").getConstructor(List.class);
        send = nms("server.network.ServerCommonPacketListenerImpl").getMethod("send", nms("network.protocol.Packet"));
    }
    private RegistryInfo registry(World world) throws ReflectiveOperationException {
        RegistryInfo info = registries.get(world.getUID());
        if (info != null) return info;
        Object level = world.getClass().getMethod("getHandle").invoke(world);
        Object access = nms("world.level.Level").getMethod("registryAccess").invoke(level);
        Object key = nms("core.registries.Registries").getField("BIOME").get(null);
        Object registry = nms("core.RegistryAccess").getMethod("lookupOrThrow", nms("resources.ResourceKey")).invoke(access, key);
        Method size = nms("core.IdMap").getMethod("size"), id = nms("core.IdMap").getMethod("getId", Object.class);
        Method name = nms("core.Registry").getMethod("getKey", Object.class);
        int count = (int) size.invoke(registry), snow = -1, desert = -1;
        for (Object biome : (Iterable<?>) registry) {
            Object biomeName = name.invoke(registry, biome);
            if (biomeName == null) continue;
            if ("minecraft:snowy_plains".equals(biomeName.toString())) snow = (int) id.invoke(registry, biome);
            if ("minecraft:desert".equals(biomeName.toString())) desert = (int) id.invoke(registry, biome);
        }
        if (count <= 0 || snow < 0 || desert < 0) throw new IllegalStateException("Snow/desert biomes are missing from the registry");
        info = new RegistryInfo(count, Math.max(4, 32 - Integer.numberOfLeadingZeros(count - 1)), snow, desert);
        RegistryInfo prior = registries.putIfAbsent(world.getUID(), info);
        return prior == null ? info : prior;
    }
    @Override public Object capture(World world, Chunk chunk, boolean snowy) throws ReflectiveOperationException {
        Object data = dataFromChunk.newInstance(chunkHandle.invoke(chunk, fullStatus));
        if (snowy) {
            RegistryInfo info = registry(world);
            byte[] original = (byte[]) dataBuffer.invoke(data);
            byte[] replacement = SnowBiomeCodec.overlay(original, info.bits(), info.count(), info.snow(), info.desert());
            data = dataFromBytes.newInstance(dataPos.invoke(data), replacement);
        }
        return packet.newInstance(List.of(data));
    }
    @Override public void send(Player player, Object message) throws ReflectiveOperationException {
        sink(player).send(message);
    }
    @Override public SnowViewService.PacketSink sink(Player player) throws ReflectiveOperationException {
        // Resolve the current connection on the player's region. NMS Connection
        // queues packet writes onto Netty's event loop, so an immutable cached
        // biome packet can also be sent during disable without reading a world
        // or a player from the global thread.
        Object handle = player.getClass().getMethod("getHandle").invoke(player);
        Object connection = handle.getClass().getField("connection").get(handle);
        if (connection == null) throw new IllegalStateException("Player has no packet connection");
        return message -> send.invoke(connection, message);
    }
}
