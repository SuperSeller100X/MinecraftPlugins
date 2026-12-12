package dev.superseller.veltryx.rank;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.RecordComponent;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/**
 * The small Mojang-mapped 26.3 packet bridge used for rank labels. Bukkit's
 * scoreboard/team API is unavailable on Folia. Each operation constructs a
 * detached vanilla scoreboard/team and only sends packets to the viewer; it
 * never registers a server-side team or changes gameplay collision/friendly fire.
 * Paper's player-info constructor lets us update Tab without modifying a
 * player's own list name or accessing another region's player entity.
 */
final class MinecraftRankPackets implements RankPackets {
    private final Method playerHandle;
    private final Field connection;
    private final Method send;
    private final Constructor<?> scoreboardConstructor;
    private final Constructor<?> teamConstructor;
    private final Method teamPrefix;
    private final Method teamSeeInvisibles;
    private final Method teamPlayers;
    private final Method teamCreate;
    private final Method teamRemove;
    private final Method teamEntry;
    private final Object addAction;
    private final Object removeAction;
    private final Method asVanilla;
    private final Constructor<?> infoEntryConstructor;
    private final RecordComponent[] infoComponents;
    private final Constructor<?> infoPacketConstructor;
    private final EnumSet<?> infoActions;
    private final Object defaultGameMode;
    // Composite groups receive distinct short IDs; single-rank IDs remain
    // compatible with the previous client-only team format.
    private final java.util.concurrent.ConcurrentMap<RankGroup, String> compositeIds = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong nextCompositeId = new java.util.concurrent.atomic.AtomicLong();

    MinecraftRankPackets() throws ReflectiveOperationException {
        this(Class.forName("org.bukkit.craftbukkit.entity.CraftPlayer"));
    }

    // The overload permits an isolated packet-runtime double in the offline tests.
    @SuppressWarnings({"rawtypes", "unchecked"})
    MinecraftRankPackets(Class<?> craftPlayer) throws ReflectiveOperationException {
        Class<?> serverPlayer = Class.forName("net.minecraft.server.level.ServerPlayer");
        Class<?> listener = Class.forName("net.minecraft.server.network.ServerGamePacketListenerImpl");
        Class<?> packet = Class.forName("net.minecraft.network.protocol.Packet");
        playerHandle = craftPlayer.getMethod("getHandle");
        connection = findField(serverPlayer, listener);
        send = findSend(listener, packet);

        Class<?> scoreboard = Class.forName("net.minecraft.world.scores.Scoreboard");
        Class<?> team = Class.forName("net.minecraft.world.scores.PlayerTeam");
        Class<?> nmsComponent = Class.forName("net.minecraft.network.chat.Component");
        scoreboardConstructor = scoreboard.getConstructor();
        teamConstructor = team.getConstructor(scoreboard, String.class);
        teamPrefix = team.getMethod("setPlayerPrefix", nmsComponent);
        teamSeeInvisibles = team.getMethod("setSeeFriendlyInvisibles", boolean.class);
        teamPlayers = team.getMethod("getPlayers");
        Class<?> teamPacket = Class.forName("net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket");
        Class<?> teamAction = Class.forName("net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket$Action");
        teamCreate = teamPacket.getMethod("createAddOrModifyPacket", team, boolean.class);
        teamRemove = teamPacket.getMethod("createRemovePacket", team);
        teamEntry = teamPacket.getMethod("createPlayerPacket", team, String.class, teamAction);
        addAction = Enum.valueOf((Class<? extends Enum>) teamAction, "ADD");
        removeAction = Enum.valueOf((Class<? extends Enum>) teamAction, "REMOVE");
        asVanilla = Class.forName("io.papermc.paper.adventure.PaperAdventure")
                .getMethod("asVanilla", Component.class);

        Class<?> infoPacket = Class.forName("net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket");
        Class<?> infoAction = Class.forName("net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket$Action");
        Class<?> infoEntry = Class.forName("net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket$Entry");
        infoComponents = infoEntry.getRecordComponents();
        if (infoComponents == null) throw new NoSuchMethodException("Player-info entry is not a record");
        Class<?>[] types = new Class<?>[infoComponents.length];
        boolean hasUuid = false, hasDisplay = false;
        for (int i = 0; i < infoComponents.length; i++) {
            types[i] = infoComponents[i].getType();
            hasUuid |= types[i] == UUID.class;
            hasDisplay |= types[i] == nmsComponent && infoComponents[i].getName().equals("displayName");
        }
        if (!hasUuid || !hasDisplay) throw new NoSuchMethodException("Player-info entry lacks UUID/displayName");
        infoEntryConstructor = infoEntry.getDeclaredConstructor(types);
        infoEntryConstructor.setAccessible(true);
        // This public constructor is supplied by Paper (and inherited by Folia/Purpur).
        infoPacketConstructor = infoPacket.getConstructor(EnumSet.class, List.class);
        Enum action = Enum.valueOf((Class<? extends Enum>) infoAction, "UPDATE_DISPLAY_NAME");
        infoActions = EnumSet.of(action);
        Class<?> gameType = Class.forName("net.minecraft.world.level.GameType");
        defaultGameMode = gameType.getField("DEFAULT_MODE").get(null);
    }

