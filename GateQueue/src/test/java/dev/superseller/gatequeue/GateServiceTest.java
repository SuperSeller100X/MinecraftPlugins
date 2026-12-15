package dev.superseller.gatequeue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.velocitypowered.api.command.CommandManager;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.event.Continuation;
import com.velocitypowered.api.event.EventManager;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.command.CommandExecuteEvent;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.player.KickedFromServerEvent;
import com.velocitypowered.api.event.player.PlayerChooseInitialServerEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.player.ServerPreConnectEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.permission.Tristate;
import com.velocitypowered.api.plugin.PluginContainer;
import com.velocitypowered.api.plugin.PluginDescription;
import com.velocitypowered.api.plugin.PluginManager;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.server.PingOptions;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.scheduler.Scheduler;
import com.velocitypowered.api.scheduler.TaskStatus;
import java.io.InputStream;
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

    @Test void offlineLobbyNeverBecomesTheInitialServerOrDispatches() {
        Harness h = new Harness("");
        h.server("lobby").online = false;
        FakePlayer p = h.player("ordinary");
        LoginLimboRegisterEvent registration = new LoginLimboRegisterEvent(p.api);
        new GateLoginListener(h.service).login(registration);
        registration.getOnJoinCallbacks().poll().run();
        h.completeSpawn(p.api);
        h.ping();
        h.ping();
        PlayerChooseInitialServerEvent initial = new PlayerChooseInitialServerEvent(p.api, h.server("lobby").api);
        h.service.initial(initial);
        assertTrue(initial.getInitialServer().isEmpty());
        assertTrue(p.disconnects.isEmpty());
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        assertTrue(h.service.inLimbo(p.api));
        assertTrue(h.limboPlayers.get(p.id).targets.isEmpty());
        assertTrue(h.infos.stream().anyMatch(message -> message.contains("ordinary registered")));
        assertTrue(h.infos.stream().anyMatch(message -> message.contains("ordinary spawned in virtual limbo")));
        assertTrue(h.infos.stream().anyMatch(message -> message.contains("lobby") && message.contains("cleared Velocity's selection")));
        assertEquals(1, h.infos.stream().filter(message -> message.contains("backend lobby is OFFLINE")).count());
    }

    @Test void newlySpawnedPlayerRefreshesAStaleAvailableLobbyBeforeHandoff() {
        Harness h = new Harness("");
        h.ping();
        assertEquals(1, h.server("lobby").pings.size());
        h.server("lobby").online = false;
        FakePlayer p = h.player("ordinary");
        h.service.register(p.api);
        h.service.spawn(p.api);
        h.completeSpawn(p.api);
        assertEquals(2, h.server("lobby").pings.size());
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        assertTrue(h.limboPlayers.get(p.id).targets.isEmpty());
        assertTrue(p.disconnects.isEmpty());
        assertTrue(h.infos.stream().anyMatch(message -> message.contains("backend lobby is AVAILABLE")));
        assertTrue(h.infos.stream().anyMatch(message -> message.contains("backend lobby is RESTARTING")));
    }

    @Test void failedInitialHandoffReturnsToVirtualLimboWithoutVelocityDisconnect() {
        Harness h = new Harness("");
        FakePlayer p = h.player("ordinary");
        LoginLimboRegisterEvent registration = new LoginLimboRegisterEvent(p.api);
        new GateLoginListener(h.service).login(registration);
        registration.getOnJoinCallbacks().poll().run();
        h.completeSpawn(p.api);
        h.ping();
        assertEquals(GateState.State.TRANSFERRING, h.session(p.api).state);
        assertEquals(1, h.limboPlayers.get(p.id).targets.size());
        PlayerChooseInitialServerEvent initial = new PlayerChooseInitialServerEvent(p.api, h.server("lobby").api);
        h.service.initial(initial);
        assertSame(h.server("lobby").api, initial.getInitialServer().orElseThrow());
        ServerPreConnectEvent pre = new ServerPreConnectEvent(p.api, h.server("lobby").api, null);
        h.service.preConnect(pre);
        assertTrue(pre.getResult().isAllowed());
        h.server("lobby").online = false;
        KickedFromServerEvent kick = new KickedFromServerEvent(p.api, h.server("lobby").api, null, false,
                KickedFromServerEvent.DisconnectPlayer.create(Component.text("Unable to connect you to lobby.")));
        assertTrue(registration.getOnKickCallback().apply(kick));
        assertTrue(registration.getOnKickCallback().apply(kick));
        assertEquals(2, h.handlers.get(p.id).size());
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        assertEquals(1, h.state().position(p.id));
        assertTrue(p.disconnects.isEmpty());
        h.completeSpawn(p.api);
        h.ping();
        assertTrue(h.limboPlayers.get(p.id).targets.isEmpty());
        assertTrue(h.service.inLimbo(p.api));
        assertTrue(h.infos.stream().anyMatch(message -> message.contains("handled a failure for lobby")));
        h.server("lobby").online = true;
        h.ping();
        assertEquals(GateState.State.TRANSFERRING, h.session(p.api).state);
        assertEquals(1, h.limboPlayers.get(p.id).targets.size());
    }

    @Test void serverCommandFromAdmittedLobbyAllowsConfiguredAndUnlistedRegisteredTargets() throws Exception {
        Harness h = new Harness("[general]\nqueue-servers = [\"lobby\", \"backup\"]");
        h.server("backup"); h.server("survival");
        FakePlayer p = h.player("ordinary");
        admit(h, p);
        Field serviceField = GateQueuePlugin.class.getDeclaredField("service"); serviceField.setAccessible(true);
        serviceField.set(h.plugin, h.service);

        CommandExecuteEvent allowed = new CommandExecuteEvent(p.api, "server backup");
        h.plugin.command(allowed);
        assertTrue(allowed.getResult().isAllowed());
        assertEquals("server backup", allowed.getResult().getCommand().orElseThrow());
        CommandExecuteEvent alias = new CommandExecuteEvent(p.api, "minecraft:server backup");
        h.plugin.command(alias);
        assertTrue(alias.getResult().isAllowed());
        assertEquals("server backup", alias.getResult().getCommand().orElseThrow());
        assertTrue(p.messages.isEmpty());
        ServerPreConnectEvent pre = new ServerPreConnectEvent(p.api, h.server("backup").api, h.server("lobby").api);
        h.service.preConnect(pre);
        assertTrue(pre.getResult().isAllowed());
        assertTrue(h.session(p.api).manualSwitch);
        assertTrue(h.session(p.api).tokenConsumed);
        p.current = h.server("backup").api;
        h.service.connected(new ServerConnectedEvent(p.api, h.server("backup").api, h.server("lobby").api));
        assertEquals(GateState.State.ADMITTED, h.session(p.api).state);
        assertEquals("backup", h.session(p.api).admittedDestination);

        CommandExecuteEvent unlisted = new CommandExecuteEvent(p.api, "velocity:server survival");
        h.plugin.command(unlisted);
        assertTrue(unlisted.getResult().isAllowed());
        assertEquals("server survival", unlisted.getResult().getCommand().orElseThrow());
        assertTrue(p.messages.isEmpty());
        ServerPreConnectEvent survival = new ServerPreConnectEvent(p.api, h.server("survival").api, h.server("backup").api);
        h.service.preConnect(survival);
        assertTrue(survival.getResult().isAllowed());
        assertSame(h.server("survival").api, survival.getResult().getServer().orElseThrow());
        assertTrue(h.session(p.api).manualSwitch);
        assertTrue(h.session(p.api).tokenConsumed);
        p.current = h.server("survival").api;
        h.service.connected(new ServerConnectedEvent(p.api, h.server("survival").api, h.server("backup").api));
        assertEquals(GateState.State.ADMITTED, h.session(p.api).state);
        assertEquals("survival", h.session(p.api).admittedDestination);
        assertFalse(h.service.inLimbo(p.api));
        assertTrue(p.disconnects.isEmpty());
        assertTrue(p.messages.isEmpty());

        CommandExecuteEvent back = new CommandExecuteEvent(p.api, "gatequeue:server lobby");
        h.plugin.command(back);
        assertTrue(back.getResult().isAllowed());
        assertEquals("server lobby", back.getResult().getCommand().orElseThrow());
        h.service.preConnect(new ServerPreConnectEvent(p.api, h.server("lobby").api, h.server("survival").api));
        p.current = h.server("lobby").api;
        h.service.connected(new ServerConnectedEvent(p.api, h.server("lobby").api, h.server("survival").api));
        assertEquals("lobby", h.session(p.api).admittedDestination);
    }

    @Test void serverCommandListsQueueDestinationsAndDoesNotBypassTheQueue() throws Exception {
        Harness h = new Harness("[general]\nqueue-servers = [\"lobby\", \"backup\"]");
        h.server("backup"); h.server("survival");
        FakePlayer p = h.player("ordinary");
        h.service.register(p.api); h.service.spawn(p.api); h.completeSpawn(p.api);
        Field serviceField = GateQueuePlugin.class.getDeclaredField("service"); serviceField.setAccessible(true);
        serviceField.set(h.plugin, h.service);
        CommandExecuteEvent list = new CommandExecuteEvent(p.api, "minecraft:server");
        h.plugin.command(list);
        assertFalse(list.getResult().isAllowed());
        assertTrue(p.messages.stream().anyMatch(message -> PlainTextComponentSerializer.plainText().serialize(message).equals("Queue destinations: lobby, backup")));
        CommandExecuteEvent queued = new CommandExecuteEvent(p.api, "server lobby");
        h.plugin.command(queued);
        assertFalse(queued.getResult().isAllowed());
        CommandExecuteEvent unlisted = new CommandExecuteEvent(p.api, "server survival");
        h.plugin.command(unlisted);
        assertFalse(unlisted.getResult().isAllowed());
        assertTrue(p.messages.stream().anyMatch(message -> PlainTextComponentSerializer.plainText().serialize(message).contains("Use /queue")));
        CommandExecuteEvent missing = new CommandExecuteEvent(p.api, "server missing");
        h.plugin.command(missing);
        assertFalse(missing.getResult().isAllowed());
        assertTrue(p.messages.stream().anyMatch(message -> PlainTextComponentSerializer.plainText().serialize(message).contains("Could not connect to missing")));
        h.handlers.get(p.id).getLast().onChat("/server survival");
        ServerPreConnectEvent bypass = new ServerPreConnectEvent(p.api, h.server("backup").api, null);
        h.service.preConnect(bypass);
        assertFalse(bypass.getResult().isAllowed());
        ServerPreConnectEvent survival = new ServerPreConnectEvent(p.api, h.server("survival").api, null);
        h.service.preConnect(survival);
        assertFalse(survival.getResult().isAllowed());
        h.service.connected(new ServerConnectedEvent(p.api, h.server("survival").api, null));
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        assertTrue(h.service.inLimbo(p.api));
        assertTrue(h.limboPlayers.get(p.id).targets.isEmpty());
        assertEquals(2, h.handlers.get(p.id).size());
        assertTrue(p.disconnects.isEmpty());
    }

    @Test void admittedListingUsesVelocityAndUnregisteredServersReportUnavailable() throws Exception {
        Harness h = new Harness("[general]\nqueue-servers = [\"lobby\", \"backup\"]");
        h.server("survival");
        FakePlayer p = h.player("ordinary");
        admit(h, p);
        Field serviceField = GateQueuePlugin.class.getDeclaredField("service"); serviceField.setAccessible(true);
        serviceField.set(h.plugin, h.service);
        CommandExecuteEvent list = new CommandExecuteEvent(p.api, "server");
        h.plugin.command(list);
        assertTrue(list.getResult().isAllowed());
        assertEquals("server", list.getResult().getCommand().orElseThrow());
        assertTrue(p.messages.isEmpty());
        assertTrue(h.proxy.getAllServers().stream().anyMatch(server -> server.getServerInfo().getName().equals("survival")));
        CommandExecuteEvent alias = new CommandExecuteEvent(p.api, "minecraft:server");
        h.plugin.command(alias);
        assertTrue(alias.getResult().isAllowed());
        assertEquals("server", alias.getResult().getCommand().orElseThrow());
        CommandExecuteEvent missing = new CommandExecuteEvent(p.api, "server backup");
        h.plugin.command(missing);
        assertFalse(missing.getResult().isAllowed());
        assertTrue(p.messages.stream().anyMatch(message -> PlainTextComponentSerializer.plainText().serialize(message).contains("Could not connect to backup")));
        CommandExecuteEvent unknown = new CommandExecuteEvent(p.api, "velocity:server missing");
        h.plugin.command(unknown);
        assertFalse(unknown.getResult().isAllowed());
        assertTrue(p.messages.stream().anyMatch(message -> PlainTextComponentSerializer.plainText().serialize(message).contains("Could not connect to missing")));
        assertFalse(p.messages.stream().anyMatch(message -> PlainTextComponentSerializer.plainText().serialize(message).contains("does not allow")));
        FakeServer unregistered = new FakeServer("unregistered");
        ServerPreConnectEvent direct = new ServerPreConnectEvent(p.api, unregistered.api, h.server("lobby").api);
        h.service.preConnect(direct);
        assertFalse(direct.getResult().isAllowed());
        assertTrue(p.messages.stream().anyMatch(message -> PlainTextComponentSerializer.plainText().serialize(message).contains("Could not connect to unregistered")));
        assertEquals(GateState.State.ADMITTED, h.session(p.api).state);
    }

    @Test void velocityStillControlsPermissionsForAdmittedPlayers() throws Exception {
        Harness h = new Harness("");
        h.server("survival");
        FakePlayer p = h.player("ordinary");
        p.serverPermission = Tristate.FALSE;
        admit(h, p);
        Field serviceField = GateQueuePlugin.class.getDeclaredField("service"); serviceField.setAccessible(true);
        serviceField.set(h.plugin, h.service);
        CommandExecuteEvent existing = new CommandExecuteEvent(p.api, "server survival");
        h.plugin.command(existing);
        assertTrue(existing.getResult().isAllowed());
        assertEquals("server survival", existing.getResult().getCommand().orElseThrow());
        CommandExecuteEvent missing = new CommandExecuteEvent(p.api, "server missing");
        h.plugin.command(missing);
        assertTrue(missing.getResult().isAllowed());
        assertEquals("server missing", missing.getResult().getCommand().orElseThrow());
        assertTrue(p.messages.isEmpty());
    }

    @Test void failedVoluntarySwitchKeepsPlayerOnLobbyAndReportsFailure() throws Exception {
        Harness h = new Harness("[general]\nqueue-servers = [\"lobby\", \"backup\"]");
        h.server("backup");
        FakePlayer p = h.player("ordinary");
        admit(h, p);
        Field serviceField = GateQueuePlugin.class.getDeclaredField("service"); serviceField.setAccessible(true);
        serviceField.set(h.plugin, h.service);
        ServerPreConnectEvent pre = new ServerPreConnectEvent(p.api, h.server("backup").api, h.server("lobby").api);
        h.service.preConnect(pre);
        assertTrue(pre.getResult().isAllowed());
        KickedFromServerEvent kick = new KickedFromServerEvent(p.api, h.server("backup").api, null, true,
                KickedFromServerEvent.Notify.create(Component.text("fallback")));
        assertFalse(h.service.kick(kick));
        assertFalse(h.service.kick(kick));
        assertTrue(h.service.notifiedKick(kick));
        assertNull(h.plugin.kicked(kick));
        assertTrue(kick.getResult() instanceof KickedFromServerEvent.Notify);
        assertEquals("Could not connect to backup. Please try again later.",
                PlainTextComponentSerializer.plainText().serialize(((KickedFromServerEvent.Notify) kick.getResult()).getMessageComponent()));
        assertEquals(GateState.State.ADMITTED, h.session(p.api).state);
        assertEquals("lobby", h.session(p.api).admittedDestination);
        assertEquals(1, h.handlers.get(p.id).size());
        assertTrue(p.disconnects.isEmpty());
        assertTrue(p.messages.isEmpty());
    }

    @Test void failedUnlistedVoluntarySwitchRetainsCurrentBackendAndLaterKickRequeues() {
        Harness h = new Harness("");
        h.server("survival");
        FakePlayer p = h.player("ordinary");
        admit(h, p);
        ServerPreConnectEvent pre = new ServerPreConnectEvent(p.api, h.server("survival").api, h.server("lobby").api);
        h.service.preConnect(pre);
        assertTrue(pre.getResult().isAllowed());
        KickedFromServerEvent kick = new KickedFromServerEvent(p.api, h.server("survival").api, null, true,
                KickedFromServerEvent.Notify.create(Component.text("fallback")));
        assertFalse(h.service.kick(kick));
        assertTrue(h.service.notifiedKick(kick));
        assertEquals("Could not connect to survival. Please try again later.",
                PlainTextComponentSerializer.plainText().serialize(((KickedFromServerEvent.Notify) kick.getResult()).getMessageComponent()));
        assertEquals(GateState.State.ADMITTED, h.session(p.api).state);
        assertEquals("lobby", h.session(p.api).admittedDestination);
        assertSame(h.server("lobby").api, p.current);
        assertTrue(p.disconnects.isEmpty());
        assertEquals(1, h.handlers.get(p.id).size());
        assertFalse(h.infos.stream().anyMatch(message -> message.contains("backend survival")));

        KickedFromServerEvent current = new KickedFromServerEvent(p.api, h.server("lobby").api, null, false,
                KickedFromServerEvent.DisconnectPlayer.create(Component.text("fallback")));
        assertTrue(h.service.kick(current));
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        assertEquals(1, h.state().position(p.id));
        assertEquals(2, h.handlers.get(p.id).size());
    }

    @Test void lossOfUnlistedCurrentBackendRequeuesToConfiguredEntryDestinations() {
        Harness h = new Harness("");
        h.server("survival");
        FakePlayer p = h.player("ordinary");
        admit(h, p);
        h.service.preConnect(new ServerPreConnectEvent(p.api, h.server("survival").api, h.server("lobby").api));
        p.current = h.server("survival").api;
        h.service.connected(new ServerConnectedEvent(p.api, h.server("survival").api, h.server("lobby").api));
        KickedFromServerEvent current = new KickedFromServerEvent(p.api, h.server("survival").api, null, false,
                KickedFromServerEvent.DisconnectPlayer.create(Component.text("fallback")));
        assertTrue(h.service.kick(current));
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        assertEquals(1, h.state().position(p.id));
        assertEquals(2, h.handlers.get(p.id).size());
        h.completeSpawn(p.api); h.ping();
        assertEquals(GateState.State.TRANSFERRING, h.session(p.api).state);
        assertEquals("lobby", h.session(p.api).destination);
        assertFalse(h.session(p.api).manualSwitch);
        assertFalse(h.infos.stream().anyMatch(message -> message.contains("backend survival")));
    }

    @Test void tokenlessConnectedEventsCannotBypassTheGateEvenForRegisteredUnlistedServers() {
        Harness h = new Harness("");
        FakePlayer p = h.player("ordinary");
        h.server("survival");
        admit(h, p);
        h.service.connected(new ServerConnectedEvent(p.api, h.server("survival").api, h.server("lobby").api));
        assertEquals(1, p.disconnects.size());
        assertFalse(h.service.owns(p.api));

        FakePlayer q = h.player("second");
        admit(h, q);
        h.service.preConnect(new ServerPreConnectEvent(q.api, h.server("survival").api, h.server("lobby").api));
        h.service.connected(new ServerConnectedEvent(q.api, h.server("lobby").api, h.server("survival").api));
        assertEquals(GateState.State.ADMITTED, h.session(q.api).state);
        assertEquals("lobby", h.session(q.api).admittedDestination);
        assertTrue(q.disconnects.isEmpty());
        h.service.preConnect(new ServerPreConnectEvent(q.api, h.server("survival").api, h.server("lobby").api));
        h.service.connected(new ServerConnectedEvent(q.api, h.server("rogue").api, h.server("lobby").api));
        assertEquals(1, q.disconnects.size());
        assertFalse(h.service.owns(q.api));
    }

    @Test void manualTargetDisappearingKeepsThePreviouslyAdmittedBackend() {
        Harness h = new Harness("");
        FakePlayer p = h.player("ordinary");
        FakeServer survival = h.server("survival");
        admit(h, p);
        assertNotNull(h.state().authorizeSwitch(p.id, "survival"));
        h.servers.remove("survival");
        ServerPreConnectEvent pre = new ServerPreConnectEvent(p.api, survival.api, h.server("lobby").api);
        h.service.preConnect(pre);
        assertFalse(pre.getResult().isAllowed());
        assertEquals(GateState.State.ADMITTED, h.session(p.api).state);
        assertEquals("lobby", h.session(p.api).admittedDestination);
        assertSame(h.server("lobby").api, p.current);
        assertTrue(p.messages.stream().anyMatch(message -> PlainTextComponentSerializer.plainText().serialize(message).contains("Could not connect to survival")));
        assertTrue(p.disconnects.isEmpty());
        assertEquals(1, h.handlers.get(p.id).size());
    }

    @Test void initialEventAllowsOnlyAValidRegisteredManualHandoffAfterAdmission() {
        Harness h = new Harness("");
        FakePlayer p = h.player("ordinary");
        h.server("survival");
        admit(h, p);
        assertNotNull(h.state().authorizeSwitch(p.id, "survival"));
        PlayerChooseInitialServerEvent event = new PlayerChooseInitialServerEvent(p.api, h.server("lobby").api);
        h.service.initial(event);
        assertSame(h.server("survival").api, event.getInitialServer().orElseThrow());
        assertTrue(p.disconnects.isEmpty());
        assertTrue(h.state().matchesToken(p.id, "survival"));
    }

    @Test void currentBackendKickDuringSwitchRequeuesInsteadOfNotifying() {
        Harness h = new Harness("[general]\nqueue-servers = [\"lobby\", \"backup\"]");
        h.server("backup");
        FakePlayer p = h.player("ordinary");
        admit(h, p);
        h.service.preConnect(new ServerPreConnectEvent(p.api, h.server("backup").api, h.server("lobby").api));
        KickedFromServerEvent kick = new KickedFromServerEvent(p.api, h.server("lobby").api, null, false,
                KickedFromServerEvent.DisconnectPlayer.create(Component.text("fallback")));
        assertTrue(h.service.kick(kick));
        assertFalse(h.service.notifiedKick(kick));
        assertEquals(GateState.State.QUEUED, h.session(p.api).state);
        assertEquals(1, h.state().position(p.id));
        assertEquals(2, h.handlers.get(p.id).size());
    }

    @Test void missingRuntimeAndInvalidHandoffFailClosed() {
        Harness h = new Harness("");
        FakePlayer p = h.player("ordinary");
        PlayerChooseInitialServerEvent missing = new PlayerChooseInitialServerEvent(p.api, h.server("lobby").api);
        h.service.initial(missing);
        assertTrue(missing.getInitialServer().isEmpty());
        assertEquals(1, p.disconnects.size());
        assertTrue(h.warnings.stream().anyMatch(message -> message.contains("no LimboAPI login session was registered")));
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
        GateQueuePlugin plugin = new GateQueuePlugin(h.proxy, h.logger, directory.resolve("gatequeue"));
        assertEntrypointClosed(h, plugin);
        plugin.initialize(new ProxyInitializeEvent());
        assertEntrypointClosed(h, plugin);
        assertTrue(h.errors.stream().anyMatch(message -> message.contains("Velocity did not register plugin ID 'limboapi'")
                && message.contains("compatible LimboAPI 1.2.0 JAR") && message.contains(directory.toString())));
        assertTrue(h.failures.isEmpty());
        assertTrue(h.listeners.isEmpty());
    }

    @Test void entrypointReportsRegisteredPluginWithoutInstance(@TempDir Path directory) {
        Harness h = new Harness("");
        h.containerPresent = true;
        GateQueuePlugin plugin = new GateQueuePlugin(h.proxy, h.logger, directory);
        plugin.initialize(new ProxyInitializeEvent());
        assertEntrypointClosed(h, plugin);
        assertTrue(h.errors.stream().anyMatch(message -> message.contains("without an instance")
                && message.contains("1.2.0") && message.contains("limboapi-1.2.0.jar")));
        assertTrue(h.listeners.isEmpty());
    }

    @Test void entrypointReportsIncompatibleInstanceSeparately(@TempDir Path directory) {
        Harness h = new Harness("");
        h.containerPresent = true;
        h.limboInstance = new Object();
        h.version = "0.9";
        h.source = Path.of("plugins", "wrong.jar");
        GateQueuePlugin plugin = new GateQueuePlugin(h.proxy, h.logger, directory);
        plugin.initialize(new ProxyInitializeEvent());
        assertEntrypointClosed(h, plugin);
        assertTrue(h.errors.stream().anyMatch(message -> message.contains("java.lang.Object")
                && message.contains("compatible LimboFactory") && message.contains("0.9") && message.contains("wrong.jar")));
        assertTrue(h.listeners.isEmpty());
    }

    @Test void entrypointPreservesFactoryExceptionsAndLinkageErrors(@TempDir Path directory) {
        for (Throwable failure : List.of(new IllegalStateException("factory failed"), new NoClassDefFoundError("missing API class"))) {
            Harness h = new Harness("");
            h.containerPresent = true;
            h.limboInstance = h.factory;
            h.factoryFailure = failure;
            GateQueuePlugin plugin = new GateQueuePlugin(h.proxy, h.logger, directory);
            plugin.initialize(new ProxyInitializeEvent());
            assertEntrypointClosed(h, plugin);
            assertTrue(h.errors.stream().anyMatch(message -> message.contains("could not initialize") && message.contains("cause below")));
            assertSame(failure, h.failures.getFirst());
            assertTrue(h.listeners.isEmpty());
        }
    }

    @Test void entrypointDisposesPartiallyConfiguredLimbo(@TempDir Path directory) {
        Harness h = new Harness("");
        h.containerPresent = true;
        h.limboInstance = h.factory;
        h.setupFailure = new IllegalStateException("setName failed");
        GateQueuePlugin plugin = new GateQueuePlugin(h.proxy, h.logger, directory);
        plugin.initialize(new ProxyInitializeEvent());
        assertEntrypointClosed(h, plugin);
        assertTrue(h.disposed);
        assertSame(h.setupFailure, h.failures.getFirst());
        assertTrue(h.listeners.isEmpty());
    }

    @Test void entrypointDoesNotPublishServiceIfSchedulingFails(@TempDir Path directory) {
        Harness h = new Harness("");
        h.containerPresent = true;
        h.limboInstance = h.factory;
        h.schedulingFailure = new IllegalStateException("scheduler failed");
        GateQueuePlugin plugin = new GateQueuePlugin(h.proxy, h.logger, directory);
        plugin.initialize(new ProxyInitializeEvent());
        assertEntrypointClosed(h, plugin);
        assertTrue(h.disposed);
        assertSame(h.schedulingFailure, h.failures.getFirst());
        assertTrue(h.listeners.isEmpty());
    }

    @Test void entrypointCleansUpIfLoginListenerRegistrationFails(@TempDir Path directory) {
        Harness h = new Harness("");
        h.containerPresent = true;
        h.limboInstance = h.factory;
        h.listenerFailure = new IllegalStateException("listener failed");
        GateQueuePlugin plugin = new GateQueuePlugin(h.proxy, h.logger, directory);
        plugin.initialize(new ProxyInitializeEvent());
        assertEntrypointClosed(h, plugin);
        assertTrue(h.disposed);
        assertSame(h.listenerFailure, h.failures.getFirst());
        assertTrue(h.listeners.isEmpty());
        assertEquals(TaskStatus.CANCELLED, h.tasks.getFirst().status);
    }

    @Test void entrypointStartsOnceWithCompatibleFactory(@TempDir Path directory) {
        Harness h = new Harness("");
        h.server("lobby").online = false;
        h.containerPresent = true;
        h.limboInstance = h.factory;
        GateQueuePlugin plugin = new GateQueuePlugin(h.proxy, h.logger, directory);
        plugin.initialize(new ProxyInitializeEvent());
        plugin.initialize(new ProxyInitializeEvent());
        assertTrue(h.errors.isEmpty());
        assertEquals(2, h.commandsRegistered.size());
        assertEquals(1, h.tasks.size());
        assertEquals(1, h.listeners.size());
        assertTrue(h.listeners.getFirst() instanceof GateLoginListener);
        assertEquals(1, h.infos.stream().filter(message -> message.contains("found LimboAPI")).count());
        FakePlayer p = h.player("ordinary");
        LoginLimboRegisterEvent registration = new LoginLimboRegisterEvent(p.api);
        ((GateLoginListener) h.listeners.getFirst()).login(registration);
        registration.getOnJoinCallbacks().poll().run();
        h.completeSpawn(p.api);
        PlayerChooseInitialServerEvent initial = new PlayerChooseInitialServerEvent(p.api, h.server("lobby").api);
        plugin.initial(initial);
        assertTrue(initial.getInitialServer().isEmpty());
        assertTrue(p.disconnects.isEmpty());
        assertFalse(p.titles.isEmpty());
    }

    @Test void entrypointStartupPriorityFollowsLimboApiHooks() throws Exception {
        Subscribe subscription = GateQueuePlugin.class.getMethod("initialize", ProxyInitializeEvent.class).getAnnotation(Subscribe.class);
        assertEquals(Short.MIN_VALUE, subscription.priority());
        assertFalse(subscription.async());
    }

    @Test void entrypointCanLoadWhenLimboApiClassesAreAbsent(@TempDir Path directory) throws Exception {
        Harness h = new Harness("");
        ClassLoader parent = GateQueuePlugin.class.getClassLoader();
        ClassLoader isolated = new ClassLoader(parent) {
            @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("net.elytrium.limboapi.")) throw new ClassNotFoundException(name);
                if (!name.startsWith("dev.superseller.gatequeue.")) return super.loadClass(name, resolve);
                synchronized (getClassLoadingLock(name)) {
                    Class<?> loaded = findLoadedClass(name);
                    if (loaded == null) {
                        String path = name.replace('.', '/') + ".class";
                        try (InputStream input = parent.getResourceAsStream(path)) {
                            if (input == null) throw new ClassNotFoundException(name);
                            byte[] bytes = input.readAllBytes();
                            loaded = defineClass(name, bytes, 0, bytes.length);
                        } catch (java.io.IOException ex) { throw new ClassNotFoundException(name, ex); }
                    }
                    if (resolve) resolveClass(loaded);
                    return loaded;
                }
            }
        };
        assertThrows(ClassNotFoundException.class, () -> isolated.loadClass("net.elytrium.limboapi.api.LimboFactory"));
        Class<?> entrypoint = isolated.loadClass(GateQueuePlugin.class.getName());
        Object plugin = entrypoint.getConstructor(ProxyServer.class, Logger.class, Path.class).newInstance(h.proxy, h.logger, directory);
        entrypoint.getMethod("initialize", ProxyInitializeEvent.class).invoke(plugin, new ProxyInitializeEvent());
        FakePlayer p = h.player("ordinary");
        PlayerChooseInitialServerEvent event = new PlayerChooseInitialServerEvent(p.api, h.server("lobby").api);
        entrypoint.getMethod("initial", PlayerChooseInitialServerEvent.class).invoke(plugin, event);
        assertTrue(event.getInitialServer().isEmpty());
        assertEquals(1, p.disconnects.size());
        assertTrue(h.errors.stream().anyMatch(message -> message.contains("Velocity did not register plugin ID 'limboapi'")));
    }

    private static void admit(Harness h, FakePlayer player) {
        h.service.register(player.api); h.service.spawn(player.api); h.completeSpawn(player.api); h.ping();
        h.service.preConnect(new ServerPreConnectEvent(player.api, h.server("lobby").api, null));
        player.current = h.server("lobby").api;
        h.service.connected(new ServerConnectedEvent(player.api, h.server("lobby").api, null));
    }

    private static void assertEntrypointClosed(Harness h, GateQueuePlugin plugin) {
        FakePlayer p = h.player("ordinary");
        PlayerChooseInitialServerEvent initial = new PlayerChooseInitialServerEvent(p.api, h.server("lobby").api);
        plugin.initial(initial);
        assertTrue(initial.getInitialServer().isEmpty()); assertEquals(1, p.disconnects.size());
        ServerPreConnectEvent pre = new ServerPreConnectEvent(p.api, h.servers.get("lobby").api, null);
        plugin.preConnect(pre); assertFalse(pre.getResult().isAllowed());
        CommandExecuteEvent command = new CommandExecuteEvent(p.api, "server lobby");
        plugin.command(command); assertFalse(command.getResult().isAllowed());
        assertTrue(p.messages.stream().anyMatch(message -> PlainTextComponentSerializer.plainText().serialize(message).contains("gate is unavailable")));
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
        final List<Component> messages = new ArrayList<>();
        RegisteredServer current;
        Tristate serverPermission = Tristate.UNDEFINED;
        final Player api;
        FakePlayer(String name) {
            this.name = name;
            this.api = proxy(Player.class, (self, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getUsername" -> name;
                case "getPermissionValue" -> "velocity.command.server".equals(args[0]) ? serverPermission : Tristate.UNDEFINED;
                case "getCurrentServer" -> current == null ? Optional.empty() : Optional.of(connection(current));
                case "disconnect" -> { disconnects.add((Component) args[0]); yield null; }
                case "showTitle" -> { if (args[0] instanceof Title title) titles.add(title); yield null; }
                case "sendActionBar" -> { actions.add((Component) args[0]); yield null; }
                case "sendMessage" -> { if (args[0] instanceof Component message) messages.add(message); yield null; }
                default -> fallback(method);
            });
        }
        private static ServerConnection connection(RegisteredServer server) {
            return proxy(ServerConnection.class, (self, method, args) -> switch (method.getName()) {
                case "getServer" -> server;
                case "getServerInfo" -> server.getServerInfo();
                default -> fallback(method);
            });
        }
    }

    private static final class FakeServer {
        final String name;
        final RegisteredServer api;
        final List<PingOptions> pings = new ArrayList<>();
        boolean online = true;
        FakeServer(String name) {
            this.name = name;
            ServerInfo info = new ServerInfo(name, new InetSocketAddress("127.0.0.1", 25565));
            ServerPing ping = ServerPing.builder().description(Component.text(name)).onlinePlayers(0).maximumPlayers(20).build();
            this.api = proxy(RegisteredServer.class, (self, method, args) -> switch (method.getName()) {
                case "getServerInfo" -> info;
                case "getPlayersConnected" -> List.of();
                case "ping" -> {
                    if (args != null && args.length > 0) pings.add((PingOptions) args[0]);
                    yield online ? CompletableFuture.completedFuture(ping) : CompletableFuture.failedFuture(new java.io.IOException("offline"));
                }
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
        final List<String> errors = new ArrayList<>();
        final List<String> infos = new ArrayList<>();
        final List<String> warnings = new ArrayList<>();
        final List<Throwable> failures = new ArrayList<>();
        final List<Object> listeners = new ArrayList<>();
        final List<String> commandsRegistered = new ArrayList<>();
        boolean containerPresent;
        Object limboInstance;
        String version = "1.2.0";
        Path source = Path.of("plugins", "limboapi-1.2.0.jar");
        Throwable factoryFailure;
        Throwable setupFailure;
        Throwable schedulingFailure;
        Throwable listenerFailure;
        boolean disposed;
        FakeTask pingTask;
        final Logger logger = proxy(Logger.class, (self, method, args) -> {
            if (method.getName().equals("error") || method.getName().equals("warn") || method.getName().equals("info")) {
                StringBuilder text = new StringBuilder(String.valueOf(args[0]));
                for (int i = 1; i < args.length; i++) {
                    Object[] values = args[i] instanceof Object[] array ? array : new Object[] {args[i]};
                    for (Object value : values) {
                        if (value instanceof Throwable failure) failures.add(failure);
                        else {
                            int placeholder = text.indexOf("{}");
                            if (placeholder >= 0) text.replace(placeholder, placeholder + 2, String.valueOf(value));
                            else text.append(' ').append(value);
                        }
                    }
                }
                switch (method.getName()) {
                    case "error" -> errors.add(text.toString());
                    case "warn" -> warnings.add(text.toString());
                    default -> infos.add(text.toString());
                }
            }
            return fallback(method);
        });
        final PluginDescription description = proxy(PluginDescription.class, (self, method, args) -> switch (method.getName()) {
            case "getVersion" -> Optional.ofNullable(version);
            case "getSource" -> Optional.ofNullable(source);
            default -> fallback(method);
        });
        final PluginContainer container = proxy(PluginContainer.class, (self, method, args) -> switch (method.getName()) {
            case "getDescription" -> description;
            case "getInstance" -> Optional.ofNullable(limboInstance);
            default -> fallback(method);
        });
        final PluginManager plugins = proxy(PluginManager.class, (self, method, args) -> {
            if (method.getName().equals("getPlugin") && "limboapi".equals(args[0]) && containerPresent) return Optional.of(container);
            return fallback(method);
        });
        final EventManager events = proxy(EventManager.class, (self, method, args) -> {
            if (method.getName().equals("register")) {
                listeners.add(args[1]);
                if (listenerFailure instanceof RuntimeException runtime) throw runtime;
                if (listenerFailure instanceof LinkageError linkage) throw linkage;
            } else if (method.getName().equals("unregisterListener")) listeners.remove(args[1]);
            return fallback(method);
        });
        final CommandMeta meta = proxy(CommandMeta.class, (self, method, args) -> fallback(method));
        final CommandManager commands = proxy(CommandManager.class, (self, method, args) -> {
            if (method.getName().equals("metaBuilder")) {
                return proxy(CommandMeta.Builder.class, (builder, call, values) -> {
                    if (call.getName().equals("build")) return meta;
                    if (call.getReturnType() == CommandMeta.Builder.class) return builder;
                    return fallback(call);
                });
            }
            if (method.getName().equals("register")) commandsRegistered.add("registered");
            return fallback(method);
        });
        final Scheduler scheduler = proxy(Scheduler.class, (self, method, args) -> {
            if (!method.getName().equals("buildTask")) return fallback(method);
            Runnable action = (Runnable) args[1];
            return proxy(Scheduler.TaskBuilder.class, (builder, call, values) -> {
                if (call.getName().equals("schedule")) {
                    if (schedulingFailure instanceof RuntimeException runtime) throw runtime;
                    if (schedulingFailure instanceof LinkageError linkage) throw linkage;
                    FakeTask task = new FakeTask(action); tasks.add(task); return task.api;
                }
                if (call.getReturnType() == Scheduler.TaskBuilder.class) return builder;
                return fallback(call);
            });
        });
        final ProxyServer proxy = proxy(ProxyServer.class, (self, method, args) -> switch (method.getName()) {
            case "getCommandManager" -> commands;
            case "getScheduler" -> scheduler;
            case "getPluginManager" -> plugins;
            case "getEventManager" -> events;
            case "getServer" -> Optional.ofNullable(servers.get(((String) args[0]).toLowerCase(Locale.ROOT))).map(server -> server.api);
            case "getAllServers" -> servers.values().stream().map(server -> server.api).toList();
            default -> fallback(method);
        });
        final Limbo limbo = proxy(Limbo.class, (self, method, args) -> {
            if (method.getName().equals("spawnPlayer")) {
                Player player = (Player) args[0];
                handlers.computeIfAbsent(player.getUniqueId(), ignored -> new ArrayList<>()).add((LimboSessionHandler) args[1]);
                return null;
            }
            if (method.getName().equals("setName") && setupFailure != null) {
                if (setupFailure instanceof RuntimeException runtime) throw runtime;
                if (setupFailure instanceof LinkageError linkage) throw linkage;
            }
            if (method.getName().equals("dispose")) disposed = true;
            if (method.getReturnType() == Limbo.class) return self;
            return fallback(method);
        });
        final VirtualWorld world = proxy(VirtualWorld.class, (self, method, args) -> fallback(method));
        final LimboFactory factory = proxy(LimboFactory.class, (self, method, args) -> switch (method.getName()) {
            case "createVirtualWorld" -> world;
            case "createLimbo" -> {
                if (factoryFailure instanceof RuntimeException runtime) throw runtime;
                if (factoryFailure instanceof LinkageError linkage) throw linkage;
                yield limbo;
            }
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
