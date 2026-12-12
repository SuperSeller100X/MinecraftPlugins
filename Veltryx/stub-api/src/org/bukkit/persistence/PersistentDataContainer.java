package org.bukkit.persistence;
import org.bukkit.NamespacedKey;
public interface PersistentDataContainer {
    <T, Z> void set(NamespacedKey key, PersistentDataType<T, Z> type, Z value);
    <T, Z> Z get(NamespacedKey key, PersistentDataType<T, Z> type);
    <T, Z> T getOrDefault(NamespacedKey key, PersistentDataType<T, Z> type, T def);
    java.util.Set<NamespacedKey> getKeys();
    void remove(NamespacedKey key);
    <T, Z> boolean has(NamespacedKey key, PersistentDataType<T, Z> type);
    boolean has(NamespacedKey key);
}
