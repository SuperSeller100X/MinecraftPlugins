package dev.superseller.gatequeue;

import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.PingOptions;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.scheduler.TaskStatus;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import net.elytrium.limboapi.api.Limbo;
import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.LimboSessionHandler;
import net.elytrium.limboapi.api.chunk.Dimension;
import net.elytrium.limboapi.api.chunk.VirtualWorld;
import net.elytrium.limboapi.api.player.GameMode;
import net.elytrium.limboapi.api.player.LimboPlayer;
import net.kyori.adventure.text.Component;
import org.slf4j.Logger;

/** Owns login, FIFO dispatch, limbo lifetime and the single-use backend gate. */
final class GateService implements GateRuntime {
    private static final long FEEDBACK_NANOS = TimeUnit.SECONDS.toNanos(3);

    private final GateQueuePlugin plugin;
    private final ProxyServer proxy;
    private final Logger logger;
    private final GateConfig config;
    private final GateState state;
    private final GateUi ui;
    private final Limbo limbo;
    private final Map<UUID, Runtime> runtimes = new ConcurrentHashMap<>();
    private final Map<String, Availability> availability = new ConcurrentHashMap<>();
    private final Map<String, Boolean> pinging = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(true);
    private ScheduledTask pingTask;

    private static final class Runtime {
        final Player player;
        volatile LimboPlayer limboPlayer;
        volatile ScheduledTask uiTask;
        volatile ScheduledTask kickTask;
        volatile ScheduledTask transferTask;
        volatile int generation;
        volatile boolean spawning;
        volatile boolean spawned;
        volatile boolean removed;
        volatile boolean manualRequested;
        volatile KickedFromServerEvent handledKick;
        volatile KickedFromServerEvent notifiedKick;

        Runtime(Player player) { this.player = player; }
    }

    GateService(GateQueuePlugin plugin, ProxyServer proxy, Logger logger, GateConfig config, LimboFactory factory) {
        this.plugin = plugin;
        this.proxy = proxy;
        this.logger = logger;
        this.config = config;
        this.state = new GateState(config, System::nanoTime);
        this.ui = new GateUi(config);
        VirtualWorld world = Objects.requireNonNull(factory.createVirtualWorld(Dimension.THE_END, 0.5, 64.0, 0.5, 0.0f, 0.0f),
                "LimboAPI returned no virtual world");
        this.limbo = Objects.requireNonNull(factory.createLimbo(world), "LimboAPI returned no limbo");
        try {
            limbo.setName(config.limboName)
                    .setGameMode(GameMode.ADVENTURE)
                    .setShouldRespawn(true)
                    .setShouldRejoin(true)
                    .setReducedDebugInfo(true)
                    .setViewDistance(2)
                    .setSimulationDistance(2);
            registerLimboCommands();
        } catch (RuntimeException | LinkageError ex) {
            try { limbo.dispose(); }
            catch (RuntimeException | LinkageError cleanup) { if (cleanup != ex) ex.addSuppressed(cleanup); }
            throw ex;
        }
    }

    @Override public void start() {
        pingTask = proxy.getScheduler().buildTask(plugin, this::pingAll)
                .delay(0, TimeUnit.MILLISECONDS).repeat(config.pingIntervalMillis, TimeUnit.MILLISECONDS).schedule();
    }

    @Override public void stop() {
        running.set(false);
        cancel(pingTask);
        for (Runtime runtime : new java.util.ArrayList<>(runtimes.values())) remove(runtime.player);
        try { limbo.dispose(); } catch (RuntimeException | LinkageError ignored) { /* proxy is stopping */ }
    }

    @Override public void register(Player player) {
        Runtime old = runtimes.get(player.getUniqueId());
        if (old != null && old.player != player) remove(old.player);
        state.open(player.getUniqueId(), player.getUsername());
        if (runtimes.putIfAbsent(player.getUniqueId(), new Runtime(player)) == null) {
            logger.info("GateQueue login: {} registered for the virtual gate.", player.getUsername());
        }
    }

