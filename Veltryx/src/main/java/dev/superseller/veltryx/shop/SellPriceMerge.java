package dev.superseller.veltryx.shop;

import dev.superseller.veltryx.util.YamlTextMerge;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Adds missing bundled sell prices without replacing administrator values. */
public final class SellPriceMerge {
    private static final Pattern QUOTED_KEY = Pattern.compile("(?m)^\\s*['\"][^\\r\\n]+?['\"]\\s*:");
    private static final Pattern DEFAULT_PRICE = Pattern.compile("^  ([A-Z0-9_]+):(?:\\s.*)?$");

    private SellPriceMerge() { }

    /** Stage an existing file's update in a sibling and prefer an atomic replacement. */
    public static boolean updateFile(Path file, String defaults) throws IOException {
        String user = Files.readString(file);
        String merged = merge(defaults, user);
        if (merged.equals(user)) return false;
        // Resolve symlinks so a linked configuration keeps pointing at its updated target.
        Path target = file.toRealPath();
        Path temp = Files.createTempFile(target.getParent(), ".sell-prices-", ".tmp");
        try {
            Files.writeString(temp, merged);
            try {
                Files.setPosixFilePermissions(temp, Files.getPosixFilePermissions(target));
            } catch (UnsupportedOperationException ignored) {
                // Non-POSIX filesystems use their normal creation permissions.
            }
            try {
                Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return true;
    }

    public static String merge(String defaults, String user) {
        YamlConfiguration original = parse(user);
        // YamlTextMerge cannot reliably locate quoted YAML keys; leave these
        // files alone rather than adding a second spelling of a custom key.
        if (QUOTED_KEY.matcher(user).find()) {
            throw new IllegalArgumentException("quoted keys require manual merging");
        }
        // Bukkit's YAML loader may silently collapse identical duplicate keys,
        // hiding the ambiguity from getKeys() and a post-merge comparison.
        if (YamlTextMerge.hasDuplicatePaths(user)) {
            throw new IllegalArgumentException("duplicate YAML keys require manual merging");
        }
        Set<String> existing = new HashSet<>();
        ConfigurationSection prices = original.getConfigurationSection("prices");
        if (prices != null) for (String key : prices.getKeys(false)) {
            if (!existing.add(key.toUpperCase(Locale.ROOT))) {
                throw new IllegalArgumentException("duplicate sell material ignoring case: " + key);
            }
        }
        // Runtime material lookup is case-insensitive. Do not insert an upper-
        // case default alongside, for example, the custom key 'diamond'.
        StringBuilder additions = new StringBuilder();
        for (String line : defaults.split("\\n", -1)) {
            Matcher match = DEFAULT_PRICE.matcher(line);
            if (!match.matches() || !existing.contains(match.group(1))) additions.append(line).append('\n');
        }
        String merged = YamlTextMerge.merge(additions.toString(), user);
        if (!preserves(original, parse(merged))) {
            throw new IllegalArgumentException("automatic merge would alter existing sell prices");
        }
        return merged;
    }

    private static YamlConfiguration parse(String text) {
        YamlConfiguration yaml = new YamlConfiguration();
        try { yaml.loadFromString(text); }
        catch (InvalidConfigurationException | RuntimeException ex) {
            throw new IllegalArgumentException("invalid YAML", ex);
        }
        return yaml;
    }

    private static boolean preserves(ConfigurationSection before, ConfigurationSection after) {
        for (String key : before.getKeys(false)) {
            ConfigurationSection child = before.getConfigurationSection(key);
            if (child != null) {
                ConfigurationSection next = after.getConfigurationSection(key);
                if (next == null || !preserves(child, next)) return false;
            } else if (!Objects.equals(before.getString(key, null), after.getString(key, null))) return false;
        }
        return true;
    }
}
