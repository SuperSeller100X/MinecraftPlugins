package dev.superseller.veltryx.rank;

import java.util.Locale;

/** Rank labels only: they do not grant permissions or change operator status. */
public enum Rank {
    PLAYER("Player"),
    OWNER("Owner"),
    ADMIN("Admin"),
    MODERATOR("Moderator"),
    CONTRIBUTOR("Contributor");

    private final String displayName;

    Rank(String displayName) {
        this.displayName = displayName;
    }

    public String displayName() {
        return displayName;
    }

    /** Case-insensitive command input, or {@code null} for an unknown rank. */
    public static Rank parse(String input) {
        if (input == null) return null;
        try {
            return valueOf(input.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
