package org.bukkit.inventory.view;
public interface AnvilView extends org.bukkit.inventory.InventoryView {
    @Override org.bukkit.inventory.AnvilInventory getTopInventory();
    String getRenameText();
    void setRepairCost(int levels);
}
