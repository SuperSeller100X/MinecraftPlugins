package dev.superseller.gatequeue;

import com.velocitypowered.api.event.Subscribe;
import net.elytrium.limboapi.api.event.LoginLimboRegisterEvent;

/** Registered only when LimboAPI is actually available. */
public final class GateLoginListener {
    private final GateRuntime service;

    GateLoginListener(GateRuntime service) { this.service = service; }

    @Subscribe(priority = Short.MIN_VALUE)
    public void login(LoginLimboRegisterEvent event) {
        service.register(event.getPlayer());
        event.addOnJoinCallback(() -> service.spawn(event.getPlayer()));
        event.setOnKickCallback(service::kick);
    }
}
