package dev.superseller.veltryx.collectibles;

import java.util.List;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;

/** Add future collectibles here; ownership and delivery use their stable ids. */
public final class CollectibleCatalog {
    public record Entry(String id, Material material, NamespacedKey model, String displayName) { }
    private static final List<Entry> ENTRIES = List.of(
            new Entry("christmas_hat", Material.LEATHER_HELMET,
                    java.util.Objects.requireNonNull(NamespacedKey.fromString("veltryx:christmas_hat")),
                    "§cC§fh§cr§fi§cs§ft§cm§fa§cs §fH§ca§ft"));
    public List<Entry> all() { return ENTRIES; }
    public Entry find(String id) {
        if (id == null) return null;
        for (Entry entry : ENTRIES) if (entry.id().equals(id)) return entry;
        return null;
    }
    public boolean knownModel(NamespacedKey model) {
        if (model == null) return false;
        for (Entry entry : ENTRIES) if (entry.model().equals(model)) return true;
        return false;
    }
}
