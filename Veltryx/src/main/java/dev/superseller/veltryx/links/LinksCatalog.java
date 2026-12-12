package dev.superseller.veltryx.links;

import dev.superseller.veltryx.util.YamlTextMerge;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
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
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Immutable links.yml snapshot. Invalid edits are rejected without rewriting the file. */
public final class LinksCatalog {
    public record Entry(String id, String name, Material icon, int slot, String url) { }
    private record Draft(String id, String name, Material icon, Integer slot, String url) { }
    private final List<Entry> entries;
    private final Map<String, Entry> byId;

    private LinksCatalog(List<Entry> entries) {
        this.entries = List.copyOf(entries);
        Map<String, Entry> ids = new LinkedHashMap<>();
        for (Entry entry : entries) ids.put(entry.id(), entry);
        this.byId = Map.copyOf(ids);
    }
    public static LinksCatalog empty() { return new LinksCatalog(List.of()); }
    public List<Entry> entries() { return entries; }
    public Entry get(String id) { return byId.get(id); }
    public int inventorySize() {
        int last = -1;
        for (Entry entry : entries) last = Math.max(last, entry.slot());
        return Math.max(27, ((last / 9) + 1) * 9);
    }

    public static LinksCatalog load(Path file) throws IOException, InvalidConfigurationException {
        String text = Files.readString(file, StandardCharsets.UTF_8);
        if (YamlTextMerge.hasDuplicatePaths(text)) throw new IllegalArgumentException("Duplicate links.yml keys");
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(text);
        ConfigurationSection links = yaml.getConfigurationSection("links");
        if (links == null) {
            // An empty `links:` is intentionally the shipped default.
            if (yaml.getString("links", null) != null) throw new IllegalArgumentException("links must be a mapping");
            return empty();
        }
        if (links.getKeys(false).size() > 54) throw new IllegalArgumentException("At most 54 links are supported");
        List<Draft> drafts = new ArrayList<>();
        Set<Integer> reserved = new HashSet<>();
        Set<String> ids = new HashSet<>();
        for (String key : links.getKeys(false)) {
            if (!key.matches("[a-zA-Z0-9_-]{1,32}") || !ids.add(key.toLowerCase(Locale.ROOT)))
                throw new IllegalArgumentException("Invalid or duplicate link id: " + key);
            ConfigurationSection item = links.getConfigurationSection(key);
            if (item == null) throw new IllegalArgumentException("Link " + key + " must be a mapping");
            String name = item.getString("name", key);
            if (name == null || name.isBlank() || name.length() > 64 || name.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Link " + key + " needs a single-line name of at most 64 characters");
            String iconName = item.getString("icon", "PAPER");
            Material icon = iconName == null ? null : Material.matchMaterial(iconName);
            if (icon == null || icon.isLegacy() || !icon.isItem() || icon.isAir())
                throw new IllegalArgumentException("Link " + key + " has an invalid item icon");
            Integer slot = null;
            if (item.getKeys(false).contains("slot")) {
                int value = item.getInt("slot", -1);
                if (value < 0 || value >= 54 || !reserved.add(value))
                    throw new IllegalArgumentException("Link " + key + " has an invalid or duplicate slot (0–53)");
                slot = value;
            }
            String url = validateUrl(item.getString("url", null));
            drafts.add(new Draft(key, name, icon, slot, url));
        }
        List<Entry> result = new ArrayList<>();
        int next = 0;
        for (Draft draft : drafts) {
            int slot;
            if (draft.slot() != null) slot = draft.slot();
            else {
                while (reserved.contains(next)) next++;
                if (next >= 54) throw new IllegalArgumentException("No free link slot");
                slot = next++; reserved.add(slot);
            }
            result.add(new Entry(draft.id(), draft.name(), draft.icon(), slot, draft.url()));
        }
        return new LinksCatalog(result);
    }

    private static String validateUrl(String value) {
        if (value == null || value.isBlank() || value.length() > 2048 || !value.equals(value.trim())
                || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("A link needs a valid http(s) URL");
        try {
            URI uri = new URI(value);
            String scheme = uri.getScheme();
            if (scheme == null || !(scheme.equalsIgnoreCase("https") || scheme.equalsIgnoreCase("http"))
                    || uri.getHost() == null || uri.getHost().isBlank() || uri.getRawUserInfo() != null)
                throw new IllegalArgumentException("Only absolute http(s) URLs without credentials are allowed");
            return uri.toASCIIString();
        } catch (URISyntaxException ex) {
            throw new IllegalArgumentException("Invalid URL", ex);
        }
    }
}
