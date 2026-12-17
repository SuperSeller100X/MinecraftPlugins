package io.papermc.paper.datacomponent.item;
/** Offline-only consumable component double. */
public interface Consumable {
    float consumeSeconds();
    static Builder consumable() { return new Builder(); }
    final class Builder {
        float seconds = 1.6f;
        public Builder consumeSeconds(float value) { seconds = value; return this; }
        public Consumable build() { return new Value(seconds); }
    }
    record Value(float consumeSeconds) implements Consumable { }
}
