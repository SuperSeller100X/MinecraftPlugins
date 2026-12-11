package org.bukkit.attribute;
import org.bukkit.NamespacedKey;
/** Offline-only attribute double. */
public final class AttributeModifier {
    public enum Operation { ADD_NUMBER, ADD_SCALAR, MULTIPLY_SCALAR_1 }
    private final NamespacedKey key; private final double amount; private final Operation operation;
    public AttributeModifier(NamespacedKey key, double amount, Operation operation) { this.key=key; this.amount=amount; this.operation=operation; }
    public NamespacedKey getKey() { return key; }
    public double getAmount() { return amount; }
    public Operation getOperation() { return operation; }
}
