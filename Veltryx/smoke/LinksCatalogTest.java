package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.links.LinksCatalog;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Objects;

/** Catalog parsing on both the offline and real Paper YAML implementations. */
public final class LinksCatalogTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        Path file = Files.createTempFile("veltryx-links", ".yml");
        try {
            String shipped = Files.readString(Path.of("src/main/resources/links.yml"));
            Files.writeString(file, shipped);
            eq("shipped menu is empty", LinksCatalog.load(file).entries().size(), 0);
            eq("empty menu has three rows", LinksCatalog.load(file).inventorySize(), 27);
            if (args.length > 0 && args[0].equals("empty")) {
                System.out.println("Real Paper YAML empty links: " + checks + " passed.");
                return; // Real Material.isItem() requires a running Paper registry.
            }
            Files.writeString(file, "links:\n  one:\n    name: '&bCommunity'\n    url: 'https://example.org/path?q=one#part'\n  two:\n    name: Store\n    icon: ENDER_PEARL\n    slot: 0\n    url: 'http://example.com/'\n  three:\n    slot: 53\n    url: 'https://example.net'\n");
            LinksCatalog catalog = LinksCatalog.load(file);
            eq("three configured entries", catalog.entries().size(), 3);
            eq("explicit slots reserved before auto assignment", catalog.get("one").slot(), 1);
            eq("explicit slot zero", catalog.get("two").slot(), 0);
            eq("last slot expands to six rows", catalog.inventorySize(), 54);
            eq("URL preserved", catalog.get("one").url(), "https://example.org/path?q=one#part");
            eq("default name is id", catalog.get("three").name(), "three");
            reject(file, "links:\n  a:\n    url: 'javascript:alert(1)'\n");
            reject(file, "links:\n  a:\n    url: 'https://user:secret@example.org'\n");
            reject(file, "links:\n  a:\n    url: 'https://example.org'\n    slot: 54\n");
            reject(file, "links:\n  a:\n    url: 'https://example.org'\n    slot: 2\n  b:\n    url: 'https://example.net'\n    slot: 2\n");
            reject(file, "links:\n  a:\n    url: 'https://example.org'\n    url: 'https://example.net'\n");
            reject(file, "links:\n  a:\n    url: 'https://example.org'\n    icon: NOT_A_MATERIAL\n");
            reject(file, "links: not-a-map\n");
            System.out.println("Links catalog doubles: " + checks + " passed.");
        } finally { Files.deleteIfExists(file); }
    }
    private static void reject(Path file, String yaml) throws Exception {
        Files.writeString(file, yaml); boolean rejected = false;
        try { LinksCatalog.load(file); } catch (IllegalArgumentException | org.bukkit.configuration.InvalidConfigurationException expected) { rejected = true; }
        check("invalid links rejected: " + yaml.replace('\n', ' '), rejected);
        eq("invalid file is untouched", Files.readString(file), yaml);
    }
    private static void eq(String label, Object actual, Object expected) { check(label + ": " + actual + " != " + expected, Objects.equals(actual, expected)); }
    private static void check(String label, boolean value) { if (!value) throw new AssertionError(label); checks++; }
}
