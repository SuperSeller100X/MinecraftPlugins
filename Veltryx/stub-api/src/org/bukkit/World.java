package org.bukkit;

import org.bukkit.block.Block;

public interface World {
    Block getBlockAt(int x, int y, int z);
    <T> T spawn(Location location, Class<T> clazz, java.util.function.Consumer<T> function);
    void spawnParticle(Particle particle, double x, double y, double z, int count);
    default void spawnParticle(Particle particle, double x, double y, double z, int count,
                               double offsetX, double offsetY, double offsetZ, double extra) {
        spawnParticle(particle, x, y, z, count);
    }
    org.bukkit.entity.Item dropItemNaturally(Location location, org.bukkit.inventory.ItemStack stack);
    org.bukkit.entity.Item dropItem(Location location, org.bukkit.inventory.ItemStack stack,
                                    java.util.function.Consumer<? super org.bukkit.entity.Item> function);
    default void playSound(Location location, String sound, SoundCategory category, float volume, float pitch) {}
    boolean hasStorm();
    boolean isChunkLoaded(int x, int z);
    default Chunk getChunkAt(int x, int z) { return null; }
    default Location getSpawnLocation() { return null; }
    int getMinHeight();
    int getMaxHeight();
    int getHighestBlockYAt(int x, int z);
    default int getHighestBlockYAt(int x, int z, HeightMap heightMap) { return getHighestBlockYAt(x, z); }
    default java.util.concurrent.CompletableFuture<Chunk> getChunkAtAsync(int x, int z, boolean generate) {
        return java.util.concurrent.CompletableFuture.completedFuture(getChunkAt(x, z));
    }
    WorldBorder getWorldBorder();
    Environment getEnvironment();
    enum Environment { NORMAL, NETHER, THE_END, CUSTOM }
    String getName();
    java.util.UUID getUID();
    org.bukkit.util.StructureSearchResult locateNearestStructure(Location origin, org.bukkit.generator.structure.Structure structure, int radius, boolean unexplored);
}
