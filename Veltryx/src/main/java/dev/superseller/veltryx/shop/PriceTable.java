package dev.superseller.veltryx.shop;

import dev.superseller.veltryx.util.Money;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * The shop price table, parsed from {@code shop.yml} using Bukkit YAML.
 * Both flow-style and ordinary block-style mappings are supported.
 *
 * <p>File format (one line per item):
 * <pre>
 * category-id:
 *   display: "Category Name"
 *   icon: DIAMOND
 *   items:
 *     MATERIAL: { buy: 8.00, sell: 5.20 }
 * </pre>
 *
 * <p>Configured base sells are capped at half the cheapest cost found in the
 * bundled recipe/transformation model. This reduces buy-transform-sell
 * arbitrage, but cannot cover all farms, trades, plugins, or game mechanics.
 */
public final class PriceTable {

    /** One shop item. Prices are stored in cents. */
    public record Entry(String category, String material, long buyCents, long sellCents) {
    }

    /** One GUI category. */
    public record Category(String id, String display, String icon, List<Entry> items) {
    }

    private final Map<String, Entry> byMaterial = new LinkedHashMap<>();
    private final Map<String, Double> modeledCosts = new LinkedHashMap<>();
    private final List<Category> categories = new ArrayList<>();
    private final List<String> diagnostics = new ArrayList<>();

    private PriceTable() { }

    /** Parses a shop.yml document, failing closed for syntactically invalid YAML. */
    public static PriceTable parse(String text) {
        return parse(text, "", name -> true);
    }

    /** Parse, filter unavailable materials, and cap sells by cheapest modeled recipes. */
    public static PriceTable parse(String text, String recipes, java.util.function.Predicate<String> available) {
        YamlConfiguration yaml = new YamlConfiguration();
        try {
            yaml.loadFromString(text == null ? "" : text);
        } catch (InvalidConfigurationException | RuntimeException ex) {
            throw new IllegalArgumentException("Invalid shop.yml YAML", ex);
        }
        PriceTable table = new PriceTable();
        boolean migrateRarity = yaml.getBoolean("rarity-upgrade-defaults", true);
        for (String id : yaml.getKeys(false)) {
            if (id.equals("rarity-upgrade-defaults")) continue;
            if (!id.matches("[A-Za-z0-9_-]+")) {
                table.diagnostics.add("Invalid category key: " + id);
                continue;
            }
            ConfigurationSection category = yaml.getConfigurationSection(id);
            if (category == null) {
                table.diagnostics.add("Category " + id + " is not a mapping");
                continue;
            }
            ConfigurationSection items = category.getConfigurationSection("items");
            if (items == null) {
                table.diagnostics.add("Category " + id + " has no items mapping");
                continue;
            }
            String display = category.getString("display", id);
            String icon = category.getString("icon", "CHEST");
            List<Entry> categoryItems = new ArrayList<>();
            for (String key : items.getKeys(false)) {
                String material = SurvivalItems.canonical(key.toUpperCase(Locale.ROOT));
                if (!SurvivalItems.allowed(material) || !available.test(material)) continue;
                if (table.byMaterial.containsKey(material)) {
                    table.diagnostics.add("Duplicate material " + material + " in " + id + " (first price kept)");
                    continue;
                }
                ConfigurationSection values = items.getConfigurationSection(key);
                long buy = values == null ? Money.INVALID : Money.parse(values.getString("buy", null));
                long sell = values == null ? Money.INVALID : Money.parse(values.getString("sell", null));
                if (buy <= 0 || sell < 0) {
                    table.diagnostics.add("Invalid buy/sell for " + id + ".items." + key);
                    continue;
                }
                sell = SurvivalItems.migrateOldSellDefault(material, buy, sell);
                if (migrateRarity) {
                    long[] replacement = RarityPrices.upgrade(material, buy, sell);
                    buy = replacement[0]; sell = replacement[1];
                }
                Entry item = new Entry(id, material, buy, sell);
                table.byMaterial.put(material, item);
                categoryItems.add(item);
            }
            table.flushCategory(id, display, icon == null ? "CHEST" : icon.toUpperCase(Locale.ROOT), categoryItems);
        }
        table.byMaterial.forEach((name, item) -> table.modeledCosts.put(name, (double) item.buyCents()));
        if (recipes != null && !recipes.isBlank()) table.applyRecipeSafety(recipes);
        table.addStorageCategory();
        return table;
    }

    /** Read-only collection, derived from the existing prices; no duplicate prices are created. */
    private void addStorageCategory() {
        if (categories.stream().anyMatch(c -> c.id().equalsIgnoreCase("storage"))) return;
        List<Entry> items = new ArrayList<>();
        for (String name : StorageItems.ORDER) {
            Entry entry = byMaterial.get(name);
            if (entry != null) items.add(entry);
        }
        if (!items.isEmpty()) categories.add(new Category("storage", "Storage", "RED_BUNDLE", List.copyOf(items)));
    }

