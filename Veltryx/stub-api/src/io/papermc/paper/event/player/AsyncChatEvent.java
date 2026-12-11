package io.papermc.paper.event.player;

public class AsyncChatEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
    private boolean cancelled;
    private io.papermc.paper.chat.ChatRenderer renderer;
    public boolean isCancelled() { return cancelled; }
    public void setCancelled(boolean value) { cancelled = value; }
    public io.papermc.paper.chat.ChatRenderer renderer() { return renderer; }
    public void renderer(io.papermc.paper.chat.ChatRenderer value) { renderer = value; }
}
