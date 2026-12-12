package org.bukkit.inventory.meta;
public class StubBlockStateMeta extends StubItemMeta implements BlockStateMeta {
    private org.bukkit.block.BlockState state;
    private String opaqueData; // Unknown raw block-entity data omitted by the snapshot API.
    public String testOpaqueData() { return opaqueData; }
    public void testOpaqueData(String value) { opaqueData = value; }
    public boolean hasBlockState() { return state != null; }
    public org.bukkit.block.BlockState getBlockState() {
        return state instanceof org.bukkit.block.TestSnapshotCopy copy ? copy.testCopy() : state;
    }
    public void setBlockState(org.bukkit.block.BlockState state) {
        this.state=state instanceof org.bukkit.block.TestSnapshotCopy copy ? copy.testCopy() : state;
        this.opaqueData=null;
    }
}
