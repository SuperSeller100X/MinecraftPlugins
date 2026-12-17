package org.bukkit.block;
/** Compile-only portion of Paper's TileState API used by the tests. */
public interface TileState extends BlockState {
    org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer();
}
