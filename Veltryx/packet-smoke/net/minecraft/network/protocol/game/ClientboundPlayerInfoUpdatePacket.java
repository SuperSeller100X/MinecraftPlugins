package net.minecraft.network.protocol.game;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.level.GameType;
public record ClientboundPlayerInfoUpdatePacket(EnumSet<Action> actions, List<Entry> entries) implements Packet {
    public enum Action { ADD_PLAYER, UPDATE_DISPLAY_NAME }
    public static final class Profile { }
    public static final class ChatSession { }
    public record Entry(UUID profileId, Profile profile, boolean listed, int latency, GameType gameMode,
            Component displayName, boolean showHat, int listOrder, ChatSession chatSession) { }
}
