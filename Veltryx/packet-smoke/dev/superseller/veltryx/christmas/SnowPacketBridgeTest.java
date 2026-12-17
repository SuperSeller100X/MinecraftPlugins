package dev.superseller.veltryx.christmas;

import java.lang.reflect.Proxy;
import java.util.Arrays;
import java.util.UUID;
import net.minecraft.network.protocol.game.ClientboundChunksBiomesPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftChunk;
import org.bukkit.entity.Player;

/** Version-shaped reflection fixtures; not a running 26.3 server. */
public final class SnowPacketBridgeTest {
    public interface WorldHandle { Level getHandle(); }
    public interface PlayerHandle { ServerPlayer getHandle(); }
    private static int passed;
    public static void main(String[] args) throws Exception {
        check("26.3 biome packet structure detected",SnowPacketBridge.supported());
        UUID worldId=UUID.randomUUID();Level level=new Level();
        World world=(World)Proxy.newProxyInstance(World.class.getClassLoader(),new Class<?>[]{World.class,WorldHandle.class},(p,m,a)->switch(m.getName()){
            case "getHandle"->level;case "getUID"->worldId;case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];default->null;});
        byte[] original={0,0,0,1,0,3};LevelChunk levelChunk=new LevelChunk(4,-2,original);CraftChunk chunk=new CraftChunk(world,levelChunk);
        SnowPacketBridge bridge=new SnowPacketBridge();
        var snowy=(ClientboundChunksBiomesPacket)bridge.capture(world,chunk,true);
        var data=snowy.chunkBiomeData().get(0);
        check("packet retains chunk coordinates",data.pos().x()==4&&data.pos().z()==-2);
        check("plains and forest become snow, desert stays desert",Arrays.equals(data.buffer(),new byte[]{0,2,0,1,0,2}));
        check("server chunk biome data is untouched",Arrays.equals(levelChunk.biomes,original));
        var restore=(ClientboundChunksBiomesPacket)bridge.capture(world,chunk,false);
        check("restore packet carries real biomes",Arrays.equals(restore.chunkBiomeData().get(0).buffer(),original));
        ServerPlayer handle=new ServerPlayer();
        Player player=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class,PlayerHandle.class},(p,m,a)->switch(m.getName()){
            case "getHandle"->handle;case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];default->null;});
        bridge.send(player,snowy); bridge.send(player,restore);
        check("viewer receives overlay then restore",handle.connection.sent.equals(java.util.List.of(snowy,restore)));
        System.out.println("Snow packet reflection doubles: "+passed+" passed.");
    }
    private static void check(String name,boolean value){if(!value)throw new AssertionError(name);passed++;}
}
