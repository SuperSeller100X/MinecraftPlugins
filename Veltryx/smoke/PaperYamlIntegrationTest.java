package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.shop.SellPriceMerge;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.bukkit.configuration.file.YamlConfiguration;

/** Optional integration against a real Paper API and SnakeYAML, not the offline YAML double. */
public final class PaperYamlIntegrationTest {
    private static int passed;

    public static void main(String[] args) throws Exception {
        String source = String.valueOf(YamlConfiguration.class.getProtectionDomain().getCodeSource().getLocation());
        if (source.contains("offline-classes")) throw new IllegalStateException("Real Paper API must precede the offline stubs on the classpath");
        System.out.println("Paper YAML implementation: " + source);
        System.out.println("SnakeYAML implementation: " + Class.forName("org.yaml.snakeyaml.Yaml")
                .getProtectionDomain().getCodeSource().getLocation());
        String defaults = Files.readString(Path.of("src/main/resources/sell-prices.yml"));
        Path dir = Files.createTempDirectory("veltryx-paper-yaml-");
        try {
            Path file = dir.resolve("sell-prices.yml");
            String original = "# Owner's comment\nprices: # preserve\n"
                    + "  diamond: '19.73' # custom\n  STONE: 0\n  CUSTOM: '5.25'\n";
            Files.writeString(file, original);
            check("existing file receives missing defaults", SellPriceMerge.updateFile(file, defaults));
            String saved = Files.readString(file);
            YamlConfiguration yaml = new YamlConfiguration();
            yaml.loadFromString(saved);
            eq("customized case-insensitive key", yaml.getString("prices.diamond"), "19.73");
            eq("no duplicate case variant", yaml.getString("prices.DIAMOND"), null);
            eq("explicit numeric zero", yaml.getString("prices.STONE"), "0");
            eq("unrecognized custom material", yaml.getString("prices.CUSTOM"), "5.25");
            eq("new bundled default", yaml.getString("prices.IRON_INGOT"), "72.00");
            eq("missing sand receives its bundled price", yaml.getString("prices.SAND"), "35.00");
            eq("missing red sand receives its bundled price", yaml.getString("prices.RED_SAND"), "35.00");
            check("comments retained", saved.contains("# Owner's comment") && saved.contains("# custom"));
            check("second synchronization does not rewrite", !SellPriceMerge.updateFile(file, defaults));
            eq("second synchronization is byte-idempotent", Files.readString(file), saved);

            String indented = "prices:\n    DIAMOND: '19.73'\n    STONE: '0'\n";
            Files.writeString(file, indented);
            check("four-space block mapping can be synchronized", SellPriceMerge.updateFile(file, defaults));
            yaml.loadFromString(Files.readString(file));
            eq("four-space custom price retained", yaml.getString("prices.DIAMOND"), "19.73");
            eq("four-space mapping gets a default", yaml.getString("prices.IRON_INGOT"), "72.00");
            check("four-space synchronization is idempotent", !SellPriceMerge.updateFile(file, defaults));

            String windows = "# keep CRLF\r\nprices:\r\n  diamond: '19.73'\r\n  STONE: '0'\r\n";
            Files.writeString(file, windows);
            check("CRLF mapping can be synchronized", SellPriceMerge.updateFile(file, defaults));
            String windowsSaved = Files.readString(file);
            check("original CRLF lines retained", windowsSaved.contains("# keep CRLF\r\nprices:\r\n  diamond: '19.73'\r\n"));
            yaml.loadFromString(windowsSaved);
            eq("CRLF custom price retained", yaml.getString("prices.diamond"), "19.73");
            check("CRLF synchronization is idempotent", !SellPriceMerge.updateFile(file, defaults));

            Files.writeString(file, "# Existing file without a prices section\nowner: 'admin'\n");
            check("missing price section can be added", SellPriceMerge.updateFile(file, defaults));
            yaml.loadFromString(Files.readString(file));
            eq("unrelated root value retained", yaml.getString("owner"), "admin");
            eq("new section receives rebalance", yaml.getString("prices.EMERALD"), "650.00");
            check("new section synchronization is idempotent", !SellPriceMerge.updateFile(file, defaults));

            for (int width : List.of(1, 2, 4, 8)) {
                String indent = " ".repeat(width);
                String input = "# Admin settings\nprices:\n" + indent + "diamond: '19.73'\n"
                        + indent + "STONE: '0'\nowner: admin" + (width == 1 ? "" : "\n");
                Files.writeString(file, input);
                check("mapping with indentation " + width + " synchronized", SellPriceMerge.updateFile(file, defaults));
                yaml.loadFromString(Files.readString(file));
                eq("custom price with indentation " + width, yaml.getString("prices.diamond"), "19.73");
                eq("root sibling with indentation " + width, yaml.getString("owner"), "admin");
                eq("added price with indentation " + width, yaml.getString("prices.IRON_INGOT"), "72.00");
                check("idempotent with indentation " + width, !SellPriceMerge.updateFile(file, defaults));
            }

            String oldComplete = defaults.replace("  EMERALD: \"650.00\"", "  EMERALD: \"0.75\"");
            check("fixture contains an old default", !oldComplete.equals(defaults));
            Files.writeString(file, oldComplete);
            check("complete older file is not repriced", !SellPriceMerge.updateFile(file, defaults));
            eq("complete older file remains byte-identical", Files.readString(file), oldComplete);
            String previousScale = defaults.replace("  SUGAR_CANE: \"18.50\"", "  SUGAR_CANE: \"20.00\"")
                    .replace("  ELYTRA: \"935000.00\"", "  ELYTRA: \"1000000.00\"");
            check("fixture contains previous higher-scale defaults", !previousScale.equals(defaults));
            Files.writeString(file, previousScale);
            check("complete previous higher-scale file is not repriced", !SellPriceMerge.updateFile(file, defaults));
            eq("complete previous higher-scale file remains byte-identical", Files.readString(file), previousScale);
            yaml.loadFromString(Files.readString(file));
            eq("previous cane value retained", yaml.getString("prices.SUGAR_CANE"), "20.00");
            eq("previous elytra value retained", yaml.getString("prices.ELYTRA"), "1000000.00");

            for (String unsafe : List.of("prices: {}\n", "prices: {DIAMOND: '19.73'}\n",
                    "prices: 'do not replace'\n", "'prices':\n  DIAMOND: '19.73'\n",
                    "prices:\n  'DIAMOND': '19.73'\n", "prices:\n  DIAMOND: '1'\n  diamond: '2'\n",
                    "prices:\n  DIAMOND: '1'\n  DIAMOND: '2'\n", "prices: [unterminated\n")) {
                Files.writeString(file, unsafe);
                boolean refused = false;
                try { SellPriceMerge.updateFile(file, defaults); }
                catch (IllegalArgumentException expected) { refused = true; }
                check("unsafe file refused: " + unsafe, refused);
                eq("refused file unchanged", Files.readString(file), unsafe);
            }
        } finally {
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("Real Paper YAML integration: " + passed + " passed, 0 failed.");
    }

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        passed++;
    }
    private static void eq(String name, Object actual, Object expected) {
        check(name + ": expected " + expected + ", got " + actual, Objects.equals(actual, expected));
    }
}
