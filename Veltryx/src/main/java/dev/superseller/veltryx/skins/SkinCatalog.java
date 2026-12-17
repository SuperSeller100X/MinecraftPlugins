package dev.superseller.veltryx.skins;

import dev.superseller.veltryx.collectibles.CollectibleCatalog;
import dev.superseller.veltryx.rank.Rank;
import dev.superseller.veltryx.shards.ShardItems;
import dev.superseller.veltryx.util.YamlTextMerge;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Immutable, server-editable definitions. Rank lists are comma-separated IDs. */
public final class SkinCatalog {
    public static final NamespacedKey THEO_MODEL = java.util.Objects.requireNonNull(NamespacedKey.fromString("veltryx:theo_trident"));
    public record Entry(String id, String name, Material material, NamespacedKey model, List<String> ranks) {
        public Entry { ranks = List.copyOf(ranks); }
        /** Rank-based access to Theo and its aliases requires OG; direct grants do not. */
        public boolean ogOnly() { return id.equals("theo_trident") || THEO_MODEL.equals(model); }
    }
    private final List<Entry> entries;
    private final Map<String, Entry> byId;
    private final int ignoredShopEntries;
    private SkinCatalog(List<Entry> entries, int ignoredShopEntries) {
        this.entries = List.copyOf(entries);
        Map<String, Entry> ids = new LinkedHashMap<>();
        for (Entry entry : entries) ids.put(entry.id(), entry);
        byId = Map.copyOf(ids);
        this.ignoredShopEntries = ignoredShopEntries;
    }
    public static SkinCatalog empty() { return new SkinCatalog(List.of(), 0); }
    public List<Entry> entries() { return entries; }
    int ignoredShopEntries() { return ignoredShopEntries; }
    /** The shop item and aliases of its model can never become skin entries. */
    static boolean isShopTrident(String id, NamespacedKey model) {
        return "shard_trident".equalsIgnoreCase(id) || ShardItems.SHARD_TRIDENT_MODEL.equals(model);
    }
    /** Exact ID or case-insensitive display name; IDs take precedence. */
    public Entry find(String input) {
        if (input == null) return null;
        String key = input.trim().toLowerCase(Locale.ROOT);
        Entry result = byId.get(key);
        if (result != null) return result;
        for (Entry entry : entries) if (entry.name().equalsIgnoreCase(input.trim())) return entry;
        return null;
    }
    public static boolean validId(String id) { return id != null && id.matches("[a-z0-9_]{1,32}"); }

    public static SkinCatalog load(Path file) throws IOException, InvalidConfigurationException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (YamlTextMerge.hasDuplicatePaths(text)) throw new IllegalArgumentException("Duplicate skins.yml keys");
        YamlConfiguration yaml = new YamlConfiguration(); yaml.loadFromString(text);
        ConfigurationSection section = yaml.getConfigurationSection("skins");
        if (section == null) {
            if (yaml.getString("skins", null) != null) throw new IllegalArgumentException("skins must be a mapping");
            return empty();
        }
        if (section.getKeys(false).size() > 256) throw new IllegalArgumentException("At most 256 skins are supported");
        Set<String> ids = new HashSet<>(), names = new HashSet<>();
        List<Entry> result = new ArrayList<>();
        CollectibleCatalog collectibles = new CollectibleCatalog();
        int ignoredShopEntries = 0;
        for (String key : section.getKeys(false)) {
            String id = key.toLowerCase(Locale.ROOT);
            // Old bundled files still contain this entry. Skip it without
            // rewriting the administrator's file or invalidating other skins.
            if (isShopTrident(id, null)) { ignoredShopEntries++; continue; }
            if (!validId(id) || !ids.add(id)) throw new IllegalArgumentException("Invalid or duplicate skin ID: " + key);
            ConfigurationSection item = section.getConfigurationSection(key);
            if (item == null) throw new IllegalArgumentException("Skin " + key + " must be a mapping");
            // An alias of the shop model is still the shop item, not a skin.
            // Skip before checking display names so a stale alias cannot break
            // an unrelated custom skin that happens to share that name.
            if (ShardItems.SHARD_TRIDENT_MODEL.toString().equals(item.getString("model", ""))) {
                ignoredShopEntries++; continue;
            }
            String name = item.getString("name", id);
            if (name == null || name.isBlank() || !name.equals(name.trim()) || name.length() > 64
                    || name.chars().anyMatch(Character::isISOControl) || !names.add(name.toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("Invalid or duplicate skin name: " + key);
            String materialName = item.getString("material", "");
            Material material = Material.matchMaterial(materialName);
            if (material == null || material.isLegacy() || !material.isItem() || material.isAir())
                throw new IllegalArgumentException("Invalid material for skin " + key);
            String modelName = item.getString("model", "");
            if (modelName == null || !modelName.matches("[a-z0-9._-]+:[a-z0-9/._-]+"))
                throw new IllegalArgumentException("Skin " + key + " needs a namespaced item model");
            NamespacedKey model = NamespacedKey.fromString(modelName);
            if (model == null || collectibles.knownModel(model))
                throw new IllegalArgumentException("Skin model is unavailable or reserved for owner-bound collectibles: " + modelName);
            String rankText = item.getString("ranks", "");
            if (rankText == null) throw new IllegalArgumentException("Invalid ranks for skin " + key);
            List<String> ranks = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            if (!rankText.isBlank()) for (String raw : rankText.split(",", -1)) {
                String rank = raw.trim().toUpperCase(Locale.ROOT);
                if (!Rank.validId(rank) || !seen.add(rank)) throw new IllegalArgumentException("Invalid or duplicate rank for skin " + key);
                ranks.add(rank);
            }
            Entry entry = new Entry(id, name, material, model, ranks);
            if (entry.ogOnly() && material != Material.TRIDENT)
                throw new IllegalArgumentException("Theo Trident requires TRIDENT material");
            result.add(entry);
        }
        return new SkinCatalog(result, ignoredShopEntries);
    }
}