    @Override public void spawn(Player player) {
        Runtime runtime = runtime(player);
        if (runtime == null) return;
        spawn(runtime, false);
    }

    private void spawn(Runtime runtime, boolean force) {
        if (!running.get() || runtime.removed) return;
        GateState.Session session = state.get(runtime.player.getUniqueId());
        if (session == null || !session.inLimbo()) return;
        synchronized (runtime) {
            if (!force && (runtime.spawning || runtime.spawned)) return;
            runtime.spawning = true;
            runtime.spawned = false;
            runtime.limboPlayer = null;
            runtime.generation++;
            cancelUi(runtime);
        }
        int generation = runtime.generation;
        try {
            logger.info("GateQueue login: {} spawning virtual limbo '{}' (attempt {}).", runtime.player.getUsername(), config.limboName, generation);
            limbo.spawnPlayer(runtime.player, new Handler(runtime, generation));
        } catch (RuntimeException | LinkageError ex) {
            runtime.spawning = false;
            logger.error("GateQueue could not spawn a virtual limbo for {}; refusing backend access.", runtime.player.getUsername(), ex);
            runtime.player.disconnect(ui.message("gate-unavailable"));
            remove(runtime.player);
        }
    }

    private final class Handler implements LimboSessionHandler {
        private final Runtime runtime;
        private final int generation;

        Handler(Runtime runtime, int generation) { this.runtime = runtime; this.generation = generation; }

        @Override public void onSpawn(Limbo server, LimboPlayer player) {
            if (runtime.removed || runtime.generation != generation) return;
            runtime.spawning = false;
            runtime.spawned = true;
            runtime.limboPlayer = player;
            state.spawned(runtime.player.getUniqueId());
            logger.info("GateQueue login: {} spawned in virtual limbo '{}' (attempt {}).", runtime.player.getUsername(), config.limboName, generation);
            try { player.disableFalling(); } catch (RuntimeException ignored) { /* optional safety */ }
            render(runtime, true);
            if (runtime.uiTask == null || runtime.uiTask.status() != TaskStatus.SCHEDULED) {
                runtime.uiTask = proxy.getScheduler().buildTask(plugin, () -> tick(runtime))
                        .delay(1, TimeUnit.SECONDS).repeat(1, TimeUnit.SECONDS).schedule();
            }
            GateState.Session session = state.get(runtime.player.getUniqueId());
            if (session != null && session.listed() && runtime.kickTask == null) {
                runtime.kickTask = proxy.getScheduler().buildTask(plugin, () -> disconnectListed(runtime))
                        .delay(config.delaySeconds, TimeUnit.SECONDS).schedule();
            }
            // Do not release a newly spawned player based on a stale startup/periodic ping.
            if (session != null && !session.listed() && pingTask != null) pingAll();
        }

        @Override public void onChat(String chat) {
            if (runtime.removed || runtime.generation != generation || chat == null || !chat.startsWith("/")) return;
            String[] serverArguments = GateCommands.serverArguments(chat);
            if (serverArguments != null) {
                serverCommand(runtime.player, serverArguments);
                return;
            }
            String command = commandName(chat.substring(1));
            if (command != null) command(runtime.player, command);
        }

        @Override public void onDisconnect() {
            if (runtime.removed || runtime.generation != generation) return;
            runtime.spawned = false;
            runtime.limboPlayer = null;
            cancelUi(runtime);
            GateState.Session session = state.get(runtime.player.getUniqueId());
            if (session != null && session.state != GateState.State.TRANSFERRING && session.state != GateState.State.ADMITTED) {
                remove(runtime.player);
            }
        }
    }

    @Override public boolean inLimbo(Player player) {
        Runtime runtime = runtime(player);
        if (runtime == null) return player.getCurrentServer().isEmpty();
        GateState.Session session = state.get(player.getUniqueId());
        return session != null && session.inLimbo();
    }

    @Override public boolean owns(Player player) { return runtime(player) != null; }

