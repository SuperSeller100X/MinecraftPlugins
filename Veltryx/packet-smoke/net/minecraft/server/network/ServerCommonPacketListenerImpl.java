package net.minecraft.server.network;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.network.protocol.Packet;
public class ServerCommonPacketListenerImpl {
    public final List<Packet> sent = new CopyOnWriteArrayList<>();
    public void send(Packet packet) { sent.add(packet); }
}
