package org.bukkit.inventory.meta.components;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.EquipmentSlot;
public interface EquippableComponent {
    EquipmentSlot getSlot();
    void setSlot(EquipmentSlot slot);
    NamespacedKey getModel();
    void setModel(NamespacedKey key);
    void setDispensable(boolean value);
    void setEquipOnInteract(boolean value);
    void setDamageOnHurt(boolean value);
    void setSwappable(boolean value);
}
