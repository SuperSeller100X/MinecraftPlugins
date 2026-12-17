package org.bukkit.block;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/** Detached in-memory container snapshot for offline tests. */
public final class StubContainerState implements BlockState, TestSnapshotCopy, InventoryHolder {
    private final Contents contents;
    public StubContainerState(int size) { contents = new Contents(this, size); }
    public Block getBlock() { return null; }
    public boolean update(boolean force, boolean physics) { return true; }
    public Inventory getInventory() { return contents; }
    public BlockState testCopy() {
        StubContainerState copy = new StubContainerState(contents.getSize());
        for (int i=0;i<contents.getSize();i++) if (contents.getItem(i)!=null) copy.contents.setItem(i, contents.getItem(i).clone());
        return copy;
    }
    private static final class Contents implements Inventory {
        private final InventoryHolder holder; private final ItemStack[] items;
        Contents(InventoryHolder holder,int size) { this.holder=holder; items=new ItemStack[size]; }
        public void setItem(int i,ItemStack item){items[i]=item;} public ItemStack getItem(int i){return items[i];}
        public int getSize(){return items.length;} public ItemStack[] getContents(){return items;}
        public InventoryHolder getHolder(){return holder;}
    }
}
