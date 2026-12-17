package dev.superseller.veltryx.rank;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;

/** Bright, literal-text badges shared by head tags, Tab and chat. */
final class RankBadge {
    private record Palette(int start, int middle, int end, int frame) { }

    private static final Palette PLAYER = new Palette(0x91A9BD, 0xE5F7FF, 0x73D7E8, 0x73899C);
    private static final Palette OWNER = new Palette(0xFFF1A6, 0xFFBD4A, 0xFF684C, 0xD19A4A);
    private static final Palette ADMIN = new Palette(0xFF779C, 0xFF445D, 0xFF9B62, 0xCD6074);
    private static final Palette MODERATOR = new Palette(0x73F6EE, 0x35C7F4, 0x798CFF, 0x569CBC);
    private static final Palette CONTRIBUTOR = new Palette(0xFFC0FA, 0xDF70F3, 0x8E8AFF, 0xAD7BC0);
    private static final Palette OG = new Palette(0xFFF4B0, 0xFFD452, 0xFFA543, 0xCDA355);
    private static final Palette[] CUSTOM = { MODERATOR, CONTRIBUTOR, OG, ADMIN };

    private RankBadge() { }

    static Component prefix(Rank rank) {
        Palette palette = switch (rank.name()) {
            case "PLAYER" -> PLAYER;
            case "OWNER" -> OWNER;
            case "ADMIN" -> ADMIN;
            case "MODERATOR" -> MODERATOR;
            case "CONTRIBUTOR" -> CONTRIBUTOR;
            case "OG" -> OG;
            default -> CUSTOM[Math.floorMod(rank.name().hashCode(), CUSTOM.length)];
        };
        String star = rank.name().equals("PLAYER") ? "✧" : "✦";
        Component badge = Component.empty()
                .append(Component.text(star + " ", TextColor.color(palette.start())))
                .append(Component.text("[", TextColor.color(palette.frame())));
        // Use literal components, not MiniMessage, so custom labels cannot
        // inject formatting. Color by Unicode code point, including astral text.
        int[] points = rank.displayName().codePoints().toArray();
        for (int i = 0; i < points.length; i++) {
            int color = gradient(palette, i, points.length);
            badge = badge.append(Component.text(new String(Character.toChars(points[i])), TextColor.color(color))
                    .decoration(TextDecoration.BOLD, true));
        }
        return badge.append(Component.text("]", TextColor.color(palette.frame())))
                .append(Component.text(" " + star + " ", TextColor.color(palette.end())));
    }

    private static int gradient(Palette palette, int index, int count) {
        if (count == 1) return palette.middle();
        double position = (double) index / (count - 1);
        return position <= 0.5 ? mix(palette.start(), palette.middle(), position * 2)
                : mix(palette.middle(), palette.end(), (position - 0.5) * 2);
    }

    private static int mix(int from, int to, double amount) {
        int red = (int) Math.round(((from >> 16) & 255) * (1 - amount) + ((to >> 16) & 255) * amount);
        int green = (int) Math.round(((from >> 8) & 255) * (1 - amount) + ((to >> 8) & 255) * amount);
        int blue = (int) Math.round((from & 255) * (1 - amount) + (to & 255) * amount);
        return red << 16 | green << 8 | blue;
    }
}
