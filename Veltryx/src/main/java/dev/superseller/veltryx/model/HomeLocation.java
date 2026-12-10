package dev.superseller.veltryx.model;

import java.util.UUID;

/** A named home; slot zero means it has not yet been assigned a numbered GUI slot. */
public record HomeLocation(UUID owner, String name, String world,
                           double x, double y, double z, float yaw, float pitch, int slot) {
    public HomeLocation(UUID owner, String name, String world,
                        double x, double y, double z, float yaw, float pitch) {
        this(owner, name, world, x, y, z, yaw, pitch, 0);
    }
    public HomeLocation withSlot(int newSlot) {
        return new HomeLocation(owner, name, world, x, y, z, yaw, pitch, newSlot);
    }
}
