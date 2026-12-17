package dev.superseller.veltryx.rank;

import java.util.Locale;
import java.util.Objects;

/** A configurable rank label; it never grants permissions or operator status. */
public record Rank(String name, String displayName) {
    public static final Rank PLAYER = new Rank("PLAYER", "Player");
    public static final Rank OWNER = new Rank("OWNER", "Owner");
    public static final Rank ADMIN = new Rank("ADMIN", "Admin");
    public static final Rank MODERATOR = new Rank("MODERATOR", "Moderator");
    public static final Rank CONTRIBUTOR = new Rank("CONTRIBUTOR", "Contributor");
    public static final Rank OG = new Rank("OG", "OG");
    private static final Rank[] BUILTINS = { PLAYER, OWNER, ADMIN, MODERATOR, CONTRIBUTOR, OG };

    public Rank {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(displayName, "displayName");
        name = name.toUpperCase(Locale.ROOT);
        if (!validId(name) || displayName.isBlank() || displayName.length() > 32
                || displayName.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid rank id or label");
        }
    }

    /** IDs are also used in client team names, which are at most 16 characters. */
    public static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9_]{1,12}");
    }

    public static Rank[] values() { return BUILTINS.clone(); }

    /** Built-in defaults, retained for callers that do not supply a catalog. */
    public static Rank parse(String input) {
        if (input == null) return null;
        for (Rank rank : BUILTINS) if (rank.name.equalsIgnoreCase(input)) return rank;
        return null;
    }
}
