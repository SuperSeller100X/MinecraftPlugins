package org.bukkit.inventory.meta;

import java.util.List;
import net.kyori.adventure.text.Component;

public interface ItemMeta {
    void displayName(Component name);
    default Component displayName() { return null; }
    default boolean hasItemName() { return false; }
    default Component itemName() { return null; }
    default void itemName(Component name) { }
    void lore(List<Component> lines);
    List<Component> lore();
    default boolean hasItemModel() { return getItemModel() != null; }
    default org.bukkit.NamespacedKey getItemModel() { return null; }
    default void setItemModel(org.bukkit.NamespacedKey model) {}
    default boolean hasEquippable() { return false; }
    default org.bukkit.inventory.meta.components.EquippableComponent getEquippable() { return new org.bukkit.inventory.meta.components.StubEquippableComponent(); }
    default void setEquippable(org.bukkit.inventory.meta.components.EquippableComponent component) {}
    default void setMaxStackSize(Integer max) {}
    default boolean hasAttributeModifiers() { return false; }
    default boolean isUnbreakable() { return false; }
    default void setUnbreakable(boolean value) { }
    default boolean hasCustomModelDataComponent() { return false; }
    default void setCustomModelData(Integer data) {}
    boolean addEnchant(org.bukkit.enchantments.Enchantment enchantment, int level, boolean ignoreLevelRestrictions);
    default boolean removeEnchant(org.bukkit.enchantments.Enchantment enchantment) { return false; }
    java.util.Map<org.bukkit.enchantments.Enchantment, Integer> getEnchants();
    org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer();
}
