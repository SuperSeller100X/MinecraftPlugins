package org.bukkit.event.player;
import org.bukkit.event.Cancellable;
/** Offline-only event double. */
public class PlayerToggleSprintEvent extends PlayerEvent implements Cancellable {
    private boolean cancelled;
    public boolean isSprinting() { return false; }
    @Override public boolean isCancelled() { return cancelled; }
    @Override public void setCancelled(boolean value) { cancelled = value; }
}