    @Override public boolean serverCommand(Player player, String[] arguments) {
        Runtime runtime = runtime(player);
        GateState.Session session = state.get(player.getUniqueId());
        if (runtime != null && session != null && !session.listed()
                && (session.state == GateState.State.ADMITTED || (session.state == GateState.State.TRANSFERRING && session.manualSwitch))) {
            if (arguments.length == 1 && proxy.getServer(arguments[0]).isEmpty()
                    && player.getPermissionValue("velocity.command.server") != Tristate.FALSE) {
                player.sendMessage(ui.message("server-unavailable", "{server}", arguments[0]));
                return false;
            }
            // Velocity handles listing, usage, permissions and already-connected feedback for admitted players.
            return true;
        }
        if (arguments.length > 1) {
            player.sendMessage(ui.message("server-usage"));
            return false;
        }
        if (arguments.length == 0) {
            List<String> registered = config.servers.stream().filter(name -> proxy.getServer(name).isPresent()).toList();
            String servers = registered.isEmpty() ? "none" : String.join(", ", registered);
            player.sendMessage(ui.message("server-list", "{servers}", servers));
            return false;
        }
        if (runtime == null || session == null || session.listed()) {
            player.sendMessage(ui.message("gate-unavailable"));
            return false;
        }
        if (proxy.getServer(arguments[0]).isEmpty()) {
            player.sendMessage(ui.message("server-unavailable", "{server}", arguments[0]));
            return false;
        }
        if (session.state == GateState.State.TRANSFERRING) player.sendMessage(ui.message("server-busy"));
        else player.sendMessage(ui.message("server-gated"));
        return false;
    }

    @Override public void initial(PlayerChooseInitialServerEvent event) {
        Player player = event.getPlayer();
        String requested = event.getInitialServer().map(server -> server.getServerInfo().getName()).orElse("<none>");
        Runtime runtime = runtime(player);
        if (runtime == null) {
            logger.warn("GateQueue initial server: {} requested {}; denying because no LimboAPI login session was registered.", player.getUsername(), requested);
            event.setInitialServer(null); player.disconnect(ui.message("gate-unavailable")); return;
        }
        GateState.Session session = state.get(player.getUniqueId());
        if (session == null) {
            logger.warn("GateQueue initial server: {} requested {}; denying because the gate session is missing.", player.getUsername(), requested);
            event.setInitialServer(null); player.disconnect(ui.message("gate-unavailable")); return;
        }
        if (session.state == GateState.State.TRANSFERRING) {
            if (session.destination != null && (session.manualSwitch || config.allows(session.destination))
                    && state.matchesToken(player.getUniqueId(), session.destination)) {
                RegisteredServer target = proxy.getServer(session.destination).orElse(null);
                if (target != null) {
                    logger.info("GateQueue initial server: {} requested {}; allowing only the authorized target {}.", player.getUsername(), requested, session.destination);
                    event.setInitialServer(target); return;
                }
            }
            logger.warn("GateQueue initial server: {} requested {}; denying an invalid or expired handoff to {}.", player.getUsername(), requested, session.destination);
            event.setInitialServer(null);
            player.disconnect(ui.message("gate-unavailable"));
            return;
        }
        event.setInitialServer(null);
        logger.info("GateQueue initial server: {} requested {}; cleared Velocity's selection (gate state: {}).", player.getUsername(), requested, session.state);
        // LimboAPI holds its login callback for gated entries; it is not a Velocity backend.
        if (session.state == GateState.State.ADMITTED || session.state == GateState.State.GONE) {
            player.disconnect(ui.message("gate-unavailable"));
        }
    }

