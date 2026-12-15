package dev.superseller.gatequeue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Immutable, fail-closed configuration. No config values are written to logs. */
final class GateConfig {
    final List<String> servers;
    final String limboName;
    final int delaySeconds;
    final int entryTimeoutSeconds;
    final Map<String, String> disconnectPlayers;
    final boolean queueEnabled;
    final int maxQueueSize;
    final int notifyIntervalSeconds;
    final int serverCapacity;
    final boolean autoConnect;
    final boolean bossBar;
    final int connectTimeoutMillis;
    final int pingIntervalMillis;
    final Map<String, String> messages;

    private GateConfig(List<String> servers, String limboName, int delaySeconds, int entryTimeoutSeconds,
                        Map<String, String> disconnectPlayers, boolean queueEnabled, int maxQueueSize,
                        int notifyIntervalSeconds, int serverCapacity, boolean autoConnect, boolean bossBar,
                        int connectTimeoutMillis, int pingIntervalMillis, Map<String, String> messages) {
        this.servers = Collections.unmodifiableList(new ArrayList<>(servers));
        this.limboName = limboName;
        this.delaySeconds = delaySeconds;
        this.entryTimeoutSeconds = entryTimeoutSeconds;
        this.disconnectPlayers = Collections.unmodifiableMap(new LinkedHashMap<>(disconnectPlayers));
        this.queueEnabled = queueEnabled;
        this.maxQueueSize = maxQueueSize;
        this.notifyIntervalSeconds = notifyIntervalSeconds;
        this.serverCapacity = serverCapacity;
        this.autoConnect = autoConnect;
        this.bossBar = bossBar;
        this.connectTimeoutMillis = connectTimeoutMillis;
        this.pingIntervalMillis = pingIntervalMillis;
        this.messages = Collections.unmodifiableMap(new LinkedHashMap<>(messages));
    }

    static GateConfig load(Path directory) throws IOException {
        Files.createDirectories(directory);
        Path path = directory.resolve("config.toml");
        if (!Files.exists(path)) {
            try (InputStream input = GateConfig.class.getResourceAsStream("/config.toml")) {
                if (input == null) throw new IOException("default configuration missing");
                Files.copy(input, path);
            }
        }
        return parse(Files.readString(path, StandardCharsets.UTF_8));
    }

