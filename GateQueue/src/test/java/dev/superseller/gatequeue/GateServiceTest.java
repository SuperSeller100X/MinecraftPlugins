package dev.superseller.gatequeue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.event.Continuation;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.PingOptions;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.scheduler.Scheduler;
import com.velocitypowered.api.scheduler.TaskStatus;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import net.elytrium.limboapi.api.Limbo;
import net.elytrium.limboapi.api.LimboFactory;
import net.elytrium.limboapi.api.LimboSessionHandler;
import net.elytrium.limboapi.api.chunk.VirtualWorld;
import net.elytrium.limboapi.api.event.LoginLimboRegisterEvent;
import net.elytrium.limboapi.api.player.LimboPlayer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;

class GateServiceTest {
    @Test void ordinaryGatedLoginClearsVelocityServerWithoutDisconnecting() {
        Harness h = new Harness("");
        FakePlayer p = h.player("ordinary");
        h.service.register(p.api);
        h.service.spawn(p.api);
        h.completeSpawn(p.api);
        PlayerChooseInitialServerEvent event = new PlayerChooseInitialServerEvent(p.api, h.server("rogue").api);
        h.service.initial(event);
        assertTrue(event.getInitialServer().isEmpty());
        assertTrue(p.disconnects.isEmpty());
        assertTrue(h.service.inLimbo(p.api));
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        assertFalse(p.titles.isEmpty());
    }

    @Test void missingRuntimeAndInvalidHandoffFailClosed() {
        Harness h = new Harness("");
        FakePlayer p = h.player("ordinary");
        PlayerChooseInitialServerEvent missing = new PlayerChooseInitialServerEvent(p.api, h.server("lobby").api);
        h.service.initial(missing);
        assertTrue(missing.getInitialServer().isEmpty());
        assertEquals(1, p.disconnects.size());
        h.service.register(p.api); h.service.spawn(p.api); h.completeSpawn(p.api);
        h.ping();
        assertEquals(GateState.State.TRANSFERRING, h.session(p.api).state);
        h.servers.remove("lobby");
        PlayerChooseInitialServerEvent invalid = new PlayerChooseInitialServerEvent(p.api, h.server("rogue").api);
        h.service.initial(invalid);
        assertTrue(invalid.getInitialServer().isEmpty());
        assertEquals(2, p.disconnects.size());
    }

    @Test void preConnectRequiresTheMatchingSingleUseToken() {
        Harness h = new Harness("[general]\nqueue-servers = [\"lobby\", \"backup\"]");
        FakePlayer p = h.player("ordinary");
        h.service.register(p.api); h.service.spawn(p.api); h.completeSpawn(p.api);
        h.ping();
        assertEquals(GateState.State.TRANSFERRING, h.session(p.api).state);
        assertEquals("lobby", h.limboPlayers.get(p.id).targets.getFirst().getServerInfo().getName());
        PlayerChooseInitialServerEvent initial = new PlayerChooseInitialServerEvent(p.api, null);
        h.service.initial(initial);
        assertSame(h.servers.get("lobby").api, initial.getInitialServer().orElseThrow());
        ServerPreConnectEvent backup = new ServerPreConnectEvent(p.api, h.server("backup").api, null);
        h.service.preConnect(backup);
        assertFalse(backup.getResult().isAllowed());
        assertTrue(h.state().matchesToken(p.id, "lobby"));
        ServerPreConnectEvent first = new ServerPreConnectEvent(p.api, h.servers.get("lobby").api, null);
        h.service.preConnect(first);
        assertTrue(first.getResult().isAllowed());
        ServerPreConnectEvent second = new ServerPreConnectEvent(p.api, h.servers.get("lobby").api, null);
        h.service.preConnect(second);
        assertFalse(second.getResult().isAllowed());
        h.service.connected(new ServerConnectedEvent(p.api, h.servers.get("lobby").api, null));
        assertEquals(GateState.State.ADMITTED, h.session(p.api).state);
        assertFalse(h.service.inLimbo(p.api));
        ServerPreConnectEvent after = new ServerPreConnectEvent(p.api, h.servers.get("lobby").api, null);
        h.service.preConnect(after);
        assertFalse(after.getResult().isAllowed());
    }