    @Override public void preConnect(ServerPreConnectEvent event) {
        Player player = event.getPlayer();
        Runtime runtime = runtime(player);
        if (runtime == null) {
            logger.warn("GateQueue pre-connect: {} denied {}; no LimboAPI login session was registered.", player.getUsername(), event.getOriginalServer().getServerInfo().getName());
            event.setResult(ServerPreConnectEvent.ServerResult.denied()); return;
        }
        RegisteredServer original = event.getOriginalServer();
        String name = original.getServerInfo().getName();
        RegisteredServer target = proxy.getServer(name).orElse(null);
        boolean switchAuthorized = false;
        if (!state.matchesToken(player.getUniqueId(), name)) {
            if (target == null) {
                logger.warn("GateQueue pre-connect: {} denied {}; target is not registered in Velocity.", player.getUsername(), name);
                GateState.Session session = state.get(player.getUniqueId());
                if (session != null && session.state == GateState.State.ADMITTED) {
                    player.sendMessage(ui.message("server-unavailable", "{server}", name));
                }
                event.setResult(ServerPreConnectEvent.ServerResult.denied());
                return;
            }
            switchAuthorized = state.authorizeSwitch(player.getUniqueId(), name) != null;
            if (!switchAuthorized) {
                logger.warn("GateQueue pre-connect: {} denied {}; no matching single-use gate token or eligible admission.", player.getUsername(), name);
                event.setResult(ServerPreConnectEvent.ServerResult.denied());
                return;
            }
        }
        if (target == null) {
            logger.warn("GateQueue pre-connect: {} denied {}; target is no longer registered in Velocity.", player.getUsername(), name);
            event.setResult(ServerPreConnectEvent.ServerResult.denied());
            failed(runtime, name);
            return;
        }
        if (!state.consumeToken(player.getUniqueId(), name)) {
            logger.warn("GateQueue pre-connect: {} denied {}; the handoff token was consumed or expired.", player.getUsername(), name);
            event.setResult(ServerPreConnectEvent.ServerResult.denied());
            return;
        }
        if (switchAuthorized) {
            cancel(runtime.transferTask);
            runtime.transferTask = proxy.getScheduler().buildTask(plugin, () -> timedOut(runtime, name))
                    .delay(config.connectTimeoutMillis, TimeUnit.MILLISECONDS).schedule();
        }
        logger.info("GateQueue pre-connect: {} authorized to {}.", player.getUsername(), name);
        event.setResult(ServerPreConnectEvent.ServerResult.allowed(target));
    }

    @Override public void connected(ServerConnectedEvent event) {
        Player player = event.getPlayer();
        Runtime runtime = runtime(player);
        if (runtime == null) return;
        String target = event.getServer().getServerInfo().getName();
        if (proxy.getServer(target).isEmpty()) {
            player.disconnect(ui.message("gate-unavailable"));
            remove(player);
            return;
        }
        if (state.connected(player.getUniqueId(), target)) {
            cancelUi(runtime);
            cancel(runtime.transferTask);
            runtime.transferTask = null;
            ui.clear(player);
            pingAll();
            return;
        }
        // A late or rogue backend event must not leave the player outside the gate.
        GateState.Session session = state.get(player.getUniqueId());
        if (session != null && session.state == GateState.State.ADMITTED && target.equalsIgnoreCase(session.admittedDestination)) return;
        if (session != null && session.state == GateState.State.TRANSFERRING && session.manualSwitch
                && target.equalsIgnoreCase(session.admittedDestination)) {
            cancel(runtime.transferTask);
            runtime.transferTask = null;
            state.failed(player.getUniqueId(), session.destination);
            return;
        }
        if (session != null && (session.state == GateState.State.ADMITTED || session.manualSwitch)) {
            player.disconnect(ui.message("gate-unavailable"));
            remove(player);
        } else if (session != null) spawn(runtime, true);
    }