    static GateConfig parse(String text) {
        Map<String, Object> root = TomlReader.parse(text);
        Map<String, Object> general = table(root, "general");
        Map<String, Object> disconnect = table(root, "disconnect");
        Map<String, Object> queue = table(root, "queue");
        Map<String, Object> messageTable = table(root, "messages");
        Map<String, Object> players = table(disconnect, "players");

        List<String> servers = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : strings(general, "queue-servers", Collections.singletonList("lobby"))) {
            String name = raw.trim();
            if (name.isEmpty()) throw invalid("general.queue-servers");
            if (!seen.add(TomlReader.key(name))) throw invalid("general.queue-servers (duplicate)");
            servers.add(name);
        }
        String limboName = string(general, "limbo-name", "gatequeue");
        if (limboName.trim().isEmpty()) throw invalid("general.limbo-name");
        int delay = integer(disconnect, "delay-seconds", integer(disconnect, "delay", 5, 0, Integer.MAX_VALUE), 0, Integer.MAX_VALUE);
        int entryTimeout = integer(disconnect, "entry-timeout", integer(disconnect, "entry-timeout-seconds", 60, 0, Integer.MAX_VALUE), 0, Integer.MAX_VALUE);
        Map<String, String> disconnectPlayers = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : players.entrySet()) {
            if (!(entry.getValue() instanceof String)) throw invalid("disconnect.players (value must be a string)");
            String key = TomlReader.key(entry.getKey());
            if (disconnectPlayers.containsKey(key)) throw invalid("disconnect.players (duplicate name)");
            disconnectPlayers.put(key, (String) entry.getValue());
        }
        boolean enabled = bool(queue, "enabled", true);
        int max = integer(queue, "max-queue-size", integer(queue, "max", 200, 0, Integer.MAX_VALUE), 0, Integer.MAX_VALUE);
        int notify = integer(queue, "notify-interval-seconds", integer(queue, "notify-interval", 5, 1, Integer.MAX_VALUE), 1, Integer.MAX_VALUE);
        int capacity = integer(queue, "server-capacity", integer(queue, "capacity", 0, 0, Integer.MAX_VALUE), 0, Integer.MAX_VALUE);
        boolean auto = bool(queue, "auto-connect", true);
        boolean boss = bool(queue, "boss-bar", bool(queue, "boss-bar-enabled", bool(general, "boss-bar", false)));
        int connectTimeout = integer(queue, "connect-timeout-millis", integer(queue, "timeout-millis", integer(queue, "timeout", 5000, 1, Integer.MAX_VALUE), 1, Integer.MAX_VALUE), 1, Integer.MAX_VALUE);
        int pingInterval = integer(queue, "ping-interval-millis", integer(queue, "ping-interval", integer(queue, "ping", 2000, 1, Integer.MAX_VALUE), 1, Integer.MAX_VALUE), 1, Integer.MAX_VALUE);
        Map<String, String> messages = defaults();
        for (Map.Entry<String, String> entry : defaults().entrySet()) {
            if (messageTable.containsKey(entry.getKey())) messages.put(entry.getKey(), string(messageTable, entry.getKey(), entry.getValue()));
        }
        return new GateConfig(servers, limboName, delay, entryTimeout, disconnectPlayers, enabled, max,
                notify, capacity, auto, boss, connectTimeout, pingInterval, messages);
    }

    static Map<String, String> defaults() {
        Map<String, String> values = new LinkedHashMap<>();
        values.put("title", "<aqua><bold>MyNetwork");
        values.put("subtitle", "<gray>Welcome");
        values.put("queued", "<yellow>You are in the queue: <white>{position}</white> of <white>{total}");
        values.put("queue-full", "<red>The queue is full, try again later.");
        values.put("lobby-offline", "<red>The lobby is offline. You are queued.");
        values.put("lobby-restarting", "<red>The lobby is restarting. You are queued.");
        values.put("disconnect-notice", "<red>{message}");
        values.put("leave-confirm", "<gray>You left the queue. Use <white>/queue</white> to rejoin.");
        values.put("already-left", "<gray>You are not in the queue.");
        values.put("queue-rejoin", "<yellow>Rejoining the queue…");
        values.put("connecting", "<gray>Connecting you…");
        values.put("server-full", "<yellow>The lobby is full. You are queued.");
        values.put("queue-disabled", "<red>The queue is disabled.");
        values.put("parked", "<gray>You are parked. Use <white>/queue</white> to rejoin.");
        values.put("disconnect-countdown", "<gray>Disconnecting in <white>{seconds}</white>…");
        values.put("entry-timeout", "<red>Gate entry timed out. Please reconnect.");
        values.put("gate-unavailable", "<red>The gate is unavailable. Please reconnect.");
        values.put("server-list", "<gray>Available servers: <white>{servers}</white>");
        values.put("server-usage", "<gray>Usage: <white>/server [name]</white>");
        values.put("server-denied", "<red>GateQueue does not allow server <white>{server}</white>.");
        values.put("server-unavailable", "<red>Could not connect to <white>{server}</white>. Please try again later.");
        values.put("server-current", "<gray>You are already connected to <white>{server}</white>.");
        values.put("server-gated", "<gray>You are in the gate. Use <white>/queue</white> to join the queue.");
        values.put("server-busy", "<gray>A server transfer is already in progress.");
        return values;
    }

    boolean allows(String name) {
        if (name == null) return false;
        for (String server : servers) if (server.equalsIgnoreCase(name)) return true;
        return false;
    }

    String disconnectMessage(String username) { return username == null ? null : disconnectPlayers.get(TomlReader.key(username)); }
    String message(String key) { return messages.getOrDefault(key, ""); }

    private static Map<String, Object> table(Map<String, Object> parent, String key) {
        Object value = parent.get(key);
        if (value == null) return Collections.emptyMap();
        if (!(value instanceof Map)) throw invalid(key);
        @SuppressWarnings("unchecked") Map<String, Object> table = (Map<String, Object>) value;
        return table;
    }

    private static String string(Map<String, Object> table, String key, String fallback) {
        Object value = table.get(key);
        if (value == null) return fallback;
        if (!(value instanceof String)) throw invalid(key);
        return (String) value;
    }

    private static List<String> strings(Map<String, Object> table, String key, List<String> fallback) {
        Object value = table.get(key);
        if (value == null) return fallback;
        if (!(value instanceof List)) throw invalid(key);
        List<String> strings = new ArrayList<>();
        for (Object item : (List<?>) value) {
            if (!(item instanceof String)) throw invalid(key);
            strings.add((String) item);
        }
        return strings;
    }

    private static boolean bool(Map<String, Object> table, String key, boolean fallback) {
        Object value = table.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Boolean)) throw invalid(key);
        return (Boolean) value;
    }

    private static int integer(Map<String, Object> table, String key, int fallback, int min, int max) {
        Object value = table.get(key);
        if (value == null) return fallback;
        if (!(value instanceof Long)) throw invalid(key);
        long number = (Long) value;
        if (number < min || number > max) throw invalid(key);
        return (int) number;
    }

    private static IllegalArgumentException invalid(String field) {
        return new IllegalArgumentException("invalid GateQueue config field: " + field);
    }

    static String canonical(String name) { return Objects.requireNonNull(name).toLowerCase(Locale.ROOT); }
}
