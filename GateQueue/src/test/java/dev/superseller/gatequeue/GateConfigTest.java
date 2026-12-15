package dev.superseller.gatequeue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GateConfigTest {
    @Test void bundledConfigurationParsesAndCopies(@TempDir Path directory) throws Exception {
        try (InputStream input = GateConfig.class.getResourceAsStream("/config.toml")) {
            assertTrue(input != null);
            GateConfig bundled = GateConfig.parse(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(List.of("lobby"), bundled.servers);
            assertEquals("Unknown Error occurred.", bundled.disconnectMessage("PLAYER1"));
            assertEquals(5, bundled.delaySeconds);
            assertEquals(60, bundled.entryTimeoutSeconds);
            assertEquals(200, bundled.maxQueueSize);
            assertFalse(bundled.bossBar);
        }
        GateConfig copy = GateConfig.load(directory);
        assertTrue(Files.exists(directory.resolve("config.toml")));
        assertEquals("gatequeue", copy.limboName);
    }

    @Test void aliasesAndCaseInsensitiveQueueDestinations() {
        GateConfig config = GateConfig.parse("""
                [general]
                queue-servers = ["Lobby", "Backup"]
                [disconnect]
                delay = 7
                entry-timeout-seconds = 0
                [disconnect.players]
                "MiXeD" = "custom"
                [queue]
                max = 0
                capacity = 12
                notify-interval = 4
                timeout = 3000
                ping = 1000
                boss-bar-enabled = true
                """);
        assertEquals(List.of("Lobby", "Backup"), config.servers);
        assertTrue(config.allows("LOBBY"));
        assertFalse(config.allows("rogue"));
        assertEquals("custom", config.disconnectMessage("mixed"));
        assertEquals(7, config.delaySeconds);
        assertEquals(0, config.entryTimeoutSeconds);
        assertEquals(0, config.maxQueueSize);
        assertEquals(12, config.serverCapacity);
        assertEquals(4, config.notifyIntervalSeconds);
        assertEquals(3000, config.connectTimeoutMillis);
        assertEquals(1000, config.pingIntervalMillis);
        assertTrue(config.bossBar);
    }

    @Test void invalidConfigurationFailsClosed() {
        assertThrows(IllegalArgumentException.class, () -> GateConfig.parse("[general]\nqueue-servers = [\"lobby\", \"LOBBY\"]"));
        assertThrows(IllegalArgumentException.class, () -> GateConfig.parse("[general]\nqueue-servers = [\" \"]"));
        assertThrows(IllegalArgumentException.class, () -> GateConfig.parse("[queue]\nmax-queue-size = -1"));
        assertThrows(IllegalArgumentException.class, () -> GateConfig.parse("[queue]\nconnect-timeout-millis = 0"));
        assertThrows(IllegalArgumentException.class, () -> GateConfig.parse("[disconnect.players]\nPlayer = \"x\"\nplayer = \"y\""));
        assertThrows(IllegalArgumentException.class, () -> GateConfig.parse("[queue]\nenabled = \"true\""));
        assertThrows(IllegalArgumentException.class, () -> GateConfig.parse("[queue]\nenabled = true\nenabled = false"));
    }

    @Test void emptyQueueDestinationsAreValidButDoNotAdmitAnything() {
        GateConfig config = GateConfig.parse("[general]\nqueue-servers = []");
        assertTrue(config.servers.isEmpty());
        assertFalse(config.allows("lobby"));
    }

    @Test void serverFeedbackDefaultsAndOverridesAreAvailable() {
        GateConfig config = GateConfig.parse("[messages]\nserver-unavailable = \"Unavailable: {server}\"\nserver-denied = \"Legacy restriction\"");
        assertEquals("Unavailable: {server}", config.message("server-unavailable"));
        assertEquals("", config.message("server-denied"));
        assertFalse(GateConfig.defaults().containsKey("server-denied"));
        assertTrue(config.message("server-list").contains("{servers}"));
        assertTrue(config.message("server-gated").contains("/queue"));
    }
}
