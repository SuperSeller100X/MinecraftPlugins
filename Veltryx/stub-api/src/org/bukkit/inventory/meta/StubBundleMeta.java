package org.bukkit.inventory.meta;
public class StubBundleMeta extends StubItemMeta implements BundleMeta {
    private final java.util.List<org.bukkit.inventory.ItemStack> items = new java.util.ArrayList<>();
    public boolean hasItems() { return !items.isEmpty(); }
    public java.util.List<org.bukkit.inventory.ItemStack> getItems() {
        return items.stream().map(org.bukkit.inventory.ItemStack::clone).toList();
    }
    public void setItems(java.util.List<org.bukkit.inventory.ItemStack> contents) {
        items.clear(); if(contents!=null) for(var item:contents) items.add(item.clone());
    }
    public void addItem(org.bukkit.inventory.ItemStack item) { items.add(item.clone()); }
}
