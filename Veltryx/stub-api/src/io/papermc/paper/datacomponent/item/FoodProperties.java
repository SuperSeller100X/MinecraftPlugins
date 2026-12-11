package io.papermc.paper.datacomponent.item;
/** Offline-only food component double. */
public interface FoodProperties {
    int nutrition(); float saturation(); boolean canAlwaysEat();
    static Builder food() { return new Builder(); }
    final class Builder {
        int nutrition; float saturation; boolean always;
        public Builder nutrition(int value) { nutrition = value; return this; }
        public Builder saturation(float value) { saturation = value; return this; }
        public Builder canAlwaysEat(boolean value) { always = value; return this; }
        public FoodProperties build() { return new Value(nutrition, saturation, always); }
    }
    record Value(int nutrition, float saturation, boolean canAlwaysEat) implements FoodProperties { }
}
