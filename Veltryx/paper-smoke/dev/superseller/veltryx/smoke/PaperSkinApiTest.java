package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rank.Rank;
import dev.superseller.veltryx.rank.RankStore;
import dev.superseller.veltryx.skins.*;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.PluginDescriptionFile;

/** Real Paper YAML/Adventure descriptors and entitlement checks; no running server. */
public final class PaperSkinApiTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        Logger logger = Logger.getLogger("real-paper-skins"); logger.setLevel(Level.OFF);
        try (var reader = Files.newBufferedReader(Path.of("src/main/resources/plugin.yml"))) {
            var descriptor = new PluginDescriptionFile(reader);
            check("skin and skins commands registered", descriptor.getCommands().containsKey("skin") && descriptor.getCommands().containsKey("skins"));
            check("skin command supports equip and direct grants", descriptor.getCommands().get("skin").get("usage").toString().contains("equip <skin>")
                    && descriptor.getCommands().get("skin").get("usage").toString().contains("give <player> <skin>"));
            check("skins menu uses player permission", descriptor.getCommands().get("skins").get("permission").equals("veltryx.skins"));
        }
        Path dir = Files.createTempDirectory("real-paper-skins-");
        try {
            Path config = dir.resolve("skins.yml"); Files.copy(Path.of("src/main/resources/skins.yml"), config);
            YamlConfiguration definitions = YamlConfiguration.loadConfiguration(config.toFile());
            check("Paper YAML reads Theo material without an automatic rank", "TRIDENT".equals(definitions.getString("skins.theo_trident.material"))
                    && "".equals(definitions.getString("skins.theo_trident.ranks")));
            check("Paper YAML has no shop-item skin definition", definitions.getString("skins.shard_trident.ranks") == null);
            // Registry-backed Material.isItem() needs a real server, so exercise
            // entitlement with real API objects here; the live server probe
            // separately loads the full catalog with the actual item registry.
            var theo = new SkinCatalog.Entry("theo_trident", "Theo Trident", Material.TRIDENT,
                    org.bukkit.NamespacedKey.fromString("veltryx:theo_trident"), java.util.List.of("OG"));
            var custom = new SkinCatalog.Entry("custom_trident", "Custom Trident", Material.TRIDENT,
                    org.bukkit.NamespacedKey.fromString("example:custom_trident"), java.util.List.of());
            RankStore ranks = new RankStore(dir.resolve("ranks.properties"), logger); ranks.load();
            SkinOwnershipStore grants = new SkinOwnershipStore(dir.resolve("grants.properties"), logger); grants.load();
            SkinService service = new SkinService(config, grants, ranks, logger); UUID id = UUID.randomUUID();
            var shopAlias = new SkinCatalog.Entry("shop_alias", "Shop alias", Material.TRIDENT,
                    dev.superseller.veltryx.shards.ShardItems.SHARD_TRIDENT_MODEL, java.util.List.of("MODERATOR"));
            grants.grant(id, "shop_alias");
            check("shop item cannot receive a new raw grant", grants.grant(id, "shard_trident") == SkinOwnershipStore.Result.UNAVAILABLE);
            check("real Paper shop-model alias cannot be entitled", service.entitlement(id, shopAlias) == SkinService.Result.UNKNOWN);
            check("ungranted custom skin is unavailable", service.entitlement(id, custom) == SkinService.Result.NOT_OWNED);
            check("Theo hard restriction fails closed", service.entitlement(id, theo) == SkinService.Result.OG_ONLY);
            ranks.set(id, Rank.CONTRIBUTOR, RankStore.PERMANENT); ranks.set(id, Rank.OG, RankStore.PERMANENT);
            check("legacy OG entry does not grant Theo", service.entitlement(id, theo) == SkinService.Result.NOT_OWNED);
            var legacyCustom = new SkinCatalog.Entry("custom_trident", "Custom Trident", Material.TRIDENT,
                    custom.model(), java.util.List.of("og"));
            check("OG does not grant another skin either", service.entitlement(id, legacyCustom) == SkinService.Result.NOT_OWNED);
            check("an explicit Theo grant works for OG", grants.grant(id, "theo_trident") == SkinOwnershipStore.Result.SAVED
                    && service.entitlement(id, theo) == SkinService.Result.APPLIED);
            grants.grant(id, "custom_trident");
            check("direct grant works", service.entitlement(id, custom) == SkinService.Result.APPLIED);
            ranks.remove(id, "OG"); ranks.remove(id, "CONTRIBUTOR");
            check("directly granted Theo works without any assigned rank", ranks.view(id).rank().equals(Rank.PLAYER)
                    && service.entitlement(id, theo) == SkinService.Result.APPLIED);
            RankStore unavailableRanks = new RankStore(dir.resolve("unavailable.properties"), logger);
            SkinService noRankStore = new SkinService(config, grants, unavailableRanks, logger);
            check("direct grant works even if rank storage is unavailable", noRankStore.entitlement(id, theo) == SkinService.Result.APPLIED);
            ranks.set(id, Rank.CONTRIBUTOR, RankStore.PERMANENT);
            var rankSkin = new SkinCatalog.Entry("custom_trident", "Custom Trident", Material.TRIDENT,
                    custom.model(), java.util.List.of("CONTRIBUTOR", "MODERATOR"));
            grants.revoke(id, "custom_trident");
            check("configured rank grants skin", service.entitlement(id, rankSkin) == SkinService.Result.APPLIED);
            var alias = new SkinCatalog.Entry("alias", "Alias", Material.TRIDENT, theo.model(), java.util.List.of("CONTRIBUTOR"));
            check("rank-based Theo alias requires OG", service.entitlement(id, alias) == SkinService.Result.OG_ONLY);
            grants.grant(id, "alias");
            check("direct Theo alias grant does not require OG", service.entitlement(id, alias) == SkinService.Result.APPLIED);
            grants.revoke(id, "alias");
            check("revoked Theo alias returns to rank-based restriction", service.entitlement(id, alias) == SkinService.Result.OG_ONLY);

            YamlConfiguration yaml = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/messages.yml").toFile());
            Map<String, String> templates = new HashMap<>();
            for (String key : java.util.List.of("skins.usage", "skins.applied", "skins.og-only", "skins.granted")) templates.put(key, yaml.getString(key));
            Messages messages = new Messages(null); Field field = Messages.class.getDeclaredField("templates"); field.setAccessible(true); field.set(messages, templates);
            var plain = PlainTextComponentSerializer.plainText();
            check("real MiniMessage renders applied text", plain.serialize(messages.render("skins.applied", Map.of("skin", "Theo Trident"))).contains("Theo Trident"));
            check("real MiniMessage does not parse player-supplied markup", plain.serialize(messages.render("skins.granted", Map.of("skin", "<red>X</red>", "player", "Alice"))).contains("<red>X</red>"));
            System.out.println("Real Paper/Adventure skin integration: " + checks + " passed.");
        } finally {
            try (var files = Files.walk(dir)) { files.sorted(Comparator.reverseOrder()).forEach(path -> { try { Files.deleteIfExists(path); } catch (Exception ignored) { } }); }
        }
    }
    private static void check(String name, boolean value) { if (!value) throw new AssertionError(name); checks++; }
}
