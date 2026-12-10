package io.papermc.paper.event.packet;
public class UncheckedSignChangeEvent extends org.bukkit.event.player.PlayerEvent implements org.bukkit.event.Cancellable {
 private final org.bukkit.entity.Player player;
 private final io.papermc.paper.math.BlockPosition position;
 private final org.bukkit.block.sign.Side side;
 private final java.util.List<net.kyori.adventure.text.Component> text;
 private boolean cancelled;
 public UncheckedSignChangeEvent() { this(null, null, org.bukkit.block.sign.Side.FRONT, java.util.List.of()); }
 public UncheckedSignChangeEvent(org.bukkit.entity.Player player, io.papermc.paper.math.BlockPosition position,
         org.bukkit.block.sign.Side side, java.util.List<net.kyori.adventure.text.Component> text) {
  this.player=player; this.position=position; this.side=side; this.text=text;
 }
 @Override public org.bukkit.entity.Player getPlayer(){return player;}
 public io.papermc.paper.math.BlockPosition getEditedBlockPosition(){return position;}
 public org.bukkit.block.sign.Side getSide(){return side;}
 public java.util.List<net.kyori.adventure.text.Component> lines(){return text;}
 public boolean isCancelled(){return cancelled;} public void setCancelled(boolean value){cancelled=value;}
}