    @Test void missingTargetDoesNotConsumeTokenBeforeFailureHandling() {
        Harness h = new Harness("");
        FakePlayer p = h.player("ordinary");
        h.service.register(p.api); h.service.spawn(p.api); h.completeSpawn(p.api); h.ping();
        FakeServer lobby = h.servers.remove("lobby");
        ServerPreConnectEvent event = new ServerPreConnectEvent(p.api, lobby.api, null);
        h.service.preConnect(event);
        assertFalse(event.getResult().isAllowed());
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        assertFalse(h.session(p.api).tokenConsumed);
        assertEquals(2, h.handlers.get(p.id).size());
    }

    @Test void listedPlayerIsHeldThenKickedWithExactReason() {
        Harness h = new Harness("[disconnect]\ndelay-seconds = 5\n[disconnect.players]\nPlayer1 = \"Unknown Error occurred.\"");
        FakePlayer p = h.player("PLAYER1");
        h.service.register(p.api); h.service.spawn(p.api); h.completeSpawn(p.api);
        assertEquals(GateState.State.DISCONNECTING, h.session(p.api).state);
        assertEquals(0, h.state().size());
        assertTrue(p.disconnects.isEmpty());
        assertEquals(Component.text("Unknown Error occurred."), p.titles.getFirst().title());
        assertEquals("Disconnecting in 5…", PlainTextComponentSerializer.plainText().serialize(p.actions.getLast()));
        h.tasks.get(1).run();
        assertEquals(List.of(Component.text("Unknown Error occurred.")), p.disconnects);
        assertFalse(h.service.owns(p.api));
    }

    @Test void kickCallbackAndGlobalFallbackAreIdempotent() throws Exception {
        Harness h = new Harness("");
        FakePlayer p = h.player("ordinary");
        LoginLimboRegisterEvent registration = new LoginLimboRegisterEvent(p.api);
        new GateLoginListener(h.service).login(registration);
        assertEquals(1, registration.getOnJoinCallbacks().size());
        assertNotNull(registration.getOnKickCallback());
        registration.getOnJoinCallbacks().poll().run(); h.completeSpawn(p.api); h.ping();
        h.service.preConnect(new ServerPreConnectEvent(p.api, h.servers.get("lobby").api, null));
        h.service.connected(new ServerConnectedEvent(p.api, h.servers.get("lobby").api, null));
        KickedFromServerEvent event = new KickedFromServerEvent(p.api, h.servers.get("lobby").api,
                Component.text("restart"), false, KickedFromServerEvent.DisconnectPlayer.create(Component.text("fallback")));
        assertTrue(registration.getOnKickCallback().apply(event));
        assertEquals(2, h.handlers.get(p.id).size());
        assertTrue(registration.getOnKickCallback().apply(event));
        assertEquals(2, h.handlers.get(p.id).size());
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        Field serviceField = GateQueuePlugin.class.getDeclaredField("service"); serviceField.setAccessible(true);
        serviceField.set(h.plugin, h.service);
        EventTask task = h.plugin.kicked(event);
        assertNotNull(task);
        AtomicBoolean resumed = new AtomicBoolean();
        task.execute(proxy(Continuation.class, (self, method, args) -> {
            if (method.getName().equals("resume")) resumed.set(true);
            return null;
        }));
        assertFalse(resumed.get());
        h.plugin.disconnect(new DisconnectEvent(p.api, DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN));
        assertTrue(resumed.get());
    }

