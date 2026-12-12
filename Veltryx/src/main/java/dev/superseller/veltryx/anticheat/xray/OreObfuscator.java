package dev.superseller.veltryx.anticheat.xray;

import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;

/**
 * Anti-xray block obfuscation. Client-side only — the real world is never
 * modified.
 *
 * <p>Only fully enclosed ores in the configured y-range are faked. An ore
 * next to air, water, glass or any other non-occluding block stays visible,
 * including with an older config that requested hiding exposed ore. Before
 * resending a fake we recheck its current neighbours; ores newly exposed by
 * digging or explosions are restored for viewers that were sent a fake.
 * Chunk packet timing is best-effort, not a replacement for server anti-xray.
 */
public final class OreObfuscator {

    private static final BlockFace[] FACES = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST,
            BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };

    /** One hidden ore block: position, real type and the fake sent to clients. */
    private record Hidden(int x, int y, int z, Material real, BlockData fake) {
    }

    /** Per-player client-side state. */
    private record Position(UUID world, long block) { }
    private record ChunkPosition(UUID world, int x, int z) { }
    private record Changed(World world, int x, int y, int z) { }
    /** Exists only while a region snapshot or its viewer deliveries are pending. */
    private static final class Pending {
        volatile long revision;
        int references; // modified under ConcurrentHashMap.compute for this key
    }
    private static final class PlayerState {
        final Player player;
        final Set<Position> revealed = ConcurrentHashMap.newKeySet();
        // One bit per sent fake instead of a heap object for every ore. The
        // chunk-unload event discards these bits when the client drops a chunk.
        private final Map<ChunkPosition, BitSet> faked = new HashMap<>();
        private final Map<ChunkPosition, Long> sent = new HashMap<>();
        private long generation;
        volatile long lastSweepMillis;

        PlayerState(Player player) { this.player = player; }

        private static ChunkPosition chunk(World world, int x, int z) {
            return new ChunkPosition(world.getUID(), x >> 4, z >> 4);
        }
        private static int bit(World world, int x, int y, int z) {
            return ((y - world.getMinHeight()) << 8) | ((z & 15) << 4) | (x & 15);
        }
        synchronized long chunkSent(World world, int cx, int cz) {
            ChunkPosition chunk = new ChunkPosition(world.getUID(), cx, cz);
            faked.remove(chunk); // the fresh chunk packet replaced prior fakes
            long token = ++generation;
            sent.put(chunk, token);
            return token;
        }
        synchronized boolean currentChunk(World world, int cx, int cz, long token) {
            return java.util.Objects.equals(sent.get(new ChunkPosition(world.getUID(), cx, cz)), token);
        }
        synchronized void chunkUnsent(World world, int cx, int cz) {
            ChunkPosition chunk = new ChunkPosition(world.getUID(), cx, cz);
            sent.remove(chunk);
            faked.remove(chunk);
        }
        synchronized void markFake(World world, int x, int y, int z) {
            faked.computeIfAbsent(chunk(world, x, z), ignored -> new BitSet()).set(bit(world, x, y, z));
        }
        synchronized Long fakeGeneration(World world, int x, int y, int z) {
            ChunkPosition chunk = chunk(world, x, z);
            BitSet bits = faked.get(chunk);
            if (bits == null || !bits.get(bit(world, x, y, z))) return null;
            return sent.getOrDefault(chunk, 0L);
        }
        synchronized boolean removeFakeIfCurrent(World world, int x, int y, int z, long token) {
            if (sent.getOrDefault(chunk(world, x, z), 0L) != token) return false;
            return removeFake(world, x, y, z);
        }
        synchronized boolean removeFake(World world, int x, int y, int z) {
            ChunkPosition chunk = chunk(world, x, z);
            BitSet bits = faked.get(chunk);
            int bit = bit(world, x, y, z);
            if (bits == null || !bits.get(bit)) return false;
            bits.clear(bit);
            if (bits.isEmpty()) faked.remove(chunk);
            return true;
        }
    }

    private final VeltryxConfig config;
    private final Map<UUID, PlayerState> states = new ConcurrentHashMap<>();
    private final Map<Position, Pending> pending = new ConcurrentHashMap<>();
    /** world -> chunk key -> candidate ores in that chunk (computed lazily). */
    private final Map<World, Map<Long, List<Hidden>>> index = new ConcurrentHashMap<>();
    // Only stone, deepslate and netherrack are used; never mutate these data.
    private final Map<Material, BlockData> fakeBlocks = new ConcurrentHashMap<>();

    public OreObfuscator(VeltryxConfig config) {
        this.config = config;
    }

    // ------------------------------------------------------------ pure API

    /** Whether the material is an ore worth hiding. */
    public static boolean isOre(Material material) {
        return switch (material) {
            case COAL_ORE, DEEPSLATE_COAL_ORE,
                 IRON_ORE, DEEPSLATE_IRON_ORE,
                 COPPER_ORE, DEEPSLATE_COPPER_ORE,
                 GOLD_ORE, DEEPSLATE_GOLD_ORE, NETHER_GOLD_ORE,
                 REDSTONE_ORE, DEEPSLATE_REDSTONE_ORE,
                 EMERALD_ORE, DEEPSLATE_EMERALD_ORE,
                 LAPIS_ORE, DEEPSLATE_LAPIS_ORE,
                 DIAMOND_ORE, DEEPSLATE_DIAMOND_ORE,
                 NETHER_QUARTZ_ORE, ANCIENT_DEBRIS -> true;
            default -> false;
        };
    }

    /** The fake block shown in place of a hidden ore. */
    public static Material fakeFor(Material ore) {
        return switch (ore) {
            case DEEPSLATE_COAL_ORE, DEEPSLATE_IRON_ORE, DEEPSLATE_COPPER_ORE,
                 DEEPSLATE_GOLD_ORE, DEEPSLATE_REDSTONE_ORE, DEEPSLATE_EMERALD_ORE,
                 DEEPSLATE_LAPIS_ORE, DEEPSLATE_DIAMOND_ORE -> Material.DEEPSLATE;
            case NETHER_GOLD_ORE, NETHER_QUARTZ_ORE, ANCIENT_DEBRIS -> Material.NETHERRACK;
            default -> Material.STONE;
        };
    }

    /**
     * Counts faces exposed through a non-occluding block. Unknown neighbours
     * (unloaded or owned by another region) count as exposed: they are neither
     * safe to hide nor evidence of suspicious buried-ore mining.
     */
    public static int exposedFaces(Block block) {
        World world = block.getWorld();
        if (world == null) return FACES.length;
        int exposed = 0;
        for (BlockFace face : FACES) {
            int x = block.getX() + face.getModX(), y = block.getY() + face.getModY();
            int z = block.getZ() + face.getModZ();
            if (y < world.getMinHeight() || y >= world.getMaxHeight()
                    || !loadedOwned(world, x >> 4, z >> 4)
                    || !block.getRelative(face).getType().isOccluding()) {
                exposed++;
            }
        }
        return exposed;
    }

    /** Whether all six known neighbours occlude the ore. */
    public static boolean isHidden(Block block) {
        return exposedFaces(block) == 0;
    }

    /** Check ownership before querying chunk state, which is region-owned too. */
    private static boolean loadedOwned(World world, int cx, int cz) {
        return Bukkit.isOwnedByCurrentRegion(world, cx, cz) && world.isChunkLoaded(cx, cz);
    }

    /** Never inspect a different/unloaded region just to hide an ore. */
    private static boolean canHide(Block block, World world) {
        return block.getWorld() == world && isHidden(block);
    }

    private static Position position(World world, Hidden ore) {
        return new Position(world.getUID(), packBlock(ore.x(), ore.y(), ore.z()));
    }

    /** Packs a block position into one long key. */
    public static long packBlock(int x, int y, int z) {
        return ((x & 0x3FFFFFFL) << 38) | ((y & 0xFFFL) << 26) | (z & 0x3FFFFFFL);
    }

    /** Packs a chunk coordinate into one long key. */
    public static long packChunk(int x, int z) {
        return ((x & 0xFFFFFFFFL) << 32) | (z & 0xFFFFFFFFL);
    }

    // ---------------------------------------------------------- entry points

    /**
     * Called when a player's client receives a chunk: all hidden ore in it is
     * faked immediately (plus one safety re-send two ticks later).
     */
    public void chunkSent(Player player, World world, int cx, int cz) {
        if (!config.xrayObfuscation() || player == null || !player.isOnline() || world == null) {
            return;
        }
        PlayerState state = stateFor(player);
        long token = state.chunkSent(world, cx, cz);
        Runnable patch = () -> {
            if (config.xrayObfuscation() && player.isOnline() && states.get(player.getUniqueId()) == state
                    && player.getLocation().getWorld() == world && state.currentChunk(world, cx, cz, token)) {
                patchChunk(player, world, hiddenIn(world, cx, cz), state);
            }
        };
        // The packet event does not promise the player's region. Do not touch
        // the player or read blocks on an arbitrary event thread.
        if (Bukkit.isOwnedByCurrentRegion(player)) patch.run();
        else PlatformScheduler.runForPlayer(player, patch);
        PlatformScheduler.runLater(() -> PlatformScheduler.runForPlayer(player, patch), 2L);
    }

    /** A client dropped this chunk; forget its fakes and invalidate delayed resends. */
    public void chunkUnsent(Player player, World world, int cx, int cz) {
        if (player == null || world == null) return;
        PlayerState state = states.get(player.getUniqueId());
        if (state != null && state.player == player) state.chunkUnsent(world, cx, cz);
    }

    /** Forces an immediate sweep (join / teleport / respawn). */
    public void scanNow(Player player) {
        if (!config.xrayObfuscation()) {
            return;
        }
        stateFor(player).lastSweepMillis = 0;
        scanAround(player);
    }

    /**
     * Throttled near-area sweep: ore within {@code reveal-radius} of the
     * player is shown real (legitimately visible), everything else nearby is
     * re-faked to catch any leak.
     */
    public void scanAround(Player player) {
        if (!config.xrayObfuscation()) {
            return;
        }
        PlayerState state = stateFor(player);
        long now = System.currentTimeMillis();
        if (now - state.lastSweepMillis < config.xrayUpdateIntervalMs()) {
            return;
        }
        state.lastSweepMillis = now;

        Location center = player.getLocation();
        World world = center.getWorld();
        if (world == null) {
            return;
        }
        int reveal = config.xrayRevealRadius();
        int sweep = Math.max(reveal + 2, config.xraySweepRadius());
        double revealSq = (double) reveal * reveal;
        double sweepSq = (double) sweep * sweep;
        double px = center.getX();
        double py = center.getY();
        double pz = center.getZ();

        int pcx = center.getBlockX() >> 4;
        int pcz = center.getBlockZ() >> 4;
        int chunkRange = (sweep >> 4) + 1;
        for (int dx = -chunkRange; dx <= chunkRange; dx++) {
            for (int dz = -chunkRange; dz <= chunkRange; dz++) {
                if (!loadedOwned(world, pcx + dx, pcz + dz)) {
                    continue;
                }
                for (Hidden hidden : hiddenIn(world, pcx + dx, pcz + dz)) {
                    Position key = position(world, hidden);
                    Block block = world.getBlockAt(hidden.x(), hidden.y(), hidden.z());
                    if (block.getType() != hidden.real()) {
                        state.removeFake(world, hidden.x(), hidden.y(), hidden.z());
                        invalidateChunk(world, hidden.x(), hidden.z());
                        continue;
                    }
                    if (!canHide(block, world)) {
                        if (state.removeFake(world, hidden.x(), hidden.y(), hidden.z())) {
                            state.revealed.add(key);
                            sendReal(player, world, hidden);
                        }
                        continue;
                    }
                    double ddx = hidden.x() + 0.5 - px;
                    double ddy = hidden.y() + 0.5 - py;
                    double ddz = hidden.z() + 0.5 - pz;
                    double distSq = ddx * ddx + ddy * ddy + ddz * ddz;
                    if (distSq <= revealSq) {
                        if (state.revealed.add(key)) {
                            state.removeFake(world, hidden.x(), hidden.y(), hidden.z());
                            sendReal(player, world, hidden);
                        }
                    } else if (distSq <= sweepSq && !state.revealed.contains(key)) {
                        sendFake(player, world, hidden, state);
                    }
                }
            }
        }
    }

    /**
     * Reveals the real state of hidden ore around a block to one player (call
     * when the player digs/interacts near them) and remembers the reveal so
     * nothing flickers afterwards.
     */
    public void revealAround(Player player, Location center, int radius) {
        if (!config.xrayObfuscation() || center.getWorld() == null) {
            return;
        }
        World world = center.getWorld();
        PlayerState state = stateFor(player);
        int cx = center.getBlockX() >> 4;
        int cz = center.getBlockZ() >> 4;
        int range = (radius >> 4) + 1;
        for (int dx = -range; dx <= range; dx++) {
            for (int dz = -range; dz <= range; dz++) {
                if (!loadedOwned(world, cx + dx, cz + dz)) {
                    continue;
                }
                for (Hidden hidden : hiddenIn(world, cx + dx, cz + dz)) {
                    if (Math.abs(hidden.x() - center.getBlockX()) > radius
                            || Math.abs(hidden.y() - center.getBlockY()) > radius
                            || Math.abs(hidden.z() - center.getBlockZ()) > radius) {
                        continue;
                    }
                    Position key = position(world, hidden);
                    state.revealed.add(key);
                    state.removeFake(world, hidden.x(), hidden.y(), hidden.z());
                    sendReal(player, world, hidden);
                }
            }
        }
    }

    /** Recheck one changed block, including across a Folia region boundary. */
    public void blockChanged(Block changed) {
        if (changed != null) blocksChanged(List.of(changed));
    }

    /**
     * Recheck neighbours after block changes, explosions and piston movement. Grouping
     * the changed blocks prevents an explosion from scheduling the same ore
     * repeatedly. The event fires before the world changes, so take the actual
     * block-data snapshot on the ore's owning region on the next tick.
     */
    public void blocksChanged(Iterable<Block> changedBlocks) {
        if (!config.xrayObfuscation() || changedBlocks == null) return;
        List<Changed> changes = new ArrayList<>();
        Set<Position> affected = new HashSet<>();
        for (Block changed : changedBlocks) {
            if (changed == null || changed.getWorld() == null) continue;
            World world = changed.getWorld();
            int x = changed.getX(), y = changed.getY(), z = changed.getZ();
            changes.add(new Changed(world, x, y, z));
            // The index stores ore positions, not exposure. Ordinary stone
            // edits need no costly full-chunk rescan. Ore placement/removal or
            // movement does; include adjacent chunks for a pushed boundary ore.
            boolean owned = Bukkit.isOwnedByCurrentRegion(world, x >> 4, z >> 4);
            if (!owned || (world.isChunkLoaded(x >> 4, z >> 4) && isOre(changed.getType()))) {
                invalidateChunk(world, x, z);
                for (BlockFace face : FACES) invalidateChunk(world, x + face.getModX(), z + face.getModZ());
            }
            affected.add(new Position(world.getUID(), packBlock(x, y, z)));
            for (BlockFace face : FACES) {
                int ny = y + face.getModY();
                if (ny >= world.getMinHeight() && ny < world.getMaxHeight()) {
                    affected.add(new Position(world.getUID(), packBlock(x + face.getModX(), ny, z + face.getModZ())));
                }
            }
        }
        // A snapshot queued on another player region must not restore an old
        // ore after that block or one of its neighbours has changed again.
        for (Position key : affected) invalidatePending(key);
        Set<Position> checked = new HashSet<>();
        for (Changed changed : changes) {
            World world = changed.world();
            for (BlockFace face : FACES) {
                int x = changed.x() + face.getModX(), y = changed.y() + face.getModY();
                int z = changed.z() + face.getModZ();
                if (y < world.getMinHeight() || y >= world.getMaxHeight()) continue;
                Position key = new Position(world.getUID(), packBlock(x, y, z));
                if (!checked.add(key)) continue;
                // A foreign region must do even the loaded/ore checks itself.
                if (Bukkit.isOwnedByCurrentRegion(world, x >> 4, z >> 4)
                        && (!world.isChunkLoaded(x >> 4, z >> 4) || !isOre(world.getBlockAt(x, y, z).getType()))) continue;
                Location location = new Location(world, x, y, z);
                try {
                    PlatformScheduler.runForLocation(location, () -> recheck(world, x, y, z, key, location));
                } catch (RuntimeException ignored) {
                    // A later sweep can still restore the block if its region
                    // retires between the event and scheduling.
                }
            }
        }
    }

    private void recheck(World world, int x, int y, int z, Position key, Location location) {
        if (!config.xrayObfuscation() || !loadedOwned(world, x >> 4, z >> 4)) return;
        Pending guard = retainPending(key);
        long revision = guard.revision;
        try {
            Block current = world.getBlockAt(x, y, z);
            if (!isOre(current.getType()) || canHide(current, world)) return;
            BlockData real = current.getBlockData();
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                UUID id = viewer.getUniqueId();
                PlayerState state = states.get(id);
                // Avoid scheduling work for viewers who were never sent a fake.
                if (state == null || state.player != viewer) continue;
                Long token = state.fakeGeneration(world, x, y, z);
                if (token == null) continue;
                retainPending(key); // held until this task runs or its entity retires
                boolean accepted = false;
                try {
                    accepted = PlatformScheduler.tryRunForPlayer(viewer, () -> {
                        try {
                            if (guard.revision != revision || !config.xrayObfuscation() || !viewer.isOnline()
                                    || states.get(id) != state || viewer.getLocation().getWorld() != world
                                    || !state.removeFakeIfCurrent(world, x, y, z, token)) return;
                            state.revealed.add(key);
                            viewer.sendBlockChange(location, real);
                        } finally { releasePending(key, guard); }
                    }, () -> releasePending(key, guard));
                } finally {
                    if (!accepted) releasePending(key, guard);
                }
            }
        } finally { releasePending(key, guard); }
    }

    /** Forget only this connection, not a newer login with the same UUID. */
    public void forget(Player player) {
        if (player == null) return;
        states.computeIfPresent(player.getUniqueId(), (id, state) -> state.player == player ? null : state);
    }

    // ------------------------------------------------------------ internals

    private Pending retainPending(Position key) {
        return pending.compute(key, (ignored, current) -> {
            if (current == null) current = new Pending();
            current.references++;
            return current;
        });
    }

    private void releasePending(Position key, Pending expected) {
        pending.computeIfPresent(key, (ignored, current) -> {
            if (current != expected) return current;
            return --current.references == 0 ? null : current;
        });
    }

    private void invalidatePending(Position key) {
        pending.computeIfPresent(key, (ignored, current) -> {
            current.revision++;
            return current;
        });
    }

    private PlayerState stateFor(Player player) {
        return states.compute(player.getUniqueId(), (id, state) ->
                state != null && state.player == player ? state : new PlayerState(player));
    }

    private void patchChunk(Player player, World world, List<Hidden> hidden, PlayerState state) {
        for (Hidden ore : hidden) {
            int cx = ore.x() >> 4, cz = ore.z() >> 4;
            if (!loadedOwned(world, cx, cz)) continue;
            Position key = position(world, ore);
            if (!state.revealed.contains(key)) sendFake(player, world, ore, state);
        }
    }

    private void sendFake(Player player, World world, Hidden ore, PlayerState state) {
        Position key = position(world, ore);
        Block block = world.getBlockAt(ore.x(), ore.y(), ore.z());
        if (block.getType() != ore.real()) {
            state.removeFake(world, ore.x(), ore.y(), ore.z());
            invalidateChunk(world, ore.x(), ore.z());
            return;
        }
        // Exposure can change between the chunk packet and its resend. Send
        // the real state explicitly even if the chunk packet was obfuscated by
        // the server; remember it permanently only if we previously faked it.
        if (!canHide(block, world)) {
            if (state.removeFake(world, ore.x(), ore.y(), ore.z())) state.revealed.add(key);
            player.sendBlockChange(block.getLocation(), block.getBlockData());
            return;
        }
        player.sendBlockChange(block.getLocation(), ore.fake());
        state.markFake(world, ore.x(), ore.y(), ore.z());
    }

    private void sendReal(Player player, World world, Hidden ore) {
        Block block = world.getBlockAt(ore.x(), ore.y(), ore.z());
        if (block.getType() != ore.real()) {
            invalidateChunk(world, ore.x(), ore.z());
            return;
        }
        player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    private void invalidateChunk(World world, int blockX, int blockZ) {
        Map<Long, List<Hidden>> chunks = index.get(world);
        if (chunks != null) {
            chunks.remove(packChunk(blockX >> 4, blockZ >> 4));
        }
    }

    private List<Hidden> hiddenIn(World world, int cx, int cz) {
        if (!loadedOwned(world, cx, cz)) return List.of();
        Map<Long, List<Hidden>> chunks = index.computeIfAbsent(world, w -> new ConcurrentHashMap<>());
        long key = packChunk(cx, cz);
        List<Hidden> cached = chunks.get(key);
        if (cached != null) {
            return cached;
        }
        if (!loadedOwned(world, cx, cz)) {
            return List.of();
        }
        List<Hidden> found = scanChunk(world, cx, cz);
        if (chunks.size() > 8192) {
            chunks.clear(); // bounded memory; entries recompute lazily
        }
        chunks.put(key, found);
        return found;
    }

    private List<Hidden> scanChunk(World world, int cx, int cz) {
        int minY = Math.max(config.xrayScanYMin(), world.getMinHeight());
        int maxY = Math.min(config.xrayScanYMax(), world.getMaxHeight() - 1);
        int baseX = cx << 4;
        int baseZ = cz << 4;
        List<Hidden> found = new ArrayList<>();
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                for (int y = minY; y <= maxY; y++) {
                    Block block = world.getBlockAt(baseX + x, y, baseZ + z);
                    Material type = block.getType();
                    if (isOre(type)) {
                        Material fake = fakeFor(type);
                        found.add(new Hidden(baseX + x, y, baseZ + z, type,
                                fakeBlocks.computeIfAbsent(fake, Material::createBlockData)));
                    }
                }
            }
        }
        return List.copyOf(found);
    }
}
