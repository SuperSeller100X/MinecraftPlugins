package org.bukkit.inventory.meta;
public class StubBlockStateMeta extends StubItemMeta implements BlockStateMeta {
    private org.bukkit.block.BlockState state;
    public boolean hasBlockState() { return state != null; }
    public org.bukkit.block.BlockState getBlockState() { return state; }
    public void setBlockState(org.bukkit.block.BlockState state) { this.state=state; }
}
