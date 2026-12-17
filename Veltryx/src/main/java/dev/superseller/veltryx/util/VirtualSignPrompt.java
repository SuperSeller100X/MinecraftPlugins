package dev.superseller.veltryx.util;

import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import io.papermc.paper.math.Position;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;

/** A Paper virtual sign: packets only, never sets or replaces any world block. */
public final class VirtualSignPrompt implements Listener {
    private record Pending(Location position, Consumer<String> accepted, Runnable cancelled,
                           Object ticket, java.util.concurrent.atomic.AtomicBoolean claimed) { }
    private record SignPosition(org.bukkit.World world, int x, int y, int z) {
        static SignPosition of(Location at) {
            return new SignPosition(at.getWorld(), at.getBlockX(), at.getBlockY(), at.getBlockZ());
        }
    }
    // Sign-response packets contain coordinates but no world or session ID.
    private record SignCoordinates(int x, int y, int z) {
        static SignCoordinates of(Location at) { return new SignCoordinates(at.getBlockX(), at.getBlockY(), at.getBlockZ()); }
    }
    private static final long RETIRED_MILLIS = 10_000L;
    private final Map<UUID, Pending> pending = new ConcurrentHashMap<>();
    private final Map<UUID, Map<SignCoordinates, Long>> recent = new ConcurrentHashMap<>();
    private final Map<UUID, java.util.concurrent.atomic.AtomicInteger> sequences = new ConcurrentHashMap<>();
    private final Map<UUID, Object> tickets = new ConcurrentHashMap<>();
    private Consumer<Player> cancelOther = player -> { };
    public void attachPromptCancellation(Consumer<Player> cancel) { this.cancelOther = cancel; }

    /** Must be invoked on the player's region thread. The editor opens on the next tick. */
    public void ask(Player player, String hint, Consumer<String> accepted, Runnable cancelled) {
        cancelOther.accept(player);
        cancelPending(player);
        Object ticket = new Object();
        tickets.put(player.getUniqueId(), ticket);
        PlatformScheduler.runForPlayer(player, () -> {
            if (tickets.get(player.getUniqueId()) != ticket) return;
            cancelOther.accept(player);
            if (tickets.get(player.getUniqueId()) != ticket) return;
            player.closeInventory();
            Location at = player.getLocation();
            Location block = choosePosition(player.getUniqueId(), at);
            if (block == null) {
                tickets.remove(player.getUniqueId(), ticket);
                player.sendMessage(Txt.legacy("§cPlease wait a moment or move before opening another sign."));
                cancelled.run();
                return;
            }
            Pending session = new Pending(block, accepted, cancelled, ticket, new java.util.concurrent.atomic.AtomicBoolean());
            pending.put(player.getUniqueId(), session);
            recent.computeIfAbsent(player.getUniqueId(), ignored -> new ConcurrentHashMap<>())
                    .put(SignCoordinates.of(block), Long.MAX_VALUE);
            try {
                player.sendBlockChange(block, Material.OAK_SIGN.createBlockData());
                player.sendSignChange(block, new String[]{"", "^^^^^^^^^^^^^^^", hint, ""});
                player.openVirtualSign(Position.block(block.getBlockX(), block.getBlockY(), block.getBlockZ()), Side.FRONT);
            } catch (RuntimeException ex) {
                pending.remove(player.getUniqueId(), session);
                tickets.remove(player.getUniqueId(), ticket);
                retire(player.getUniqueId(), block);
                restore(player, block);
                cancelled.run();
                java.util.logging.Logger.getLogger(VirtualSignPrompt.class.getName()).log(
                        java.util.logging.Level.WARNING, "Could not open virtual sign", ex);
            }
        });
    }
    /** Cancel this and the other private prompts before opening a command menu. */
    public void cancelAll(Player player) { cancelOther.accept(player); cancelPending(player); }

