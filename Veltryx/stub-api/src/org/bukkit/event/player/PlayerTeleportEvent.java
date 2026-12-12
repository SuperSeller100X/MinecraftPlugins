package org.bukkit.event.player;

import org.bukkit.Location;
import org.bukkit.event.Cancellable;

public class PlayerTeleportEvent extends PlayerEvent implements Cancellable {
    public enum TeleportCause { PLUGIN, COMMAND, UNKNOWN }
    private boolean cancelled;
    public Location getFrom() { return null; }
    public Location getTo() { return null; }
    public TeleportCause getCause() { return TeleportCause.UNKNOWN; }
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public boolean isCancelled() { return cancelled; }
}
