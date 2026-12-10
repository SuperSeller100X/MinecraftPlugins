package org.bukkit.inventory.meta;
public class StubBundleMeta extends StubItemMeta implements BundleMeta {
    private final java.util.List<org.bukkit.inventory.ItemStack> items = new java.util.ArrayList<>();
    public boolean hasItems() { return !items.isEmpty(); }
    public java.util.List<org.bukkit.inventory.ItemStack> getItems() { return java.util.List.copyOf(items); }
    public void setItems(java.util.List<org.bukkit.inventory.ItemStack> contents) { items.clear(); if(contents!=null) items.addAll(contents); }
    public void addItem(org.bukkit.inventory.ItemStack item) { items.add(item); }
}
