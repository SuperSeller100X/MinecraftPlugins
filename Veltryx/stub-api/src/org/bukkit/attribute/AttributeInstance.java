package org.bukkit.attribute;
public interface AttributeInstance {
    double getValue();
    double getBaseValue();
    void setBaseValue(double value);
    default java.util.Collection<AttributeModifier> getModifiers() { return java.util.List.of(); }
    default void addTransientModifier(AttributeModifier modifier) { }
    default void removeModifier(AttributeModifier modifier) { }
}
