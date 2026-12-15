package dev.superseller.gatequeue;

import com.google.inject.Inject;
import com.velocitypowered.api.command.SimpleCommand;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PreTransferEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChatEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Dependency;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.slf4j.Logger;

@Plugin(id = "gatequeue", name = "GateQueue", version = "1.0.0", authors = {"SuperSeller100X"},
        description = "Virtual-limbo gate, custom disconnects and FIFO lobby queue.",
        // Optional in the descriptor so this plugin can still deny access if LimboAPI is absent.
        dependencies = {@Dependency(id = "limboapi", optional = true)})
public final class GateQueuePlugin {
    private static final Component UNAVAILABLE = MiniMessage.miniMessage().deserialize(GateConfig.defaults().get("gate-unavailable"));
    private final ProxyServer proxy;
    private final Logger logger;
    private final Path directory;
    private final Map<UUID, CompletableFuture<Void>> kickContinuations = new ConcurrentHashMap<>();
    private volatile GateRuntime service;

    @Inject
    public GateQueuePlugin(ProxyServer proxy, Logger logger, @DataDirectory Path directory) {
        this.proxy = proxy;
        this.logger = logger;
        this.directory = directory;
    }

    // Velocity runs higher priorities first. This runs after LimboAPI's normal and LAST startup hooks.
    @Subscribe(priority = Short.MIN_VALUE, async = false)
    public void initialize(ProxyInitializeEvent event) {
        if (service != null) return;
        GateConfig config;
        try {
            config = GateConfig.load(directory);
        } catch (IOException | IllegalArgumentException ex) {
            logger.error("GateQueue config.toml is invalid or unreadable; all backend access is denied.", ex);
            return;
        }

        PluginContainer container;
        try {
            container = proxy.getPluginManager().getPlugin("limboapi").orElse(null);
            if (container == null) {
                Path plugins = directory.toAbsolutePath().getParent();
                logger.error("GateQueue requires LimboAPI 1.2.0, but Velocity did not register plugin ID 'limboapi'; "
                        + "all backend access is denied. Ensure a compatible LimboAPI 1.2.0 JAR is in {} and check earlier startup errors for limboapi.",
                        plugins == null ? "the proxy's plugins/ directory" : plugins.toString());
                return;
            }
        } catch (RuntimeException | LinkageError ex) {
            logger.error("GateQueue could not look up plugin ID 'limboapi' in Velocity; all backend access is denied.", ex);
            return;
        }

        GateRuntime created = null;
        try {
            String version = container.getDescription().getVersion().orElse("unknown");
            String source = container.getDescription().getSource().map(Path::toString).orElse("unknown");
            Object instance = container.getInstance().orElse(null);
            if (instance == null) {
                logger.error("GateQueue requires LimboAPI 1.2.0, but Velocity registered plugin ID 'limboapi' without an instance; "
                        + "all backend access is denied. Check earlier startup errors for limboapi (version: {}, JAR: {}).", version, source);
                return;
            }
            logger.info("GateQueue found LimboAPI (version: {}, JAR: {}); initializing the virtual gate.", version, source);
            created = GateBootstrap.create(this, proxy, logger, config, instance);
            if (created == null) {
                logger.error("GateQueue requires LimboAPI 1.2.0, but plugin ID 'limboapi' returned {} instead of a compatible LimboFactory; "
                        + "all backend access is denied. Check for a wrong or duplicate plugin JAR (version: {}, JAR: {}).",
                        instance.getClass().getName(), version, source);
                return;
            }
            registerCommands(created);
            created.start();
            GateBootstrap.registerLoginListener(this, proxy, created);
            service = created;
            logger.info("GateQueue enabled; initial backend access is gated by its configured queue destinations.");
        } catch (RuntimeException | LinkageError ex) {
            service = null;
            logger.error("GateQueue could not initialize the virtual gate with LimboAPI 1.2.0; all backend access is denied. "
                    + "Check the cause below and any earlier LimboAPI startup errors.", ex);
            if (created != null) {
                try { created.stop(); }
                catch (RuntimeException | LinkageError cleanup) { logger.warn("GateQueue could not clean up after failed startup.", cleanup); }
            }
        }
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void initial(PlayerChooseInitialServerEvent event) {
        GateRuntime current = service;
        if (current == null) {
            String requested = event.getInitialServer().map(server -> server.getServerInfo().getName()).orElse("<none>");
            logger.warn("GateQueue initial server: {} requested {}; denying because the gate did not initialize.", event.getPlayer().getUsername(), requested);
            event.setInitialServer(null);
            event.getPlayer().disconnect(UNAVAILABLE);
        } else current.initial(event);
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void preConnect(ServerPreConnectEvent event) {
        GateRuntime current = service;
        if (current == null) {
            logger.warn("GateQueue pre-connect: {} denied {}; the gate did not initialize.", event.getPlayer().getUsername(), event.getOriginalServer().getServerInfo().getName());
            event.setResult(ServerPreConnectEvent.ServerResult.denied());
        } else current.preConnect(event);
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void connected(ServerConnectedEvent event) {
        GateRuntime current = service;
        if (current == null) event.getPlayer().disconnect(UNAVAILABLE);
        else if (!current.owns(event.getPlayer())) event.getPlayer().disconnect(UNAVAILABLE);
        else current.connected(event);
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public EventTask kicked(KickedFromServerEvent event) {
        GateRuntime current = service;
        if (current == null || !current.kick(event)) {
            if (current != null && current.notifiedKick(event)) return null;
            if (current == null) logger.warn("GateQueue kick: {} denied the fallback for {}; the gate did not initialize.", event.getPlayer().getUsername(), event.getServer().getServerInfo().getName());
            event.setResult(KickedFromServerEvent.DisconnectPlayer.create(UNAVAILABLE));
            return null;
        }
        // LimboAPI's LAST hook normally invokes the registered callback and holds the event itself.
        // This lower-priority fallback is reached only if that hook did not handle it. Keep it from
        // executing Velocity's try-list; GateService owns the replacement limbo and its lifetime.
        CompletableFuture<Void> continuation = kickContinuations.computeIfAbsent(event.getPlayer().getUniqueId(), ignored -> new CompletableFuture<>());
        return EventTask.resumeWhenComplete(continuation);
    }

    @Subscribe(priority = Short.MIN_VALUE)
    @SuppressWarnings("deprecation")
    public void chat(PlayerChatEvent event) {
        GateRuntime current = service;
        if (current == null || current.inLimbo(event.getPlayer())) event.setResult(PlayerChatEvent.ChatResult.denied());
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void command(CommandExecuteEvent event) {
        if (!(event.getCommandSource() instanceof Player player)) return;
        GateRuntime current = service;
        String[] serverArguments = GateCommands.serverArguments(event.getCommand());
        if (serverArguments != null) {
            if (current == null) {
                player.sendMessage(UNAVAILABLE);
                event.setResult(CommandExecuteEvent.CommandResult.denied());
            } else if (!current.serverCommand(player, serverArguments)) {
                event.setResult(CommandExecuteEvent.CommandResult.denied());
            } else {
                // Normalize recognized aliases to Velocity's built-in command without bypassing its permission check.
                String nativeCommand = serverArguments.length == 0 ? "server" : "server " + String.join(" ", serverArguments);
                event.setResult(CommandExecuteEvent.CommandResult.command(nativeCommand));
            }
            return;
        }
        if (current == null) { event.setResult(CommandExecuteEvent.CommandResult.denied()); return; }
        if (current.inLimbo(player)) {
            String command = GateCommands.commandName(event.getCommand());
            if (command != null && current.owns(player)) current.command(player, command);
            event.setResult(CommandExecuteEvent.CommandResult.denied());
        }
    }

    @Subscribe(priority = Short.MIN_VALUE)
    public void transfer(PreTransferEvent event) {
        // An external host is not a configured RegisteredServer and would bypass the gate.
        event.setResult(PreTransferEvent.TransferResult.denied());
    }

    @Subscribe
    public void disconnect(DisconnectEvent event) {
        CompletableFuture<Void> continuation = kickContinuations.remove(event.getPlayer().getUniqueId());
        if (continuation != null) continuation.complete(null);
        GateRuntime current = service;
        if (current != null) current.remove(event.getPlayer());
    }

    @Subscribe
    public void shutdown(ProxyShutdownEvent event) {
        kickContinuations.values().forEach(continuation -> continuation.complete(null));
        kickContinuations.clear();
        GateRuntime current = service;
        if (current != null) current.stop();
    }

    private void registerCommands(GateRuntime current) {
        for (String name : new String[] {"queue", "leave"}) {
            SimpleCommand command = invocation -> {
                if (invocation.source() instanceof Player player && invocation.arguments().length == 0) current.command(player, name);
            };
            try {
                proxy.getCommandManager().register(proxy.getCommandManager().metaBuilder(name).plugin(this).build(), command);
            } catch (IllegalArgumentException ex) {
                logger.warn("GateQueue could not register a global command alias; the limbo command remains available.");
            }
        }
    }
}