    @Test void entrypointWithoutLimboDeniesBackendAccess(@TempDir Path directory) {
        Harness h = new Harness("");
        GateQueuePlugin plugin = new GateQueuePlugin(h.proxy, h.logger, directory);
        FakePlayer p = h.player("ordinary");
        PlayerChooseInitialServerEvent initial = new PlayerChooseInitialServerEvent(p.api, h.server("lobby").api);
        plugin.initial(initial);
        assertTrue(initial.getInitialServer().isEmpty()); assertEquals(1, p.disconnects.size());
        ServerPreConnectEvent pre = new ServerPreConnectEvent(p.api, h.servers.get("lobby").api, null);
        plugin.preConnect(pre); assertFalse(pre.getResult().isAllowed());
        KickedFromServerEvent kick = new KickedFromServerEvent(p.api, h.servers.get("lobby").api,
                null, false, KickedFromServerEvent.DisconnectPlayer.create(Component.text("fallback")));
        assertNull(plugin.kicked(kick));
        assertTrue(kick.getResult() instanceof KickedFromServerEvent.DisconnectPlayer);
    }

    private static final class FakePlayer {
        final UUID id = UUID.randomUUID();
        final String name;
        final List<Component> disconnects = new ArrayList<>();
        final List<Title> titles = new ArrayList<>();
        final List<Component> actions = new ArrayList<>();
        final Player api;
        FakePlayer(String name) {
            this.name = name;
            this.api = proxy(Player.class, (self, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getUsername" -> name;
                case "getCurrentServer" -> Optional.empty();
                case "disconnect" -> { disconnects.add((Component) args[0]); yield null; }
                case "showTitle" -> { if (args[0] instanceof Title title) titles.add(title); yield null; }
                case "sendActionBar" -> { actions.add((Component) args[0]); yield null; }
                default -> fallback(method);
            });
        }
    }

    private static final class FakeServer {
        final String name;
        final RegisteredServer api;
        final List<PingOptions> pings = new ArrayList<>();
        FakeServer(String name) {
            this.name = name;
            ServerInfo info = new ServerInfo(name, new InetSocketAddress("127.0.0.1", 25565));
            ServerPing ping = ServerPing.builder().description(Component.text(name)).onlinePlayers(0).maximumPlayers(20).build();
            this.api = proxy(RegisteredServer.class, (self, method, args) -> switch (method.getName()) {
                case "getServerInfo" -> info;
                case "getPlayersConnected" -> List.of();
                case "ping" -> { if (args != null && args.length > 0) pings.add((PingOptions) args[0]); yield CompletableFuture.completedFuture(ping); }
                default -> fallback(method);
            });
        }
    }

    private static final class FakeLimboPlayer {
        final List<RegisteredServer> targets = new ArrayList<>();
        final LimboPlayer api = proxy(LimboPlayer.class, (self, method, args) -> {
            if (method.getName().equals("disconnect") && args != null && args.length == 1 && args[0] instanceof RegisteredServer target) targets.add(target);
            return fallback(method);
        });
    }

    private static final class FakeTask {
        final Runnable action;
        TaskStatus status = TaskStatus.SCHEDULED;
        final ScheduledTask api;
        FakeTask(Runnable action) {
            this.action = action;
            this.api = proxy(ScheduledTask.class, (self, method, args) -> switch (method.getName()) {
                case "status" -> status;
                case "cancel" -> { status = TaskStatus.CANCELLED; yield null; }
                default -> fallback(method);
            });
        }
        void run() { if (status == TaskStatus.SCHEDULED) action.run(); }
    }