    @Override public boolean kick(KickedFromServerEvent event) {
        Player player = event.getPlayer();
        Runtime runtime = runtime(player);
        if (runtime == null) {
            logger.warn("GateQueue kick: {} has no gate session for {}; not claiming Velocity's disconnect.", player.getUsername(), event.getServer().getServerInfo().getName());
            return false;
        }
        GateState.Session session = state.get(player.getUniqueId());
        if (session == null || session.state == GateState.State.GONE) return false;
        if (runtime.handledKick == event) return runtime.notifiedKick != event;
        runtime.handledKick = event;
        runtime.notifiedKick = null;
        if (session.listed()) return true;
        String target = event.getServer().getServerInfo().getName();
        boolean manualSwitch = session.manualSwitch && target.equalsIgnoreCase(session.destination) && event.kickedDuringServerConnect();
        boolean failedOther = session.state == GateState.State.ADMITTED && event.kickedDuringServerConnect()
                && session.admittedDestination != null && !target.equalsIgnoreCase(session.admittedDestination);
        boolean lostCurrentDuringSwitch = session.manualSwitch && !event.kickedDuringServerConnect()
                && target.equalsIgnoreCase(session.admittedDestination);
        logger.info("GateQueue kick: {} handled a failure for {} (gate state: {}).", player.getUsername(), target, session.state);
        if (config.allows(target)) recordAvailability(target, Availability.restart(availability.getOrDefault(GateConfig.canonical(target), Availability.unknown())));
        String failedTarget = lostCurrentDuringSwitch && session.admittedDestination != null ? session.admittedDestination : target;
        boolean changed = state.failed(player.getUniqueId(), failedTarget);
        cancel(runtime.transferTask);
        runtime.transferTask = null;
        if (manualSwitch || failedOther) {
            runtime.notifiedKick = event;
            if (manualSwitch || !(event.getResult() instanceof KickedFromServerEvent.Notify)) {
                event.setResult(KickedFromServerEvent.Notify.create(ui.message("server-unavailable", "{server}", target)));
            }
            // Notify lets Velocity retain the current backend; LimboAPI must not hold this event.
            return false;
        }
        recover(runtime, changed);
        // LimboAPI holds its own continuation when this returns true, preventing Velocity's try-list.
        return true;
    }

    @Override public boolean notifiedKick(KickedFromServerEvent event) {
        Runtime runtime = runtime(event.getPlayer());
        return runtime != null && runtime.notifiedKick == event;
    }

    @Override public void command(Player player, String command) {
        Runtime runtime = runtime(player);
        if (runtime == null) return;
        GateState.Session session = state.get(player.getUniqueId());
        if (session == null || !session.inLimbo() || session.listed() || session.state == GateState.State.TRANSFERRING) return;
        if (command.equals("leave")) {
            GateState.Leave result = state.leave(player.getUniqueId());
            if (result == GateState.Leave.LEFT) state.feedback(player.getUniqueId(), "leave-confirm", FEEDBACK_NANOS);
            else if (result == GateState.Leave.ALREADY) state.feedback(player.getUniqueId(), "already-left", FEEDBACK_NANOS);
            render(runtime, false);
            if (result == GateState.Leave.LEFT) maybeDispatch();
            return;
        }
        if (!command.equals("queue")) return;
        GateState.Join result = state.join(player.getUniqueId());
        if (result == GateState.Join.JOINED) state.feedback(player.getUniqueId(), "queue-rejoin", FEEDBACK_NANOS);
        else if (result == GateState.Join.FULL) state.feedback(player.getUniqueId(), "queue-full", FEEDBACK_NANOS);
        else if (result == GateState.Join.DISABLED) state.feedback(player.getUniqueId(), "queue-disabled", FEEDBACK_NANOS);
        if (result == GateState.Join.JOINED || result == GateState.Join.ALREADY) {
            runtime.manualRequested = true;
            pingAll();
        }
        render(runtime, false);
    }

    static String commandName(String input) { return GateCommands.commandName(input); }

    static boolean isServerCommand(String input) { return GateCommands.isServerCommand(input); }

    @Override public void remove(Player player) {
        Runtime runtime = runtime(player);
        if (runtime == null) return;
        runtime.removed = true;
        runtime.handledKick = null;
        runtime.notifiedKick = null;
        cancelUi(runtime);
        cancel(runtime.kickTask);
        runtime.kickTask = null;
        cancel(runtime.transferTask);
        runtime.transferTask = null;
        ui.forget(player);
        state.remove(player.getUniqueId());
        runtimes.remove(player.getUniqueId(), runtime);
    }