    private static Field findField(Class<?> owner, Class<?> type) throws NoSuchFieldException {
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (type.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    return field;
                }
            }
        }
        throw new NoSuchFieldException("ServerPlayer connection");
    }

    private static Method findSend(Class<?> owner, Class<?> packet) throws NoSuchMethodException {
        for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
            for (Method method : c.getDeclaredMethods()) {
                if (method.getName().equals("send") && method.getParameterCount() == 1
                        && method.getParameterTypes()[0] == packet) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        throw new NoSuchMethodException("connection.send(Packet)");
    }

    private Object team(RankGroup group) throws ReflectiveOperationException {
        String id;
        if (group.ranks().size() == 1) id = "vxr_" + group.ranks().get(0).name().toLowerCase(Locale.ROOT);
        else id = compositeIds.computeIfAbsent(group, ignored -> "vxm_" + Long.toUnsignedString(nextCompositeId.incrementAndGet(), 36));
        if (id.length() > 16) throw new IllegalStateException("Too many distinct rank groups");
        return teamConstructor.newInstance(scoreboardConstructor.newInstance(), id);
    }

    private Object vanilla(Component component) throws ReflectiveOperationException {
        return component == null ? null : asVanilla.invoke(null, component);
    }

    private void send(Player viewer, Object packet) throws ReflectiveOperationException {
        Object handle = playerHandle.invoke(viewer);
        Object listener = connection.get(handle);
        if (listener == null) throw new IllegalStateException("Player connection is not ready");
        send.invoke(listener, packet);
    }

    @SuppressWarnings("unchecked")
    @Override public void createTeam(Player viewer, RankGroup group, Collection<String> entries) {
        try {
            Object team = team(group);
            teamPrefix.invoke(team, vanilla(group.prefix()));
            // Same-rank players must not gain client-side visibility of invisible teammates.
            teamSeeInvisibles.invoke(team, false);
            ((Collection<String>) teamPlayers.invoke(team)).addAll(entries);
            send(viewer, teamCreate.invoke(null, team, true));
        } catch (ReflectiveOperationException e) { throw failure(e); }
    }

    @Override public void removeTeam(Player viewer, RankGroup group) {
        try { send(viewer, teamRemove.invoke(null, team(group))); }
        catch (ReflectiveOperationException e) { throw failure(e); }
    }

    @Override public void addEntry(Player viewer, RankGroup group, String entry) {
        entry(viewer, group, entry, addAction);
    }

    @Override public void removeEntry(Player viewer, RankGroup group, String entry) {
        entry(viewer, group, entry, removeAction);
    }

    private void entry(Player viewer, RankGroup group, String entry, Object action) {
        try { send(viewer, teamEntry.invoke(null, team(group), entry, action)); }
        catch (ReflectiveOperationException e) { throw failure(e); }
    }

    @Override public void tabName(Player viewer, UUID target, Component name) {
        try {
            Object[] values = new Object[infoComponents.length];
            for (int i = 0; i < infoComponents.length; i++) {
                RecordComponent part = infoComponents[i];
                Class<?> type = part.getType();
                if (type == UUID.class) values[i] = target;
                else if (part.getName().equals("displayName")) values[i] = vanilla(name);
                else if (type == boolean.class) values[i] = false;
                else if (type == int.class) values[i] = 0;
                else if (type == long.class) values[i] = 0L;
                else if (type.isInstance(defaultGameMode)) values[i] = defaultGameMode;
                // The UPDATE_DISPLAY_NAME action serializes only UUID and name.
                // The other reference fields can be null, as in Paper's updateListed.
            }
            Object entry = infoEntryConstructor.newInstance(values);
            Object packet = infoPacketConstructor.newInstance(infoActions.clone(), List.of(entry));
            send(viewer, packet);
        } catch (ReflectiveOperationException e) { throw failure(e); }
    }

    private static IllegalStateException failure(ReflectiveOperationException cause) {
        return new IllegalStateException("Could not send a rank display packet", cause);
    }
}