    /** Invalid configured entries; deliberately excluded/unsupported materials are not errors. */
    public List<String> diagnostics() { return List.copyOf(diagnostics); }

    /**
     * Find each item's least cost through all bundled vanilla recipes, then
     * limit the base sell price to half of that cost. The enchantment bonus is
     * capped below twice the base sell price, so even enchanted crafted items
     * cannot be sold for their ingredients' cost. Configuration remains on
     * disk unchanged; this safety also applies to pre-update/user price files.
     */
    private void applyRecipeSafety(String recipesText) {
        record Recipe(String output, int count, List<List<String>> ingredients) { }
        List<Recipe> recipes = new ArrayList<>();
        for (String line : recipesText.split("\n")) {
            if (line.isBlank() || line.startsWith("#")) continue;
            String[] parts = line.split("\\|", -1);
            if (parts.length != 3 || parts[0].isBlank()) continue;
            try {
                int count = Integer.parseInt(parts[1]);
                if (count <= 0) continue;
                List<List<String>> ingredients = new ArrayList<>();
                for (String group : parts[2].split(";")) ingredients.add(List.of(group.split(",")));
                if (!ingredients.isEmpty()) recipes.add(new Recipe(parts[0], count, ingredients));
            } catch (NumberFormatException ignored) { }
        }
        // Keep craftable intermediates in the graph even when an administrator
        // has removed them from the shop: players can still craft and use them.
        Map<String, Double> costs = new LinkedHashMap<>();
        byMaterial.forEach((material, entry) -> costs.put(material, (double) entry.buyCents()));
        for (int pass = 0; pass < 60; pass++) {
            boolean changed = false;
            for (Recipe recipe : recipes) {
                double cost = 0;
                for (List<String> alternatives : recipe.ingredients()) {
                    double cheapest = Double.POSITIVE_INFINITY;
                    for (String name : alternatives) cheapest = Math.min(cheapest,
                            costs.getOrDefault(name, Double.POSITIVE_INFINITY));
                    cost += cheapest;
                }
                cost /= recipe.count();
                if (cost + 1.0e-8 < costs.getOrDefault(recipe.output(), Double.POSITIVE_INFINITY)) {
                    costs.put(recipe.output(), cost);
                    changed = true;
                }
            }
            if (!changed) break;
        }
        modeledCosts.clear();
        modeledCosts.putAll(costs);
        Map<String, Entry> safe = new LinkedHashMap<>();
        byMaterial.forEach((name, entry) -> {
            // Potions can be made from a bottle; books and filled maps can be
            // made or copied from a cheaper blank. Treat that blank as a safe
            // upper bound rather than paying their much higher variant buy price.
            String base = SurvivalItems.saleCostBase(name);
            double cost = Math.min(costs.get(name), costs.getOrDefault(base, Double.POSITIVE_INFINITY));
            long ceiling = (long) Math.floor(Math.min((double) entry.buyCents(), cost) * 0.5 + 1.0e-8);
            long sell = Math.max(0L, Math.min(entry.sellCents(), ceiling));
            safe.put(name, new Entry(entry.category(), name, entry.buyCents(), sell));
        });
        byMaterial.clear();
        byMaterial.putAll(safe);
        List<Category> updated = new ArrayList<>();
        for (Category category : categories) {
            List<Entry> items = new ArrayList<>();
            for (Entry entry : category.items()) items.add(safe.get(entry.material()));
            updated.add(new Category(category.id(), category.display(), category.icon(), Collections.unmodifiableList(items)));
        }
        categories.clear();
        categories.addAll(updated);
    }

    private void flushCategory(String id, String display, String icon, List<Entry> items) {
        if (id == null || items == null) {
            return;
        }
        categories.add(new Category(id, display != null ? display : id, icon, Collections.unmodifiableList(items)));
    }

    /** Entry for a material name, or {@code null} when the shop does not trade it. */
    public Entry get(String material) {
        return byMaterial.get(material);
    }

    /** Cheapest modeled purchase/crafting cost in cents; infinity means unknown. */
    public double modeledCost(String material) {
        return modeledCosts.getOrDefault(material, Double.POSITIVE_INFINITY);
    }

    /** Buy price in cents, or -1 when unknown. */
    public long buyCents(String material) {
        Entry entry = byMaterial.get(material);
        return entry == null ? -1 : entry.buyCents();
    }

    /** Sell price in cents, or -1 when unknown. */
    public long sellCents(String material) {
        Entry entry = byMaterial.get(material);
        return entry == null ? -1 : entry.sellCents();
    }

    public List<Category> categories() {
        return Collections.unmodifiableList(categories);
    }

    public int size() {
        return byMaterial.size();
    }

    /** "POLISHED_BLACKSTONE_BRICKS" → "Polished Blackstone Bricks". */
    public static String displayName(String material) {
        String[] words = material.toLowerCase(Locale.ROOT).split("_");
        StringBuilder out = new StringBuilder();
        for (String word : words) {
            if (word.isEmpty()) {
                continue;
            }
            if (out.length() > 0) {
                out.append(' ');
            }
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }
}
