package dev.superseller.veltryx.shop;

import dev.superseller.veltryx.util.YamlTextMerge;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Preserve the administrator's YAML text, but refuse a merge that changes existing values. */
public final class ShopConfigMerge {
    private ShopConfigMerge() { }

    public static String merge(String defaults, String user) {
        YamlConfiguration original = parse(user);
        // The generic text merger cannot identify these forms reliably. The
        // parser still reads them; leave the file untouched rather than inserting
        // duplicate keys or nesting default entries under a scalar flow map.
        if (java.util.regex.Pattern.compile("(?m)^\\s*['\"][^\\r\\n]+?['\"]\\s*:").matcher(user).find()
                || java.util.regex.Pattern.compile("(?m)^\\s*items\\s*:\\s*\\{").matcher(user).find()) {
            throw new IllegalArgumentException("quoted keys or an inline items map require manual merging");
        }
        // An administrator may have moved an item into a different category.
        // Don't re-add the default copy in front of it and accidentally make the
        // duplicate's default price win (also accounts for renamed materials).
        java.util.Set<String> existing = new java.util.HashSet<>();
        for (String category : original.getKeys(false)) {
            ConfigurationSection section = original.getConfigurationSection(category);
            ConfigurationSection items = section == null ? null : section.getConfigurationSection("items");
            if (items != null) for (String name : items.getKeys(false))
                existing.add(SurvivalItems.canonical(name.toUpperCase(java.util.Locale.ROOT)));
        }
        StringBuilder additions = new StringBuilder();
        java.util.regex.Pattern item = java.util.regex.Pattern.compile("^    ([A-Z][A-Z0-9_]*):\\s*\\{.*$");
        for (String line : defaults.split("\\n", -1)) {
            java.util.regex.Matcher match = item.matcher(line);
            if (!match.matches() || !existing.contains(SurvivalItems.canonical(match.group(1))))
                additions.append(line).append('\n');
        }
        String merged = YamlTextMerge.merge(additions.toString(), user);
        YamlConfiguration result = parse(merged);
        if (!preserves(original, result))
            throw new IllegalArgumentException("automatic merge would alter existing shop values");
        return merged;
    }

    private static YamlConfiguration parse(String text) {
        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.loadFromString(text); }
        catch (InvalidConfigurationException | RuntimeException ex) { throw new IllegalArgumentException("invalid YAML", ex); }
        return yaml;
    }

    private static boolean preserves(ConfigurationSection before, ConfigurationSection after) {
        for (String key : before.getKeys(false)) {
            ConfigurationSection child = before.getConfigurationSection(key);
            if (child != null) {
                ConfigurationSection next = after.getConfigurationSection(key);
                if (next == null || !preserves(child, next)) return false;
            } else if (!java.util.Objects.equals(before.getString(key, null), after.getString(key, null))) return false;
        }
        return true;
    }
}
