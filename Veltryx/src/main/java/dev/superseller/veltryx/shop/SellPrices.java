package dev.superseller.veltryx.shop;

import dev.superseller.veltryx.util.Money;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;

/** Independent, per-material server sell prices (in cents). */
public final class SellPrices {
    private static final Logger LOG = Logger.getLogger(SellPrices.class.getName());
    private final Path path;
    private volatile Map<String, Long> values = Map.of();
    public SellPrices(Path path) { this.path = path; reload(); }
    /** Invalid reloads retain the last good snapshot. */
    public void reload() {
        try {
            YamlConfiguration yaml = new YamlConfiguration(); yaml.loadFromString(Files.readString(path));
            ConfigurationSection prices = yaml.getConfigurationSection("prices");
            if (prices == null) throw new IllegalArgumentException("Missing prices mapping");
            Map<String, Long> parsed = new HashMap<>();
            for (String key : prices.getKeys(false)) {
                long cents = Money.parse(prices.getString(key, null));
                if (cents < 0) throw new IllegalArgumentException("Invalid sell price: " + key);
                parsed.put(key.toUpperCase(java.util.Locale.ROOT), cents);
            }
            int missing = 0;
            for (Material material : Material.values()) {
                if (material.isLegacy() || !material.isItem() || material.isAir()) continue;
                if (!parsed.containsKey(material.name())) missing++;
            }
            if (parsed.isEmpty()) throw new IllegalArgumentException("Empty sell prices");
            if (missing > 0) LOG.warning(missing + " server materials have no explicit sell price and cannot be sold. Add them to sell-prices.yml.");
            values = Map.copyOf(parsed);
        } catch (IOException | org.bukkit.configuration.InvalidConfigurationException | RuntimeException ex) {
            LOG.log(Level.SEVERE, "Could not load sell-prices.yml; retaining the last valid prices", ex);
        }
    }
    /** Immutable snapshot so one tray sale never mixes two reloads. */
    Map<String, Long> snapshot() { return values; }
    public long cents(Material material) { return material == null ? 0L : values.getOrDefault(material.name(), 0L); }
    public int size() { return values.size(); }
}
