package org.bukkit.inventory.meta.components;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.EquipmentSlot;
public final class StubEquippableComponent implements EquippableComponent {
    private EquipmentSlot slot = EquipmentSlot.HAND;
    private NamespacedKey model;
    public EquipmentSlot getSlot() { return slot; }
    public void setSlot(EquipmentSlot slot) { this.slot = slot; }
    public NamespacedKey getModel() { return model; }
    public void setModel(NamespacedKey model) { this.model = model; }
    public void setDispensable(boolean value) { }
    public void setEquipOnInteract(boolean value) { }
    public void setDamageOnHurt(boolean value) { }
    public void setSwappable(boolean value) { }
    public StubEquippableComponent copy() { var result = new StubEquippableComponent(); result.slot=slot; result.model=model; return result; }
}
