package io.papermc.paper.block;
/** Compile-only portion of Paper's TileStateInventoryHolder API used by the tests. */
public interface TileStateInventoryHolder extends org.bukkit.block.TileState, org.bukkit.inventory.InventoryHolder {
    org.bukkit.inventory.Inventory getSnapshotInventory();
}
