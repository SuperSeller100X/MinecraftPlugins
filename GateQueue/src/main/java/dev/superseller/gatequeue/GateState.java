package dev.superseller.gatequeue;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;

/** Thread-safe FIFO and single-use handoff tokens. No Velocity types are used here. */
final class GateState {
    enum State { WAITING, QUEUED, PARKED, TRANSFERRING, ADMITTED, DISCONNECTING, GONE }
    enum Join { JOINED, ALREADY, FULL, DISABLED, IGNORED }
    enum Leave { LEFT, ALREADY, IGNORED }

    static final class Session {
        final UUID id;
        final String name;
        final String disconnectMessage;
        final long createdAt;
        volatile State state;
        volatile long spawnedAt = -1;
        long transferStarted = -1;
        volatile String destination;
        volatile String admittedDestination;
        boolean tokenConsumed;
        boolean manualSwitch;
        String feedback;
        long feedbackUntil = -1;
        long lastNotify = -1;
        int lastPosition = -1;
        String lastReason;

        private Session(UUID id, String name, String disconnectMessage, long createdAt) {
            this.id = id;
            this.name = name;
            this.disconnectMessage = disconnectMessage;
            this.createdAt = createdAt;
            this.state = disconnectMessage != null ? State.DISCONNECTING : State.WAITING;
        }

        boolean inLimbo() { return state != State.ADMITTED && state != State.GONE && !(state == State.TRANSFERRING && manualSwitch); }
        boolean listed() { return disconnectMessage != null; }
    }

    private final GateConfig config;
    private final LongSupplier clock;
    private final Map<UUID, Session> sessions = new LinkedHashMap<>();
    private final Set<UUID> queue = new LinkedHashSet<>();

    GateState(GateConfig config, LongSupplier clock) { this.config = config; this.clock = clock; }

    synchronized Session open(UUID id, String name) {
        Session existing = sessions.get(id);
        if (existing != null) return existing;
        Session session = new Session(id, name, config.disconnectMessage(name), clock.getAsLong());
        sessions.put(id, session);
        if (!session.listed()) enqueue(session);
        return session;
    }

    synchronized Session get(UUID id) { return sessions.get(id); }

    synchronized List<Session> snapshot() { return new ArrayList<>(sessions.values()); }

    synchronized Join join(UUID id) {
        Session session = sessions.get(id);
        if (session == null || session.state == State.ADMITTED || session.state == State.GONE || session.listed()) return Join.IGNORED;
        if (session.state == State.QUEUED || session.state == State.TRANSFERRING) return Join.ALREADY;
        return enqueue(session);
    }

    private Join enqueue(Session session) {
        if (!config.queueEnabled) return Join.DISABLED;
        if (config.maxQueueSize == 0 || queue.size() >= config.maxQueueSize) return Join.FULL;
        if (config.servers.isEmpty()) return Join.DISABLED;
        if (queue.add(session.id)) session.state = State.QUEUED;
        return Join.JOINED;
    }

    synchronized Leave leave(UUID id) {
        Session session = sessions.get(id);
        if (session == null || session.state == State.ADMITTED || session.state == State.GONE || session.listed() || session.state == State.TRANSFERRING) return Leave.IGNORED;
        if (session.state == State.PARKED) return Leave.ALREADY;
        queue.remove(id);
        session.state = State.PARKED;
        return Leave.LEFT;
    }

    synchronized void spawned(UUID id) {
        Session session = sessions.get(id);
        if (session != null && session.spawnedAt < 0) session.spawnedAt = clock.getAsLong();
    }

    synchronized void feedback(UUID id, String key, long durationNanos) {
        Session session = sessions.get(id);
        if (session == null) return;
        session.feedback = key;
        session.feedbackUntil = clock.getAsLong() + durationNanos;
    }

    synchronized String feedback(UUID id) {
        Session session = sessions.get(id);
        if (session == null || session.feedback == null) return null;
        if (session.feedbackUntil >= 0 && clock.getAsLong() >= session.feedbackUntil) { session.feedback = null; return null; }
        return session.feedback;
    }

    synchronized int position(UUID id) {
        int index = 0;
        for (UUID queued : queue) { index++; if (queued.equals(id)) return index; }
        return 0;
    }

    synchronized int size() { return queue.size(); }

    synchronized Session head() {
        if (queue.isEmpty()) return null;
        return sessions.get(queue.iterator().next());
    }

    synchronized Session authorize(String destination) {
        Session head = head();
        return head == null ? null : authorize(head.id, destination);
    }

    synchronized Session authorize(UUID expected, String destination) {
        if (!config.queueEnabled || !config.allows(destination)) return null;
        Session head = head();
        if (head == null || !head.id.equals(expected) || head.state != State.QUEUED) return null;
        head.state = State.TRANSFERRING;
        head.destination = destination;
        head.transferStarted = clock.getAsLong();
        head.tokenConsumed = false;
        head.manualSwitch = false;
        return head;
    }

