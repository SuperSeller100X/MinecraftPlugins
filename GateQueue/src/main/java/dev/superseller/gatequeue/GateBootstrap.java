package dev.superseller.gatequeue;

import com.velocitypowered.api.proxy.ProxyServer;
import net.elytrium.limboapi.api.LimboFactory;
import org.slf4j.Logger;

/** Isolated from the entrypoint so missing LimboAPI does not prevent fail-closed Velocity hooks. */
final class GateBootstrap {
    private GateBootstrap() { }

    static GateRuntime create(GateQueuePlugin plugin, ProxyServer proxy, Logger logger, GateConfig config, Object instance) {
        if (!(instance instanceof LimboFactory factory)) return null;
        return new GateService(plugin, proxy, logger, config, factory);
    }

    static void registerLoginListener(GateQueuePlugin plugin, ProxyServer proxy, GateRuntime service) {
        GateLoginListener listener = new GateLoginListener(service);
        try {
            proxy.getEventManager().register(plugin, listener);
        } catch (RuntimeException | LinkageError ex) {
            try { proxy.getEventManager().unregisterListener(plugin, listener); }
            catch (RuntimeException | LinkageError cleanup) { if (cleanup != ex) ex.addSuppressed(cleanup); }
            throw ex;
        }
    }
}
