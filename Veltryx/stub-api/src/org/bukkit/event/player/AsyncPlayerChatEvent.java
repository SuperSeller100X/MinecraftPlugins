package org.bukkit.event.player;

import org.bukkit.event.Cancellable;

public class AsyncPlayerChatEvent extends PlayerEvent implements Cancellable {
    private boolean cancelled;
    @Override public void setCancelled(boolean cancelled) { this.cancelled = cancelled; }
    @Override public boolean isCancelled() { return cancelled; }
    public void setFormat(String format) {}
    public String getMessage() { return ""; }
    public void setMessage(String message) {}
}
