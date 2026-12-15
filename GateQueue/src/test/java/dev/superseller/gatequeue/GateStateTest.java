package dev.superseller.gatequeue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class GateStateTest {
    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID C = UUID.fromString("00000000-0000-0000-0000-000000000003");

    private static final class Clock implements java.util.function.LongSupplier {
        long now;
        @Override public long getAsLong() { return now; }
        void seconds(long seconds) { now += TimeUnit.SECONDS.toNanos(seconds); }
    }

    @Test void fifoIsStableAndHandoffIsSingleUse() {
        Clock clock = new Clock();
        GateState state = new GateState(GateConfig.parse(""), clock);
        state.open(A, "A"); state.open(B, "B");
        assertEquals(1, state.position(A)); assertEquals(2, state.position(B));
        assertNull(state.authorize(B, "lobby"));
        assertNull(state.authorize(A, "rogue"));
        assertEquals(A, state.authorize(A, "lobby").id);
        assertTrue(state.matchesToken(A, "LOBBY"));
        assertFalse(state.consumeToken(B, "lobby"));
        assertTrue(state.consumeToken(A, "lobby"));
        assertFalse(state.consumeToken(A, "lobby"));
        assertFalse(state.connected(A, "rogue"));
        assertTrue(state.connected(A, "LOBBY"));
        assertEquals(GateState.State.ADMITTED, state.get(A).state);
        assertEquals("lobby", state.get(A).admittedDestination);
        assertEquals(B, state.head().id);
        assertEquals(1, state.position(B));
        assertEquals(1, state.size());
    }

    @Test void failedTransferPreservesHeadButAdmittedKickRequeuesAtTail() {
        GateState state = new GateState(GateConfig.parse(""), () -> 0L);
        state.open(A, "A"); state.open(B, "B");
        state.authorize(A, "lobby");
        assertTrue(state.consumeToken(A, "lobby"));
        assertTrue(state.failed(A, "lobby"));
        assertEquals(A, state.head().id);
        assertFalse(state.matchesToken(A, "lobby"));
        state.authorize(A, "lobby"); state.consumeToken(A, "lobby"); state.connected(A, "lobby");
        state.open(C, "C");
        assertTrue(state.failed(A, "lobby"));
        assertEquals(B, state.head().id);
        assertEquals(3, state.position(A));
        assertEquals(2, state.position(C));
    }

    @Test void leaveAndJoinAreExplicitAndQueueCapacityCanBeZero() {
        GateState state = new GateState(GateConfig.parse("[queue]\nmax-queue-size = 2"), () -> 0L);
        state.open(A, "A"); state.open(B, "B"); state.open(C, "C");
        assertEquals(GateState.State.WAITING, state.get(C).state);
        assertEquals(GateState.Join.FULL, state.join(C));
        assertEquals(GateState.Leave.LEFT, state.leave(A));
        assertEquals(GateState.Leave.ALREADY, state.leave(A));
        assertEquals(GateState.Join.JOINED, state.join(C));
        assertEquals(GateState.Join.FULL, state.join(A));
        assertEquals(GateState.Leave.LEFT, state.leave(B));
        assertEquals(GateState.Join.JOINED, state.join(A));
        assertEquals(C, state.head().id);
        GateState zero = new GateState(GateConfig.parse("[queue]\nmax-queue-size = 0"), () -> 0L);
        zero.open(A, "A");
        assertEquals(GateState.State.WAITING, zero.get(A).state);
        assertEquals(GateState.Join.FULL, zero.join(A));
    }

    @Test void listedUsersNeverEnterQueueAndCountdownStartsOnSpawn() {
        Clock clock = new Clock();
        GateState state = new GateState(GateConfig.parse("[disconnect]\ndelay-seconds = 5\n[disconnect.players]\nPlayer1 = \"exact\""), clock);
        GateState.Session listed = state.open(A, "PLAYER1");
        assertTrue(listed.listed()); assertEquals("exact", listed.disconnectMessage);
        assertEquals(0, state.size()); assertEquals(GateState.Join.IGNORED, state.join(A));
        assertEquals(GateState.Leave.IGNORED, state.leave(A));
        assertEquals(5, state.disconnectRemaining(A));
        clock.seconds(10); assertEquals(5, state.disconnectRemaining(A));
        state.spawned(A); clock.seconds(2); assertEquals(3, state.disconnectRemaining(A));
        clock.seconds(3); assertEquals(0, state.disconnectRemaining(A));
    }

    @Test void waitingTimeoutExemptsQueuedAndParkedAndCanBeDisabled() {
        Clock clock = new Clock();
        GateState state = new GateState(GateConfig.parse("[disconnect]\nentry-timeout = 3\n[queue]\nmax-queue-size = 0"), clock);
        state.open(A, "A"); clock.seconds(2); assertFalse(state.entryExpired(A));
        state.spawned(A); clock.seconds(2); assertFalse(state.entryExpired(A));
        clock.seconds(1); assertTrue(state.entryExpired(A));
        state.leave(A); assertFalse(state.entryExpired(A));
        GateState disabled = new GateState(GateConfig.parse("[disconnect]\nentry-timeout = 0\n[queue]\nmax-queue-size = 0"), clock);
        disabled.open(B, "B"); clock.seconds(100); assertFalse(disabled.entryExpired(B));
        GateState queued = new GateState(GateConfig.parse("[disconnect]\nentry-timeout = 1"), clock);
        queued.open(C, "C"); clock.seconds(100); assertFalse(queued.entryExpired(C));
    }

    @Test void tokenExpiresAndRemovalCancelsTheSession() {
        Clock clock = new Clock();
        GateState state = new GateState(GateConfig.parse("[queue]\nconnect-timeout-millis = 1000"), clock);
        state.open(A, "A"); state.authorize(A, "lobby");
        clock.seconds(1); assertTrue(state.transferExpired(A)); assertFalse(state.matchesToken(A, "lobby"));
        assertTrue(state.failed(A, "lobby"));
        assertNotNull(state.get(A)); state.remove(A); assertNull(state.get(A)); assertEquals(0, state.size());
    }

    @Test void admittedPlayersCanSwitchToAnyNonblankDestinationWithASingleUseToken() {
        GateState state = new GateState(GateConfig.parse("[general]\nqueue-servers = [\"lobby\", \"backup\"]"), () -> 0L);
        state.open(A, "A");
        assertNull(state.authorizeSwitch(A, "survival"));
        assertNull(state.authorize(A, "survival"));
        state.authorize(A, "lobby"); state.consumeToken(A, "lobby"); state.connected(A, "lobby");
        assertNull(state.authorizeSwitch(A, "lobby"));
        assertNull(state.authorizeSwitch(A, "  "));
        assertNull(state.authorizeSwitch(A, null));
        assertNotNull(state.authorizeSwitch(A, "survival"));
        assertTrue(state.get(A).manualSwitch);
        assertTrue(state.matchesToken(A, "SURVIVAL"));
        assertFalse(state.matchesToken(A, "backup"));
        assertFalse(state.matchesToken(A, "lobby"));
        assertTrue(state.consumeToken(A, "survival"));
        assertFalse(state.consumeToken(A, "survival"));
        assertFalse(state.connected(A, "backup"));
        assertTrue(state.connected(A, "survival"));
        assertEquals(GateState.State.ADMITTED, state.get(A).state);
        assertEquals("survival", state.get(A).admittedDestination);
        assertFalse(state.get(A).manualSwitch);
        assertFalse(state.get(A).inLimbo());
        assertEquals(0, state.size());
        assertNotNull(state.authorizeSwitch(A, "backup"));
        assertTrue(state.consumeToken(A, "backup"));
        assertTrue(state.connected(A, "backup"));
        assertEquals("backup", state.get(A).admittedDestination);
    }

    @Test void failedVoluntarySwitchRestoresCurrentServerAndDoesNotRequeue() {
        GateState state = new GateState(GateConfig.parse("[general]\nqueue-servers = [\"lobby\", \"backup\"]"), () -> 0L);
        state.open(A, "A"); state.authorize(A, "lobby"); state.consumeToken(A, "lobby"); state.connected(A, "lobby");
        state.authorizeSwitch(A, "survival"); state.consumeToken(A, "survival");
        assertFalse(state.get(A).inLimbo());
        assertFalse(state.failed(A, "survival"));
        assertEquals(GateState.State.ADMITTED, state.get(A).state);
        assertEquals("lobby", state.get(A).admittedDestination);
        assertFalse(state.matchesToken(A, "survival"));
        assertFalse(state.failed(A, "survival"));
        assertEquals(0, state.size());
        assertTrue(state.failed(A, "lobby"));
        assertEquals(1, state.position(A));
    }

    @Test void currentBackendFailureDuringManualSwitchRequeuesThePlayer() {
        GateState state = new GateState(GateConfig.parse("[general]\nqueue-servers = [\"lobby\", \"backup\"]"), () -> 0L);
        state.open(A, "A"); state.authorize(A, "lobby"); state.consumeToken(A, "lobby"); state.connected(A, "lobby");
        state.authorizeSwitch(A, "survival"); state.consumeToken(A, "survival");
        assertTrue(state.failed(A, "lobby"));
        assertEquals(GateState.State.QUEUED, state.get(A).state);
        assertEquals(1, state.position(A));
        assertNull(state.get(A).admittedDestination);
        assertFalse(state.get(A).manualSwitch);
    }
}
