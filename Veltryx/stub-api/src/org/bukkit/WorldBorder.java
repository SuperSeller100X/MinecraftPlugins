package org.bukkit;

/** Compile-only subset of Paper's world border. */
public interface WorldBorder {
    boolean isInside(Location location);
    Location getCenter();
    double getSize();
}
