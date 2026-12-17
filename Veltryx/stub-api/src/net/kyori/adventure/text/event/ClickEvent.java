package net.kyori.adventure.text.event;
/** Offline-only Adventure click-event double. */
public record ClickEvent(String action, String value) {
    public static ClickEvent openUrl(String url) { return new ClickEvent("open_url", url); }
}
