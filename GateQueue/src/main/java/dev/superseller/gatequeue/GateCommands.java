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
        if (input == null) return false;
        String trimmed = input.trim().toLowerCase(Locale.ROOT);
        if (trimmed.startsWith("/")) trimmed = trimmed.substring(1);
        int space = 0;
        while (space < trimmed.length() && !Character.isWhitespace(trimmed.charAt(space))) space++;
        String root = trimmed.substring(0, space);
        return root.equals("server") || root.equals("velocity:server") || root.equals("minecraft:server") || root.equals("gatequeue:server");
    }
}
