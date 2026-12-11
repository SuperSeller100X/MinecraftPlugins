package net.kyori.adventure.bossbar;

import net.kyori.adventure.text.Component;

/** Minimal Adventure bossbar double; never packaged into the plugin jar. */
public interface BossBar {
    enum Color { PINK, BLUE, RED, GREEN, YELLOW, PURPLE, WHITE }
    enum Overlay { PROGRESS, NOTCHED_6, NOTCHED_10, NOTCHED_12, NOTCHED_20 }

    static BossBar bossBar(Component name, float progress, Color color, Overlay overlay) {
        return new StubBossBar(name, progress, color, overlay);
    }

    Component name();
    BossBar name(Component name);
    float progress();
    BossBar progress(float progress);
    Color color();
    Overlay overlay();

    final class StubBossBar implements BossBar {
        private Component name;
        private float progress;
        private final Color color;
        private final Overlay overlay;
        private StubBossBar(Component name, float progress, Color color, Overlay overlay) {
            this.name = name;
            this.color = color;
            this.overlay = overlay;
            progress(progress);
        }
        public Component name() { return name; }
        public BossBar name(Component value) { name = value; return this; }
        public float progress() { return progress; }
        public BossBar progress(float value) {
            if (!Float.isFinite(value) || value < 0 || value > 1) throw new IllegalArgumentException("progress");
            progress = value;
            return this;
        }
        public Color color() { return color; }
        public Overlay overlay() { return overlay; }
    }
}
