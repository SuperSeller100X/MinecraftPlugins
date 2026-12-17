package org.bukkit.inventory;
public interface InventoryView {
    Inventory getTopInventory();
    default org.bukkit.entity.HumanEntity getPlayer() { return null; }
    Inventory getBottomInventory();
    ItemStack getCursor();
    void setCursor(ItemStack stack);
}
