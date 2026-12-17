package org.bukkit.inventory.meta;
public interface BlockStateMeta extends ItemMeta {
    boolean hasBlockState();
    org.bukkit.block.BlockState getBlockState();
    void setBlockState(org.bukkit.block.BlockState state);
}
