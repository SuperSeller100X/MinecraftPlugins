package dev.superseller.gatequeue;

import com.velocitypowered.api.proxy.ProxyServer;
import net.elytrium.limboapi.api.LimboFactory;
import org.slf4j.Logger;

/** Isolated from the entrypoint so missing LimboAPI does not prevent fail-closed Velocity hooks. */
final class GateBootstrap {
    private GateBootstrap() { }

    static GateRuntime create(GateQueuePlugin plugin, ProxyServer proxy, Logger logger, GateConfig config, Object instance) {
        if (!(instance instanceof LimboFactory factory)) return null;
        GateService service = new GateService(plugin, proxy, logger, config, factory);
        proxy.getEventManager().register(plugin, new GateLoginListener(service));
        return service;
    }
}