    synchronized Session authorizeSwitch(UUID id, String destination) {
        Session session = sessions.get(id);
        if (session == null || session.state != State.ADMITTED || session.admittedDestination == null
                || destination == null || destination.isBlank() || destination.equalsIgnoreCase(session.admittedDestination)) return null;
        // The service checks Velocity registration; the queue list is only for FIFO entry.
        session.state = State.TRANSFERRING;
        session.destination = destination;
        session.transferStarted = clock.getAsLong();
        session.tokenConsumed = false;
        session.manualSwitch = true;
        return session;
    }

    synchronized boolean matchesToken(UUID id, String target) {
        Session session = sessions.get(id);
        return session != null && session.state == State.TRANSFERRING && session.destination != null
                && (session.manualSwitch || config.allows(target)) && session.destination.equalsIgnoreCase(target)
                && !session.tokenConsumed && !transferExpired(session);
    }

    synchronized boolean consumeToken(UUID id, String target) {
        if (!matchesToken(id, target)) return false;
        sessions.get(id).tokenConsumed = true;
        return true;
    }

    synchronized boolean connected(UUID id, String target) {
        Session session = sessions.get(id);
        if (session == null || session.state != State.TRANSFERRING || !session.tokenConsumed
                || session.destination == null || !session.destination.equalsIgnoreCase(target)) return false;
        queue.remove(id);
        session.state = State.ADMITTED;
        session.admittedDestination = session.destination;
        session.destination = null;
        session.transferStarted = -1;
        session.tokenConsumed = false;
        session.manualSwitch = false;
        session.feedback = null;
        return true;
    }

    synchronized boolean failed(UUID id, String target) {
        Session session = sessions.get(id);
        if (session == null || session.state == State.GONE || session.listed()) return false;
        if (session.state == State.TRANSFERRING && session.manualSwitch && target != null
                && target.equalsIgnoreCase(session.admittedDestination)) {
            session.state = State.ADMITTED;
            session.destination = null;
            session.transferStarted = -1;
            session.tokenConsumed = false;
            session.manualSwitch = false;
        }
        if (session.state == State.TRANSFERRING && (target == null || session.destination == null || session.destination.equalsIgnoreCase(target))) {
            if (session.manualSwitch) {
                session.state = State.ADMITTED;
                session.destination = null;
                session.transferStarted = -1;
                session.tokenConsumed = false;
                session.manualSwitch = false;
                return false;
            }
            session.state = State.QUEUED;
            session.destination = null;
            session.transferStarted = -1;
            session.tokenConsumed = false;
            return true;
        }
        if (session.state == State.ADMITTED && (target == null || session.admittedDestination == null || session.admittedDestination.equalsIgnoreCase(target))) {
            session.state = State.WAITING;
            session.admittedDestination = null;
            session.spawnedAt = -1;
            session.destination = null;
            session.transferStarted = -1;
            session.tokenConsumed = false;
            session.manualSwitch = false;
            enqueue(session);
            return true;
        }
        return false;
    }

    synchronized boolean entryExpired(UUID id) {
        Session session = sessions.get(id);
        if (session == null || session.state != State.WAITING || config.entryTimeoutSeconds == 0) return false;
        long start = session.spawnedAt >= 0 ? session.spawnedAt : session.createdAt;
        return elapsed(start) >= (long) config.entryTimeoutSeconds * 1_000_000_000L;
    }

    synchronized int disconnectRemaining(UUID id) {
        Session session = sessions.get(id);
        if (session == null || !session.listed() || session.spawnedAt < 0) return config.delaySeconds;
        long remaining = (long) config.delaySeconds * 1_000_000_000L - elapsed(session.spawnedAt);
        return remaining <= 0 ? 0 : (int) ((remaining + 999_999_999L) / 1_000_000_000L);
    }

    synchronized boolean transferExpired(UUID id) {
        Session session = sessions.get(id);
        return session != null && transferExpired(session);
    }

    private boolean transferExpired(Session session) {
        return session.state == State.TRANSFERRING && session.transferStarted >= 0
                && elapsed(session.transferStarted) >= (long) config.connectTimeoutMillis * 1_000_000L;
    }

    synchronized boolean shouldNotify(UUID id, int position, String reason) {
        Session session = sessions.get(id);
        if (session == null) return false;
        boolean changed = position != session.lastPosition || !java.util.Objects.equals(reason, session.lastReason);
        if (changed || session.lastNotify < 0 || elapsed(session.lastNotify) >= (long) config.notifyIntervalSeconds * 1_000_000_000L) {
            session.lastNotify = clock.getAsLong();
            session.lastPosition = position;
            session.lastReason = reason;
            return true;
        }
        return false;
    }

    synchronized void remove(UUID id) {
        Session session = sessions.remove(id);
        if (session != null) session.state = State.GONE;
        queue.remove(id);
    }

    private long elapsed(long start) { return Math.max(0, clock.getAsLong() - start); }
}
