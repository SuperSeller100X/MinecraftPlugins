package dev.superseller.veltryx.rank;

import dev.superseller.veltryx.util.YamlTextMerge;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/** Immutable, validated set of labels loaded from ranks.yml. */
public final class RankCatalog {
    private static final int MAX_RANKS = 64;
    private final Map<String, Rank> byId;
    private final List<Rank> ranks;

    private RankCatalog(Map<String, Rank> values) {
        this.byId = Map.copyOf(values);
        this.ranks = List.copyOf(values.values());
    }

    public static RankCatalog defaults() {
        Map<String, Rank> values = new LinkedHashMap<>();
        for (Rank rank : Rank.values()) values.put(rank.name(), rank);
        return new RankCatalog(values);
    }

    /** Never rewrites the file. Invalid input is rejected as a whole. */
    public static RankCatalog load(Path file) throws IOException, InvalidConfigurationException {
        String content = Files.readString(file, StandardCharsets.UTF_8);
        if (YamlTextMerge.hasDuplicatePaths(content)) throw new IllegalArgumentException("Duplicate rank keys");
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.loadFromString(content);
        ConfigurationSection section = yaml.getConfigurationSection("ranks");
        if (section == null) throw new IllegalArgumentException("Missing ranks section");
        Map<String, Rank> values = new LinkedHashMap<>();
        for (String key : section.getKeys(false)) {
            if (!Rank.validId(key) || !section.isString(key)) {
                throw new IllegalArgumentException("Rank " + key + " needs a valid id and a text label");
            }
            String id = key.toUpperCase(Locale.ROOT);
            String label = section.getString(key, null);
            Rank builtIn = Rank.parse(id);
            Rank rank = builtIn != null && builtIn.displayName().equals(label) ? builtIn : new Rank(id, label);
            if (values.putIfAbsent(id, rank) != null) throw new IllegalArgumentException("Duplicate rank id " + key);
        }
        if (!values.containsKey("PLAYER")) throw new IllegalArgumentException("The required player rank is missing");
        if (values.size() > MAX_RANKS) throw new IllegalArgumentException("At most " + MAX_RANKS + " ranks are supported");
        return new RankCatalog(values);
    }

    public Rank get(String id) {
        return id == null ? null : byId.get(id.toUpperCase(Locale.ROOT));
    }
    public Rank player() { return byId.get("PLAYER"); }
    public List<Rank> all() { return ranks; }
}