    private Runtime runtime(Player player) {
        Runtime runtime = runtimes.get(player.getUniqueId());
        return runtime != null && runtime.player == player ? runtime : null;
    }

    private void registerLimboCommands() {
        for (String command : new String[] {"queue", "leave"}) {
            limbo.registerCommand(proxy.getCommandManager().metaBuilder(command).plugin(plugin).build(),
                    (com.velocitypowered.api.command.SimpleCommand) invocation -> {
                        if (invocation.source() instanceof Player player) command(player, command);
                    });
        }
    }

    private void pingAll() {
        if (!running.get()) return;
        for (String name : config.servers) {
            String key = GateConfig.canonical(name);
            if (pinging.putIfAbsent(key, Boolean.TRUE) != null) continue;
            RegisteredServer server = proxy.getServer(name).orElse(null);
            if (server == null) {
                recordAvailability(name, Availability.failed(availability.getOrDefault(key, Availability.unknown())));
                pinging.remove(key);
                continue;
            }
            try {
                PingOptions options = PingOptions.builder().timeout(Duration.ofMillis(config.connectTimeoutMillis)).build();
                CompletableFuture<ServerPing> future = server.ping(options);
                future.orTimeout(config.connectTimeoutMillis, TimeUnit.MILLISECONDS).whenComplete((ping, error) -> {
                    if (error != null || ping == null) {
                        recordAvailability(name, Availability.failed(availability.getOrDefault(key, Availability.unknown())));
                    } else {
                        ServerPing.Players players = ping.getPlayers().orElse(null);
                        int online = players == null ? -1 : players.getOnline();
                        int max = players == null ? -1 : players.getMax();
                        try {
                            recordAvailability(name, Availability.success(online, max, config.serverCapacity, server.getPlayersConnected().size()));
                        } catch (RuntimeException ex) {
                            recordAvailability(name, Availability.failed(availability.getOrDefault(key, Availability.unknown())));
                        }
                    }
                    pinging.remove(key);
                    maybeDispatch();
                });
            } catch (RuntimeException ex) {
                recordAvailability(name, Availability.failed(availability.getOrDefault(key, Availability.unknown())));
                pinging.remove(key);
            }
        }
    }

    private void recordAvailability(String name, Availability next) {
        String key = GateConfig.canonical(name);
        Availability previous = availability.put(key, next);
        if (previous == null || previous.kind != next.kind) logger.info("GateQueue backend {} is {}.", name, next.kind);
    }

    private boolean maybeDispatch() {
        if (!running.get() || !config.queueEnabled) return false;
        GateState.Session head = state.head();
        if (head == null || head.state != GateState.State.QUEUED) return false;
        Runtime runtime = runtimes.get(head.id);
        if (runtime == null || runtime.removed || !runtime.spawned || runtime.limboPlayer == null) return false;
        if (!config.autoConnect && !runtime.manualRequested) return false;
        for (String name : config.servers) {
            Availability status = availability.get(GateConfig.canonical(name));
            if (status == null || !status.isAvailable()) continue;
            RegisteredServer target = proxy.getServer(name).orElse(null);
            if (target == null) continue;
            GateState.Session authorized = state.authorize(head.id, name);
            if (authorized == null || !authorized.id.equals(head.id)) continue;
            runtime.manualRequested = false;
            cancelUi(runtime);
            runtime.transferTask = proxy.getScheduler().buildTask(plugin, () -> timedOut(runtime, name))
                    .delay(config.connectTimeoutMillis, TimeUnit.MILLISECONDS).schedule();
            try {
                logger.info("GateQueue handoff: {} authorized to {}.", runtime.player.getUsername(), name);
                runtime.limboPlayer.disconnect(target);
                return true;
            } catch (RuntimeException | LinkageError ex) {
                logger.error("GateQueue could not hand {} to {}; keeping the gate closed.", runtime.player.getUsername(), name, ex);
                failed(runtime, name);
                return false;
            }
        }
        return false;
    }