    private static final class Harness {
        final Map<String, FakeServer> servers = new LinkedHashMap<>();
        final Map<UUID, List<LimboSessionHandler>> handlers = new LinkedHashMap<>();
        final Map<UUID, FakeLimboPlayer> limboPlayers = new LinkedHashMap<>();
        final List<FakeTask> tasks = new ArrayList<>();
        FakeTask pingTask;
        final Logger logger = proxy(Logger.class, (self, method, args) -> fallback(method));
        final CommandMeta meta = proxy(CommandMeta.class, (self, method, args) -> fallback(method));
        final CommandManager commands = proxy(CommandManager.class, (self, method, args) -> {
            if (method.getName().equals("metaBuilder")) return proxy(CommandMeta.Builder.class, (builder, call, values) -> {
                if (call.getName().equals("build")) return meta;
                if (call.getReturnType() == CommandMeta.Builder.class) return builder;
                return fallback(call);
            });
            return fallback(method);
        });
        final Scheduler scheduler = proxy(Scheduler.class, (self, method, args) -> {
            if (!method.getName().equals("buildTask")) return fallback(method);
            Runnable action = (Runnable) args[1];
            return proxy(Scheduler.TaskBuilder.class, (builder, call, values) -> {
                if (call.getName().equals("schedule")) { FakeTask task = new FakeTask(action); tasks.add(task); return task.api; }
                if (call.getReturnType() == Scheduler.TaskBuilder.class) return builder;
                return fallback(call);
            });
        });
        final ProxyServer proxy = proxy(ProxyServer.class, (self, method, args) -> switch (method.getName()) {
            case "getCommandManager" -> commands;
            case "getScheduler" -> scheduler;
            case "getServer" -> Optional.ofNullable(servers.get(((String) args[0]).toLowerCase(Locale.ROOT))).map(server -> server.api);
            default -> fallback(method);
        });
        final Limbo limbo = proxy(Limbo.class, (self, method, args) -> {
            if (method.getName().equals("spawnPlayer")) {
                Player player = (Player) args[0];
                handlers.computeIfAbsent(player.getUniqueId(), ignored -> new ArrayList<>()).add((LimboSessionHandler) args[1]);
                return null;
            }
            if (method.getReturnType() == Limbo.class) return self;
            return fallback(method);
        });
        final VirtualWorld world = proxy(VirtualWorld.class, (self, method, args) -> fallback(method));
        final LimboFactory factory = proxy(LimboFactory.class, (self, method, args) -> switch (method.getName()) {
            case "createVirtualWorld" -> world;
            case "createLimbo" -> limbo;
            default -> fallback(method);
        });
        final GateQueuePlugin plugin;
        final GateService service;

        Harness(String config) {
            plugin = new GateQueuePlugin(proxy, logger, Path.of("/tmp/gatequeue-test"));
            service = new GateService(plugin, proxy, logger, GateConfig.parse(config), factory);
            server("lobby");
        }

        FakePlayer player(String name) { return new FakePlayer(name); }
        FakeServer server(String name) { return servers.computeIfAbsent(name.toLowerCase(Locale.ROOT), ignored -> new FakeServer(name)); }
        void completeSpawn(Player player) {
            FakeLimboPlayer limboPlayer = new FakeLimboPlayer();
            limboPlayers.put(player.getUniqueId(), limboPlayer);
            handlers.get(player.getUniqueId()).getLast().onSpawn(limbo, limboPlayer.api);
        }
        void ping() { if (pingTask == null) { service.start(); pingTask = tasks.getLast(); } pingTask.run(); }
        GateState state() {
            try { Field field = GateService.class.getDeclaredField("state"); field.setAccessible(true); return (GateState) field.get(service); }
            catch (ReflectiveOperationException ex) { throw new AssertionError(ex); }
        }
        GateState.Session session(Player player) { return state().get(player.getUniqueId()); }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (self, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return switch (method.getName()) {
                    case "hashCode" -> System.identityHashCode(self);
                    case "equals" -> self == args[0];
                    case "toString" -> type.getSimpleName() + "@" + System.identityHashCode(self);
                    default -> null;
                };
            }
            return handler.invoke(self, method, args);
        }));
    }

    private static Object fallback(Method method) {
        Class<?> type = method.getReturnType();
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == double.class) return 0.0d;
        if (type == float.class) return 0.0f;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return (char) 0;
        if (type == Optional.class) return Optional.empty();
        if (type == Collection.class || type == List.class) return List.of();
        return null;
    }
}
