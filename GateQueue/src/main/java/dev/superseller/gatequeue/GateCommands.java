package dev.superseller.gatequeue;

import java.util.Locale;

/** Command parsing is deliberately independent of backend names. */
final class GateCommands {
    private GateCommands() { }

    static String commandName(String input) {
        if (input == null) return null;
        String value = input.trim().toLowerCase(Locale.ROOT);
        if (value.startsWith("/")) value = value.substring(1);
        if (value.startsWith("gatequeue:")) value = value.substring("gatequeue:".length());
        if (value.equals("queue") || value.equals("leave")) return value;
        return null;
    }

    static boolean isServerCommand(String input) {
        return serverArguments(input) != null;
    }

    static String[] serverArguments(String input) {
        if (input == null) return null;
        String trimmed = input.trim();
        if (trimmed.startsWith("/")) trimmed = trimmed.substring(1).trim();
        if (trimmed.isEmpty()) return null;
        String[] parts = trimmed.split("\\s+");
        String root = parts[0].toLowerCase(Locale.ROOT);
        if (!root.equals("server") && !root.equals("velocity:server") && !root.equals("minecraft:server") && !root.equals("gatequeue:server")) return null;
        String[] arguments = new String[parts.length - 1];
        System.arraycopy(parts, 1, arguments, 0, arguments.length);
        return arguments;
    }
}
