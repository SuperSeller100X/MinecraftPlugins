package dev.superseller.veltryx.shards;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.bukkit.enchantments.Enchantment;

/**
 * The shard shop catalog: the shard weapons and tools. Prices are balanced
 * against the passive income of 1 shard/minute (60/hour): a weapon or tool
 * costs 400 shards (~6 hours 40 minutes of play) and self-destructs 48 real-time hours
 * after purchase. The void totem is a
 * cheaper backup at 150 shards. Buy-with-money shard purchasing is
 * deliberately NOT part of this catalog - shards are earned by playing,
 * paid between players or given by staff.
 */
public final class ShardCatalog {
    public static final long TOOL_LIFETIME_MS = 48L * 60 * 60 * 1000;
    public static final long LEGACY_TOOL_LIFETIME_MS = 24L * 60 * 60 * 1000;

    /** One purchasable shard item. */
    public static final class Entry {
        private final String id;
        private final String material;
        private final String displayName;
        private final long priceShards;
        private final long lifetimeMs;
        private final Behavior behavior;
        private final List<EnchantSpec> enchants;
        private final List<EnchantSpec> choice; // pick-one alternatives (Fortune III vs Silk Touch)
        private final List<String> lore;

        Entry(String id, String material, String displayName, long priceShards, long lifetimeMs,
              Behavior behavior, List<EnchantSpec> enchants, List<EnchantSpec> choice, List<String> lore) {
            this.id = id;
            this.material = material;
            this.displayName = displayName;
            this.priceShards = priceShards;
            this.lifetimeMs = lifetimeMs;
            this.behavior = behavior;
            this.enchants = enchants;
            this.choice = choice;
            this.lore = lore;
        }

        public String id() { return id; }
        public String material() { return material; }
        public String displayName() { return displayName; }
        public long priceShards() { return priceShards; }
        public long lifetimeMs() { return lifetimeMs; }
        public boolean expires() { return lifetimeMs > 0L; }
        public Behavior behavior() { return behavior; }
        public List<EnchantSpec> enchants() { return enchants; }
        public List<EnchantSpec> choice() { return choice; }
        public boolean hasChoice() { return !choice.isEmpty(); }
        public List<String> lore() { return lore; }

        /** The pick-one alternative at {@code index} (0 = first, e.g. Fortune). */
        public EnchantSpec choice(int index) {
            return choice.isEmpty() ? null : choice.get(Math.max(0, Math.min(index, choice.size() - 1)));
        }
    }

    /** One enchantment line on a shard item. */
    public record EnchantSpec(Enchantment enchantment, int level, String displayName) { }

    private final Map<String, Entry> entries = new LinkedHashMap<>();

    public ShardCatalog() {
        // The four weapons/tools cost 400 shards each (~6h 40m of play at 1/min),
        // the void totem 150. All tools self-destruct 48h after purchase.
        entries.put("shard_spear", new Entry("shard_spear", "NETHERITE_SPEAR",
                "Shard Spear", 400, TOOL_LIFETIME_MS,
                Behavior.LUNGE_SPEAR,
                List.of(new EnchantSpec(Enchantment.LUNGE, 3, "Lunge III"),
                        new EnchantSpec(Enchantment.SHARPNESS, 5, "Sharpness V"),
                        new EnchantSpec(Enchantment.UNBREAKING, 3, "Unbreaking III"),
                        new EnchantSpec(Enchantment.MENDING, 1, "Mending")),
                List.of(),
                List.of("§7Jab with §bLunge III§7 to propel forward.",
                        "§7Lunge uses §b90% less exhaustion§7.")));
        entries.put("shard_trident", new Entry("shard_trident", "TRIDENT",
                "Shard Trident", 400, TOOL_LIFETIME_MS,
                Behavior.RIPTIDE_TRIDENT,
                List.of(new EnchantSpec(Enchantment.RIPTIDE, 3, "Riptide III"),
                        new EnchantSpec(Enchantment.UNBREAKING, 3, "Unbreaking III"),
                        new EnchantSpec(Enchantment.MENDING, 1, "Mending")),
                List.of(),
                List.of("§7Riptide works §bwithout water§7.",
                        "§7Hold to charge; release to launch.",
                        "§7Dry cooldown: §e5 seconds§7.")));
        entries.put("shard_axe", new Entry("shard_axe", "NETHERITE_AXE",
                "Shard Axe", 400, TOOL_LIFETIME_MS,
                Behavior.TREE_AXE,
                List.of(new EnchantSpec(Enchantment.EFFICIENCY, 5, "Efficiency V"),
                        new EnchantSpec(Enchantment.UNBREAKING, 3, "Unbreaking III"),
                        new EnchantSpec(Enchantment.MENDING, 1, "Mending"),
                        new EnchantSpec(Enchantment.SILK_TOUCH, 1, "Silk Touch")),
                List.of(),
                List.of("§7Fells §bwhole trees §7at once.",
                        "§7Mines a §b3x3 §7area on other blocks.",
                        "§7Includes §bSilk Touch§7.")));
        entries.put("shard_pickaxe", new Entry("shard_pickaxe", "NETHERITE_PICKAXE",
                "Shard Pickaxe", 400, TOOL_LIFETIME_MS,
                Behavior.AREA_MINE,
                List.of(new EnchantSpec(Enchantment.EFFICIENCY, 5, "Efficiency V"),
                        new EnchantSpec(Enchantment.UNBREAKING, 3, "Unbreaking III"),
                        new EnchantSpec(Enchantment.MENDING, 1, "Mending")),
                List.of(new EnchantSpec(Enchantment.FORTUNE, 3, "Fortune III"),
                        new EnchantSpec(Enchantment.SILK_TOUCH, 1, "Silk Touch")),
                List.of("§7Mines a §b3x3 §7plane.",
                        "§7Leaves §damethyst particles §7when mining.")));
        entries.put("void_totem", new Entry("void_totem", "TOTEM_OF_UNDYING",
                "Void Totem", 150, 0,
                Behavior.VOID_TOTEM,
                List.of(),
                List.of(),
                List.of("§7Rescues you from a §dlethal void hit§7.",
                        "§8Consumed on rescue.")));
    }

    public Entry byId(String id) {
        return id == null ? null : entries.get(id);
    }

    public List<Entry> all() {
        return new ArrayList<>(entries.values());
    }
}