    private void timedOut(Runtime runtime, String target) {
        if (runtime.removed) return;
        GateState.Session session = state.get(runtime.player.getUniqueId());
        if (session == null || session.state != GateState.State.TRANSFERRING || !target.equalsIgnoreCase(session.destination)) return;
        runtime.transferTask = null;
        failed(runtime, target);
    }

    private void failed(Runtime runtime, String target) {
        if (runtime.removed) return;
        GateState.Session session = state.get(runtime.player.getUniqueId());
        boolean manualSwitch = session != null && session.manualSwitch && target.equalsIgnoreCase(session.destination);
        logger.warn("GateQueue handoff: {} could not reach {}; {}.", runtime.player.getUsername(), target,
                manualSwitch ? "keeping the current backend" : "retaining the gate");
        if (config.allows(target)) recordAvailability(target, Availability.restart(availability.getOrDefault(GateConfig.canonical(target), Availability.unknown())));
        boolean changed = state.failed(runtime.player.getUniqueId(), target);
        cancel(runtime.transferTask);
        runtime.transferTask = null;
        if (manualSwitch) runtime.player.sendMessage(ui.message("server-unavailable", "{server}", target));
        recover(runtime, changed);
    }

    private void recover(Runtime runtime, boolean changed) {
        GateState.Session session = state.get(runtime.player.getUniqueId());
        if (session == null || !session.inLimbo()) return;
        if (changed) spawn(runtime, true);
        else if (!runtime.spawned && !runtime.spawning) spawn(runtime, false);
    }

    private void tick(Runtime runtime) {
        if (runtime.removed) return;
        GateState.Session session = state.get(runtime.player.getUniqueId());
        if (session == null || !session.inLimbo()) { cancelUi(runtime); return; }
        if (session.listed()) {
            if (state.disconnectRemaining(session.id) <= 0) disconnectListed(runtime);
            else render(runtime, false);
            return;
        }
        if (state.entryExpired(session.id)) {
            runtime.player.disconnect(ui.message("entry-timeout"));
            remove(runtime.player);
            return;
        }
        render(runtime, false);
    }

    private void disconnectListed(Runtime runtime) {
        if (runtime.removed) return;
        GateState.Session session = state.get(runtime.player.getUniqueId());
        if (session == null || !session.listed()) return;
        Component reason = ui.listedTitle(session.disconnectMessage);
        runtime.kickTask = null;
        remove(runtime.player);
        runtime.player.disconnect(reason);
    }

    private void render(Runtime runtime, boolean initial) {
        if (runtime.removed) return;
        GateState.Session session = state.get(runtime.player.getUniqueId());
        if (session == null || !session.inLimbo()) return;
        int position = state.position(session.id);
        int total = state.size();
        Availability status = overallAvailability();
        String reason = status == null ? "connecting" : status.messageKey();
        boolean notify = position > 0 && state.shouldNotify(session.id, position, reason);
        String feedback = state.feedback(session.id);
        ui.render(runtime.player, session, position, total, status, feedback, notify || feedback != null, initial);
        if (session.listed()) ui.renderCountdown(runtime.player, session, state.disconnectRemaining(session.id));
    }

    private Availability overallAvailability() {
        Availability fallback = null;
        for (String name : config.servers) {
            Availability status = availability.get(GateConfig.canonical(name));
            if (status == null) continue;
            if (status.isAvailable()) return status;
            if (fallback == null || priority(status.kind) > priority(fallback.kind)) fallback = status;
        }
        return fallback;
    }

    private int priority(Availability.Kind kind) {
        switch (kind) {
            case RESTARTING: return 3;
            case FULL: return 2;
            case OFFLINE: return 1;
            default: return 0;
        }
    }

    private void cancelUi(Runtime runtime) {
        cancel(runtime.uiTask);
        runtime.uiTask = null;
    }

    private void cancel(ScheduledTask task) {
        if (task != null) task.cancel();
    }
}
