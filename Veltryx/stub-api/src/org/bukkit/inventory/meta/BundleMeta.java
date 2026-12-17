package org.bukkit.inventory.meta;
public interface BundleMeta extends ItemMeta {
    boolean hasItems();
    java.util.List<org.bukkit.inventory.ItemStack> getItems();
    void setItems(java.util.List<org.bukkit.inventory.ItemStack> items);
    void addItem(org.bukkit.inventory.ItemStack item);
}
