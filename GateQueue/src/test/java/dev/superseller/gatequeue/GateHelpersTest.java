package dev.superseller.gatequeue;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

class GateHelpersTest {
    @Test void commandsOnlyAcceptExactQueueCommandsAndRecognizeServerAliases() {
        assertEquals("queue", GateCommands.commandName(" /QUEUE "));
        assertEquals("leave", GateCommands.commandName("gatequeue:leave"));
        assertNull(GateCommands.commandName("queue now"));
        assertNull(GateCommands.commandName("servers"));
        assertTrue(GateCommands.isServerCommand(" /SERVER lobby"));
        assertTrue(GateCommands.isServerCommand("velocity:server lobby"));
        assertTrue(GateCommands.isServerCommand("minecraft:server"));
        assertTrue(GateCommands.isServerCommand("gatequeue:server"));
        assertArrayEquals(new String[] {"Lobby"}, GateCommands.serverArguments(" /SERVER   Lobby "));
        assertArrayEquals(new String[0], GateCommands.serverArguments("minecraft:server"));
        assertArrayEquals(new String[] {"lobby", "extra"}, GateCommands.serverArguments("velocity:server lobby extra"));
        assertNull(GateCommands.serverArguments("servers"));
        assertFalse(GateCommands.isServerCommand("servers"));
        assertFalse(GateCommands.isServerCommand("queue"));
    }

    @Test void availabilityUsesBackendAndConfiguredLimitsAndTracksRestarts() {
        Availability unavailable = Availability.failed(Availability.unknown());
        assertEquals(Availability.Kind.OFFLINE, unavailable.kind);
        Availability available = Availability.success(2, 20, 0, 0);
        assertTrue(available.isAvailable());
        assertEquals(Availability.Kind.RESTARTING, Availability.failed(available).kind);
        assertEquals(Availability.Kind.RESTARTING, Availability.restart(Availability.unknown()).kind);
        assertEquals(Availability.Kind.FULL, Availability.success(20, 20, 0, 0).kind);
        assertEquals(Availability.Kind.FULL, Availability.success(5, 20, 5, 0).kind);
        assertEquals(Availability.Kind.FULL, Availability.success(0, 20, 0, 20).kind);
        assertEquals(Availability.Kind.FULL, Availability.success(0, 0, 0, 0).kind);
        assertEquals(Availability.Kind.UNKNOWN, Availability.success(-1, 20, 5, 0).kind);
        assertTrue(Availability.success(-1, 20, 0, 0).isAvailable());
    }

    @Test void strictTomlHandlesCommentsArraysAndEscapes() {
        Map<String, Object> root = TomlReader.parse("""
                [general] # comment
                queue-servers = [
                  "lobby", # comment
                  'backup',
                ]
                [messages]
                title = "line\\nnext\\u0021"
                """);
        assertTrue(root.containsKey("general"));
        assertEquals("line\nnext!", ((Map<?, ?>) root.get("messages")).get("title"));
        assertThrows(IllegalArgumentException.class, () -> TomlReader.parse("[general]\n[general]"));
        assertThrows(IllegalArgumentException.class, () -> TomlReader.parse("value = \"bad\\q\""));
        assertThrows(IllegalArgumentException.class, () -> TomlReader.parse("value = [1 2]"));
    }
}