    /** Invalidate an editor without invoking its callback (drafts remain reclaimable). */
    public void cancelPending(Player player) {
        tickets.remove(player.getUniqueId());
        Pending session = pending.remove(player.getUniqueId());
        if (session != null) { retire(player.getUniqueId(), session.position()); restore(player, session.position()); }
    }
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onSign(UncheckedSignChangeEvent event) {
        Player player = event.getPlayer(); UUID id = player.getUniqueId();
        var pos = event.getEditedBlockPosition();
        SignPosition received = new SignPosition(player.getWorld(), pos.blockX(), pos.blockY(), pos.blockZ());
        Pending session = pending.get(id);
        boolean current = session != null && received.equals(SignPosition.of(session.position()));
        Map<SignCoordinates, Long> history = recent.get(id);
        Long until = history == null ? null : history.get(new SignCoordinates(pos.blockX(), pos.blockY(), pos.blockZ()));
        boolean recentlyRetired = until != null && until >= System.currentTimeMillis();
        if (!current && !recentlyRetired) return;
        // Intercept current and delayed packets, even if a real sign occupies the coordinates.
        // A previous plugin's cancellation must never publish a price or change a preference.
        boolean alreadyCancelled = event.isCancelled();
        event.setCancelled(true);
        if (!current || event.getSide() != Side.FRONT || !session.claimed().compareAndSet(false, true)) return;
        String text = event.lines().isEmpty() ? "" : PlainTextComponentSerializer.plainText().serialize(event.lines().get(0)).trim();
        PlatformScheduler.runForPlayer(player, () -> {
            if (!pending.remove(id, session)) return;
            if (!tickets.remove(id, session.ticket())) return;
            retire(id, session.position());
            restore(player, session.position());
            if (alreadyCancelled || text.isEmpty() || text.equalsIgnoreCase("cancel")) session.cancelled().run();
            else session.accepted().accept(text);
        });
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(org.bukkit.event.inventory.InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) cancelAll(player);
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onCommand(org.bukkit.event.player.PlayerCommandPreprocessEvent event) { cancelAll(event.getPlayer()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(org.bukkit.event.player.PlayerTeleportEvent event) { cancelAll(event.getPlayer()); }
    @EventHandler public void onQuit(PlayerQuitEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        tickets.remove(id); pending.remove(id); recent.remove(id); sequences.remove(id);
    }

    /**
     * Use a fresh, nearby location in the player's loaded chunk. Never reuse a
     * recently retired position just because the pool is exhausted: an old
     * response contains no session ID and could otherwise complete a new form.
     */
    private Location choosePosition(UUID player, Location at) {
        org.bukkit.World world = at.getWorld();
        if (world == null) return null;
        int chunkX = at.getBlockX() >> 4, chunkZ = at.getBlockZ() >> 4;
        if (!Bukkit.isOwnedByCurrentRegion(world, chunkX, chunkZ) || !world.isChunkLoaded(chunkX, chunkZ)) return null;
        int minY = world.getMinHeight(), maxY = world.getMaxHeight();
        if (maxY <= minY) return null;
        int y = Math.max(minY, Math.min(maxY - 1, at.getBlockY()));
        Map<SignCoordinates, Long> history = recent.computeIfAbsent(player, ignored -> new ConcurrentHashMap<>());
        long now = System.currentTimeMillis();
        history.entrySet().removeIf(e -> e.getValue() < now);
        var sequence = sequences.computeIfAbsent(player, ignored -> new java.util.concurrent.atomic.AtomicInteger());
        for (int attempt = 0; attempt < 147; attempt++) {
            int slot = Math.floorMod(sequence.getAndIncrement() + 24, 147);
            int layer = slot / 49, horizontal = slot % 49;
            int candidateY = y + (layer == 1 ? 1 : layer == 2 ? -1 : 0);
            int x = at.getBlockX() + horizontal % 7 - 3;
            int z = at.getBlockZ() + horizontal / 7 - 3;
            if (candidateY < minY || candidateY >= maxY || (x >> 4) != chunkX || (z >> 4) != chunkZ) continue;
            Location candidate = new Location(world, x, candidateY, z);
            if (!history.containsKey(SignCoordinates.of(candidate))) return candidate;
        }
        return null;
    }
    private void retire(UUID player, Location at) {
        Map<SignCoordinates, Long> history = recent.get(player);
        if (history != null) history.put(SignCoordinates.of(at), System.currentTimeMillis() + RETIRED_MILLIS);
    }

    private void restore(Player player, Location at) {
        if (at.getWorld() == null || !player.isOnline() || player.getWorld() != at.getWorld()) return;
        Runnable read = () -> {
            try {
                if (!at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) return;
                org.bukkit.block.Block block = at.getBlock();
                BlockData data = block.getBlockData();
                org.bukkit.block.BlockState state = block.getState();
                Runnable send = () -> {
                    try {
                        Pending active = pending.get(player.getUniqueId());
                        if (!player.isOnline() || player.getWorld() != at.getWorld()
                                || (active != null && SignPosition.of(active.position()).equals(SignPosition.of(at)))) return;
                        player.sendBlockChange(at, data);
                        // A fake sign can replace the client's view of a real block entity. Restore its data too.
                        if (state instanceof org.bukkit.block.TileState tile) player.sendBlockUpdate(at, tile);
                    } catch (RuntimeException ex) { logRestoreFailure(ex); }
                };
                if (Bukkit.isOwnedByCurrentRegion(player)) send.run();
                else PlatformScheduler.runForPlayer(player, send);
            } catch (RuntimeException ex) { logRestoreFailure(ex); }
        };
        try {
            if (Bukkit.isOwnedByCurrentRegion(at.getWorld(), at.getBlockX() >> 4, at.getBlockZ() >> 4)) read.run();
            else PlatformScheduler.runForLocation(at, read);
        } catch (RuntimeException ex) { logRestoreFailure(ex); }
    }
    private static void logRestoreFailure(RuntimeException ex) {
        java.util.logging.Logger.getLogger(VirtualSignPrompt.class.getName()).log(
                java.util.logging.Level.WARNING, "Could not restore a virtual-sign client view", ex);
    }

}
