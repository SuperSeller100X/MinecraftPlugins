package dev.superseller.veltryx.shop;

import java.util.Map;

/** Only exact unchanged v0.0.7 defaults migrate; custom pairs remain authoritative. */
final class RarityPrices {
    private record Change(long oldBuy, long oldSell, long buy, long sell) { }
    private static final Map<String, Change> CHANGES = Map.ofEntries(
            Map.entry("DEEPSLATE_EMERALD_ORE", new Change(3500L, 400L, 6400000L, 3200000L)),
            Map.entry("EMERALD_ORE", new Change(3500L, 400L, 80000L, 40000L)),
            Map.entry("DIAMOND_ORE", new Change(4000L, 430L, 10000L, 2500L)),
            Map.entry("DEEPSLATE_DIAMOND_ORE", new Change(4000L, 430L, 12000L, 3000L)),
            Map.entry("ANCIENT_DEBRIS", new Change(2500L, 1250L, 25000L, 12500L)),
            Map.entry("NETHERITE_SCRAP", new Change(3000L, 1250L, 27500L, 12500L)),
            Map.entry("NETHERITE_INGOT", new Change(12000L, 5150L, 110000L, 50000L)),
            Map.entry("NETHERITE_BLOCK", new Change(115000L, 46350L, 1050000L, 450000L)),
            Map.entry("NETHERITE_UPGRADE_SMITHING_TEMPLATE", new Change(1200L, 600L, 12000L, 4000L)),
            Map.entry("NETHERITE_SWORD", new Change(15890L, 6552L, 160000L, 55000L)),
            Map.entry("NETHERITE_PICKAXE", new Change(16941L, 6954L, 160000L, 55000L)),
            Map.entry("NETHERITE_AXE", new Change(16941L, 6954L, 160000L, 55000L)),
            Map.entry("NETHERITE_SHOVEL", new Change(14861L, 6154L, 150000L, 53000L)),
            Map.entry("NETHERITE_HOE", new Change(15901L, 6554L, 155000L, 54000L)),
            Map.entry("NETHERITE_SPEAR", new Change(600L, 300L, 150000L, 53000L)),
            Map.entry("NETHERITE_HELMET", new Change(19000L, 7750L, 185000L, 60000L)),
            Map.entry("NETHERITE_CHESTPLATE", new Change(22120L, 8950L, 210000L, 65000L)),
            Map.entry("NETHERITE_LEGGINGS", new Change(21080L, 8550L, 200000L, 63000L)),
            Map.entry("NETHERITE_BOOTS", new Change(17960L, 7350L, 180000L, 59000L)),
            Map.entry("NETHERITE_HORSE_ARMOR", new Change(320L, 160L, 190000L, 60000L)),
            Map.entry("NETHERITE_NAUTILUS_ARMOR", new Change(320L, 160L, 190000L, 60000L)),
            Map.entry("NETHER_STAR", new Change(15000L, 7500L, 80000L, 40000L)),
            Map.entry("TOTEM_OF_UNDYING", new Change(4000L, 2000L, 30000L, 15000L)),
            Map.entry("TRIDENT", new Change(2800L, 1400L, 50000L, 25000L)),
            Map.entry("HEART_OF_THE_SEA", new Change(2200L, 1100L, 50000L, 25000L)),
            Map.entry("ECHO_SHARD", new Change(900L, 450L, 12000L, 6000L)),
            Map.entry("HEAVY_CORE", new Change(3200L, 1400L, 120000L, 60000L)),
            Map.entry("MACE", new Change(5500L, 1760L, 150000L, 60000L)),
            Map.entry("OMINOUS_TRIAL_KEY", new Change(6000L, 2100L, 30000L, 12000L)),
            Map.entry("SHULKER_SHELL", new Change(800L, 400L, 20000L, 10000L)),
            Map.entry("SHULKER_BOX", new Change(520L, 260L, 45000L, 20000L)),
            Map.entry("WHITE_SHULKER_BOX", new Change(550L, 263L, 52150L, 20000L)),
            Map.entry("ORANGE_SHULKER_BOX", new Change(550L, 267L, 52150L, 20000L)),
            Map.entry("MAGENTA_SHULKER_BOX", new Change(550L, 267L, 52150L, 20000L)),
            Map.entry("LIGHT_BLUE_SHULKER_BOX", new Change(550L, 266L, 52150L, 20000L)),
            Map.entry("YELLOW_SHULKER_BOX", new Change(550L, 267L, 52150L, 20000L)),
            Map.entry("LIME_SHULKER_BOX", new Change(550L, 264L, 52150L, 20000L)),
            Map.entry("PINK_SHULKER_BOX", new Change(550L, 266L, 52150L, 20000L)),
            Map.entry("GRAY_SHULKER_BOX", new Change(550L, 266L, 52150L, 20000L)),
            Map.entry("LIGHT_GRAY_SHULKER_BOX", new Change(550L, 265L, 52150L, 20000L)),
            Map.entry("CYAN_SHULKER_BOX", new Change(550L, 267L, 52150L, 20000L)),
            Map.entry("PURPLE_SHULKER_BOX", new Change(550L, 268L, 52150L, 20000L)),
            Map.entry("BLUE_SHULKER_BOX", new Change(550L, 269L, 52150L, 20000L)),
            Map.entry("BROWN_SHULKER_BOX", new Change(550L, 267L, 52150L, 20000L)),
            Map.entry("GREEN_SHULKER_BOX", new Change(550L, 265L, 52150L, 20000L)),
            Map.entry("RED_SHULKER_BOX", new Change(550L, 268L, 52150L, 20000L)),
            Map.entry("BLACK_SHULKER_BOX", new Change(550L, 270L, 52150L, 20000L)));
    private RarityPrices() { }
    static long[] upgrade(String material, long buy, long sell) {
        Change c = CHANGES.get(material);
        return c != null && c.oldBuy() == buy && c.oldSell() == sell
                ? new long[]{c.buy(), c.sell()} : new long[]{buy, sell};
    }
}
