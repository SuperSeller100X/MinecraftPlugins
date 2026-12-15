package dev.superseller.gatequeue;

import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;

/** Velocity-only surface; lets the entrypoint load even if LimboAPI is absent. */
interface GateRuntime {
    void start();
    void stop();
    void register(Player player);
    void spawn(Player player);
    boolean owns(Player player);
    boolean inLimbo(Player player);
    void initial(PlayerChooseInitialServerEvent event);
    void preConnect(ServerPreConnectEvent event);
    void connected(ServerConnectedEvent event);
    boolean kick(KickedFromServerEvent event);
    // A voluntary switch failure is notified by Velocity, not held by the limbo kick callback.
    boolean notifiedKick(KickedFromServerEvent event);
    boolean serverCommand(Player player, String[] arguments);
    void command(Player player, String command);
    void remove(Player player);
}
