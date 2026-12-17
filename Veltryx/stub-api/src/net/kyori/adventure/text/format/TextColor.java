package net.kyori.adventure.text.format;

/** Minimal offline-only double; real builds use Adventure's TextColor. */
public final class TextColor {
    private final int value;
    private TextColor(int value) { this.value = value; }
    public static TextColor color(int value) { return new TextColor(value); }
    public int value() { return value; }
}
