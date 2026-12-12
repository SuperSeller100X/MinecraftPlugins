package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rank.Rank;
import dev.superseller.veltryx.rank.RankStore;
import dev.superseller.veltryx.shards.ShardCatalog;
import dev.superseller.veltryx.shards.ShardItems;
import dev.superseller.veltryx.skins.*;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.*;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.*;

/** Skin ownership, held-item mutation and GUI tests using offline API doubles. */
public final class SkinTest {
    private static int checks;
    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("veltryx-skins-");
        try { run(root); }
        finally {
            Bukkit.testScheduler = null; Bukkit.testInventoryFactory = null; Bukkit.testOnlinePlayers = List.of();
            try (var files = Files.walk(root)) { files.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } }); }
        }
        System.out.println("Skins, ownership and GUI doubles: " + checks + " passed.");
    }
    private static void run(Path root) throws Exception {
        TestPlugin plugin = new TestPlugin(root); Scheduler scheduler = new Scheduler();
        Bukkit.testScheduler = scheduler; Bukkit.testInventoryFactory = Inv::new; PlatformScheduler.init(plugin);
        Messages messages = new Messages(plugin); messages.reload();
        Path cfg = root.resolve("skins.yml"); Files.copy(Path.of("src/main/resources/skins.yml"), cfg);
        AtomicLong clock = new AtomicLong(1_000_000L);
        RankStore ranks = new RankStore(root.resolve("ranks.properties"), plugin.log, clock::get); ranks.load();
        SkinOwnershipStore grants = new SkinOwnershipStore(root.resolve("skins.properties"), plugin.log); grants.load();
        SkinService service = new SkinService(cfg, grants, ranks, plugin.log); service.reload();
        SkinCommands command = new SkinCommands(service, messages);
        Viewer alice = new Viewer("Alice", false), operator = new Viewer("Operator", true), bob = new Viewer("Bob", false);
        Bukkit.testOnlinePlayers = List.of(alice.player, operator.player, bob.player);
        check("bundled catalog has Theo, not the shard-shop item", service.catalog().entries().size() == 1
                && service.catalog().find("Theo Trident").id().equals("theo_trident")
                && service.catalog().find("shard_trident") == null && service.catalog().find("Shard Trident") == null);
        String bundled = Files.readString(cfg);
        String defaults = bundled + """
                  custom_trident:
                    name: "Custom Trident"
                    material: TRIDENT
                    model: "example:custom_trident"
                    ranks: ""
                """;
        Files.writeString(cfg, defaults); service.reload();
        check("unrelated custom skins and display-name lookup still work", service.catalog().entries().size() == 2
                && service.catalog().find("CUSTOM_TRIDENT").id().equals("custom_trident"));

        // Existing files and ownership records from the earlier bundled catalog
        // must remain untouched, but neither the shop ID nor its model aliases
        // may be equipped, granted or exposed in the skin GUI.
        String oldShopConfig = defaults + """
                  SHARD_TRIDENT:
                    name: "Shard Trident"
                    material: TRIDENT
                    model: "veltryx:shard_trident"
                    ranks: "MODERATOR"
                  old_shard_alias:
                    name: "Custom Trident"
                    material: TRIDENT
                    model: "veltryx:shard_trident"
                    ranks: "MODERATOR"
                """;
        Files.writeString(cfg, oldShopConfig);
        String oldGrants = bob.id + "=old_shard_alias,shard_trident\n";
        Files.writeString(root.resolve("skins.properties"), oldGrants, StandardCharsets.ISO_8859_1);
        grants.load();
        check("legacy ownership file loads successfully", grants.available());
        eq("storage rejects new direct shop-item grants", grants.grant(alice.id, "shard_trident"), SkinOwnershipStore.Result.UNAVAILABLE);
        service.reload();
        check("legacy shop definitions ignored without damaging custom skins or rewriting file", Files.readString(cfg).equals(oldShopConfig)
                && service.catalog().entries().size() == 2 && service.catalog().find("custom_trident") != null
                && service.catalog().find("Shard Trident") == null && service.catalog().find("old_shard_alias") == null);
        check("old ownership data is retained but does not grant a skin", grants.owns(bob.id, "shard_trident")
                && grants.owns(bob.id, "old_shard_alias") && service.availableTo(bob.id).isEmpty()
                && Files.readString(root.resolve("skins.properties"), StandardCharsets.ISO_8859_1).equals(oldGrants));
        eq("legacy shop ID cannot be equipped", service.apply(bob.player, "shard_trident"), SkinService.Result.UNKNOWN);
        eq("legacy shop-model alias cannot be equipped", service.apply(bob.player, "old_shard_alias"), SkinService.Result.UNKNOWN);
        var synthetic = new SkinCatalog.Entry("fake_alias", "Fake alias", Material.TRIDENT,
                ShardItems.SHARD_TRIDENT_MODEL, List.of("MODERATOR"));
        eq("a synthetic shop-model entry cannot bypass the catalog", service.entitlement(bob.id, synthetic), SkinService.Result.UNKNOWN);
        run(command, operator, "skin", "give", "Alice", "shard_trident");
        run(command, operator, "skin", "give", "Alice", "old_shard_alias");
        check("operator cannot issue new shop-item skin grants", !grants.owns(alice.id, "shard_trident") && !grants.owns(alice.id, "old_shard_alias"));
        check("shop ID and alias are not offered by grant completion", command.onTabComplete(operator.player, null, "skin", new String[]{"give", "Alice", ""}).stream()
                .noneMatch(id -> id.equals("shard_trident") || id.equals("old_shard_alias")));
        Files.writeString(cfg, defaults); service.reload();
        check("bundled and custom skin have no default rank grant", service.catalog().entries().stream().allMatch(e -> e.ranks().isEmpty()));
        ranks.set(bob.id, Rank.OG, RankStore.PERMANENT);
        check("OG alone receives no skins", service.availableTo(bob.id).isEmpty());
        eq("OG alone does not own Theo", service.apply(bob.player, "theo_trident"), SkinService.Result.NOT_OWNED);
        eq("OG alone does not own the custom skin", service.apply(bob.player, "custom_trident"), SkinService.Result.NOT_OWNED);
        run(command, bob, "skins");
        check("OG player's GUI has no unlocked skin", bob.top.getItem(0) == null && bob.top.getItem(22) != null);

        // Existing installations may still list OG. Do not rewrite their file,
        // but OG alone must no longer grant either skin, even with mixed casing.
        String legacyConfig = defaults.replace("ranks: \"\"", "ranks: \"oG\"");
        Files.writeString(cfg, legacyConfig); service.reload();
        check("legacy config remains unchanged", Files.readString(cfg).equals(legacyConfig));
        check("legacy OG entries do not unlock skins", service.availableTo(bob.id).isEmpty()
                && service.entitlement(bob.id, service.catalog().find("theo_trident")) == SkinService.Result.NOT_OWNED
                && service.entitlement(bob.id, service.catalog().find("custom_trident")) == SkinService.Result.NOT_OWNED);
        Files.writeString(cfg, defaults.replace("ranks: \"\"", "ranks: \"OG,MODERATOR\"")); service.reload();
        ranks.set(bob.id, Rank.MODERATOR, RankStore.PERMANENT);
        check("another configured rank can still grant skins to an OG", service.availableTo(bob.id).size() == 2);
        ranks.remove(bob.id, "OG");
        eq("another rank cannot bypass Theo's OG restriction", service.entitlement(bob.id, service.catalog().find("theo_trident")), SkinService.Result.OG_ONLY);
        eq("another rank still grants a normal skin", service.entitlement(bob.id, service.catalog().find("custom_trident")), SkinService.Result.APPLIED);
        ranks.remove(bob.id, "MODERATOR");
        Files.writeString(cfg, defaults); service.reload();

        eq("unowned custom skin rejected", service.apply(alice.player, "custom_trident"), SkinService.Result.NOT_OWNED);
        eq("Theo restricted before OG even without a grant", service.apply(alice.player, "theo_trident"), SkinService.Result.OG_ONLY);
        run(command, alice, "skin", "give", "Alice", "custom_trident");
        check("non-op with permission cannot grant", !grants.owns(alice.id, "custom_trident"));
        check("operator and recipient both have the default rank", ranks.view(operator.id).rank().equals(Rank.PLAYER)
                && ranks.view(alice.id).rank().equals(Rank.PLAYER));
        run(command, operator, "skin", "give", "Alice", "theo_trident");
        check("OP can give Theo to a player without any assigned rank", grants.owns(alice.id, "theo_trident")
                && service.availableTo(alice.id).stream().anyMatch(e -> e.id().equals("theo_trident")));
        run(command, operator, "skin", "give", "Alice", "Custom", "Trident");
        check("OP can grant by display name", grants.owns(alice.id, "custom_trident"));
        SkinOwnershipStore restarted = new SkinOwnershipStore(root.resolve("skins.properties"), plugin.log); restarted.load();
        check("direct grants survive restart", restarted.owns(alice.id, "custom_trident") && restarted.owns(alice.id, "theo_trident"));
        eq("requires a matching held item", service.apply(alice.player, "custom_trident"), SkinService.Result.WRONG_ITEM);

        ShardItems shard = new ShardItems(plugin);
        ItemStack item = shard.create(new ShardCatalog().byId("shard_trident"), 0);
        var meta = item.getItemMeta(); ((Damageable) meta).setDamage(57); meta.displayName(Component.text("My unique trident"));
        meta.lore(List.of(Component.text("My original lore"))); meta.addEnchant(Enchantment.RIPTIDE, 3, true);
        meta.getPersistentDataContainer().set(NamespacedKey.fromString("other:important"), PersistentDataType.STRING, "keep me");
        item.setItemMeta(meta); shard.toggleAbility(item); shard.markWarned(item, 1);
        ItemStack before = item.clone();
        alice.inv.setItemInMainHand(item);
        // Direct ownership must not depend on rank storage being available.
        RankStore unavailableRanks = new RankStore(root.resolve("unavailable-ranks.properties"), plugin.log);
        SkinService noRankStore = new SkinService(cfg, grants, unavailableRanks, plugin.log); noRankStore.reload();
        eq("direct Theo grant does not require rank storage", noRankStore.entitlement(alice.id, noRankStore.catalog().find("theo_trident")), SkinService.Result.APPLIED);
        // Apply Theo before assigning Alice any rank.
        AtomicBoolean protectedWrite = new AtomicBoolean();
        alice.inv.beforeWrite = () -> protectedWrite.set(Thread.holdsLock(service)
                && Thread.holdsLock(ranks) && Thread.holdsLock(grants));
        run(command, alice, "skin", "equip", "Theo", "Trident");
        alice.inv.beforeWrite = null;
        check("model write is serialized with catalog, rank and direct-grant changes", protectedWrite.get());
        ItemStack after = alice.inv.getItemInMainHand();
        var expectedMeta = before.getItemMeta(); expectedMeta.setItemModel(SkinCatalog.THEO_MODEL); before.setItemMeta(expectedMeta);
        check("all properties except item model are unchanged", after.isSimilar(before) && after.getAmount() == before.getAmount());
        check("shard identity, age, warning, toggles and enchants survive", "shard_trident".equals(shard.itemId(after))
                && shard.created(after) != null && shard.lifetime(after) != null && shard.warnedBits(after) == 2
                && !shard.abilityEnabled(after) && after.getEnchantmentLevel(Enchantment.RIPTIDE) == 3);
        eq("already-customized shard trident is not overwritten by migration", shard.upgradeLegacy(after), after);
        check("direct Theo equip works with no assigned rank", ranks.view(alice.id).rank().equals(Rank.PLAYER)
                && SkinCatalog.THEO_MODEL.equals(after.getItemMeta().getItemModel()));
        run(command, alice, "skins");
        check("rankless player sees directly granted Theo in GUI", alice.top.getItem(0) != null);
        int unrankedCount = alice.inv.count();
        Click unrankedClick = new Click(alice, alice.player, 0, ClickType.LEFT); command.onClick(unrankedClick);
        check("rankless GUI click is scheduled", unrankedClick.isCancelled() && scheduler.next.size() == 1);
        scheduler.next.remove(0).run();
        check("rankless GUI applies without giving an item", alice.inv.count() == unrankedCount && alice.inv.addCalls == 0
                && SkinCatalog.THEO_MODEL.equals(after.getItemMeta().getItemModel()));
        ranks.set(alice.id, Rank.CONTRIBUTOR, RankStore.PERMANENT);
        ranks.set(alice.id, Rank.MODERATOR, RankStore.PERMANENT);
        ranks.set(alice.id, Rank.OG, 2);
        run(command, alice, "skin", "equip", "custom_trident");
        eq("no cooldown and another owned model may be applied immediately", after.getItemMeta().getItemModel(), NamespacedKey.fromString("example:custom_trident"));
        run(command, alice, "skin", "equip", "theo_trident");
        clock.addAndGet(2_000L);
        eq("direct Theo grant remains usable after OG expires", service.apply(alice.player, "theo_trident"), SkinService.Result.APPLIED);
        eq("already-applied skin persists after rank expiry", after.getItemMeta().getItemModel(), SkinCatalog.THEO_MODEL);
        check("other simultaneous ranks remain", ranks.hasRank(alice.id, "contributor") && ranks.hasRank(alice.id, "moderator"));
        eq("remove earlier direct Theo grant", grants.revoke(alice.id, "theo_trident"), SkinOwnershipStore.Result.SAVED);
        eq("revoked Theo grant is no longer available without OG", service.apply(alice.player, "theo_trident"), SkinService.Result.OG_ONLY);
        eq("direct grant can be restored without OG", grants.grant(alice.id, "theo_trident"), SkinOwnershipStore.Result.SAVED);
        eq("restored grant immediately works without OG", service.apply(alice.player, "theo_trident"), SkinService.Result.APPLIED);
        ranks.set(alice.id, Rank.OG, RankStore.PERMANENT);

        ItemStack legacy = shard.create(new ShardCatalog().byId("shard_trident"), 0);
        var oldMeta = legacy.getItemMeta(); oldMeta.setItemModel(null); ((Damageable) oldMeta).setDamage(37); legacy.setItemMeta(oldMeta);
        ItemStack upgraded = shard.upgradeLegacy(legacy), expected = legacy.clone();
        var em = expected.getItemMeta(); em.setItemModel(ShardItems.SHARD_TRIDENT_MODEL); expected.setItemMeta(em);
        check("old shard trident migrates model only", upgraded != legacy && upgraded.isSimilar(expected));
        check("new shop trident and icon have the new model", shard.create(new ShardCatalog().byId("shard_trident"), 0).getItemMeta().getItemModel().equals(ShardItems.SHARD_TRIDENT_MODEL)
                && shard.displayIcon(new ShardCatalog().byId("shard_trident"), 400).getItemMeta().getItemModel().equals(ShardItems.SHARD_TRIDENT_MODEL));
        var customMeta = legacy.getItemMeta(); customMeta.setCustomModelData(31); legacy.setItemMeta(customMeta);
        check("migration preserves custom-model-data selectors", shard.upgradeLegacy(legacy) == legacy);

        // Model-only previews stay in a completely read-only menu; click schedules
        // a fresh entitlement/held-item check on the owning player's thread.
        run(command, alice, "skins");
        check("owned-only GUI displays both accessible skins", alice.top.getItem(0) != null && alice.top.getItem(1) != null);
        int beforeCount = alice.inv.count();
        Click stolen = new Click(alice, bob.player, 0, ClickType.LEFT); command.onClick(stolen);
        check("another viewer cannot use menu", stolen.isCancelled() && scheduler.next.isEmpty());
        Click shift = new Click(alice, alice.player, 0, ClickType.SHIFT_LEFT); command.onClick(shift);
        check("shift-click cannot take preview", shift.isCancelled() && scheduler.next.isEmpty());
        Click bottom = new Click(alice, alice.player, 54, ClickType.LEFT); command.onClick(bottom);
        check("bottom inventory click cancelled", bottom.isCancelled() && scheduler.next.isEmpty());
        Drag drag = new Drag(alice); command.onDrag(drag); check("dragging into or out of menu cancelled", drag.isCancelled());
        Click click = new Click(alice, alice.player, 0, ClickType.LEFT); command.onClick(click);
        check("GUI skin click deferred", click.isCancelled() && scheduler.next.size() == 1);
        scheduler.next.remove(0).run();
        check("GUI applies without delivering an item", alice.inv.count() == beforeCount && alice.inv.addCalls == 0
                && alice.inv.getItemInMainHand().getItemMeta().getItemModel().equals(SkinCatalog.THEO_MODEL));
        // A direct grant remains usable if OG is removed before the click runs.
        Click staleRank = new Click(alice, alice.player, 0, ClickType.RIGHT); command.onClick(staleRank);
        ranks.remove(alice.id, "OG"); var mm = after.getItemMeta(); mm.setItemModel(ShardItems.SHARD_TRIDENT_MODEL); after.setItemMeta(mm);
        scheduler.next.remove(0).run();
        eq("queued direct grant still works after rank removal", after.getItemMeta().getItemModel(), SkinCatalog.THEO_MODEL);
        mm = after.getItemMeta(); mm.setItemModel(ShardItems.SHARD_TRIDENT_MODEL); after.setItemMeta(mm);
        ranks.set(alice.id, Rank.OG, RankStore.PERMANENT);
        Click staleConfig = new Click(alice, alice.player, 0, ClickType.LEFT); command.onClick(staleConfig);
        String original = Files.readString(cfg);
        Files.writeString(cfg, original.replace("name: \"Theo Trident\"", "name: \"Renamed Theo\"")); service.reload();
        scheduler.next.remove(0).run();
        eq("old GUI cannot apply a redefined skin", after.getItemMeta().getItemModel(), ShardItems.SHARD_TRIDENT_MODEL);
        Click staleGrant = new Click(alice, alice.player, 1, ClickType.LEFT); command.onClick(staleGrant);
        eq("direct grant revoked before queued click", grants.revoke(alice.id, "custom_trident"), SkinOwnershipStore.Result.SAVED);
        var beforeRevokedClick = after.getItemMeta(); beforeRevokedClick.setItemModel(SkinCatalog.THEO_MODEL); after.setItemMeta(beforeRevokedClick);
        scheduler.next.remove(0).run();
        eq("queued GUI cannot bypass grant revocation", after.getItemMeta().getItemModel(), SkinCatalog.THEO_MODEL);
        eq("direct grant restored for subsequent checks", grants.grant(alice.id, "custom_trident"), SkinOwnershipStore.Result.SAVED);
        Files.writeString(cfg, "skins:\n  bad:\n    material: STONE\n    model: 'bad model'\n"); service.reload();
        check("invalid catalog keeps last valid snapshot", service.catalog().find("Renamed Theo") != null);
        Files.writeString(cfg, original.replace("ranks: \"\"", "ranks: \"MODERATOR\"")); service.reload();
        run(command, operator, "skin", "revoke", "Alice", "custom_trident");
        check("rank-configured skin still available after direct revoke", !grants.owns(alice.id, "custom_trident")
                && service.entitlement(alice.id, service.catalog().find("custom_trident")) == SkinService.Result.APPLIED);
        ranks.remove(alice.id, "MODERATOR");
        eq("rank skin stops being applicable immediately on removal", service.apply(alice.player, "custom_trident"), SkinService.Result.NOT_OWNED);
        // Rank-based access to a Theo alias still needs OG, but a direct grant does not.
        Files.writeString(cfg, "skins:\n  alias:\n    name: Alias\n    material: TRIDENT\n    model: 'veltryx:theo_trident'\n    ranks: 'CONTRIBUTOR'\n"); service.reload();
        ranks.remove(alice.id, "OG");
        eq("Theo alias rank access still needs OG", service.apply(alice.player, "alias"), SkinService.Result.OG_ONLY);
        run(command, operator, "skin", "give", "Alice", "alias");
        eq("directly granted Theo alias works without OG", service.apply(alice.player, "alias"), SkinService.Result.APPLIED);
        run(command, operator, "skin", "revoke", "Alice", "alias");
        eq("revoking Theo alias restores rank-based restriction", service.apply(alice.player, "alias"), SkinService.Result.OG_ONLY);
        Path invalid = root.resolve("invalid.yml");
        for (String yaml : List.of("skins:\n  bad:\n    name: Bad\n    material: PAPER\n    model: 'veltryx:christmas_hat'\n",
                "skins:\n  bad:\n    material: TRIDENT\n    model: 'invalid'\n",
                "skins:\n  bad:\n    material: TRIDENT\n    model: 'veltryx:test'\n    ranks: 'BAD!,OG'\n")) {
            Files.writeString(invalid, yaml); boolean rejected = false;
            try { SkinCatalog.load(invalid); } catch (IllegalArgumentException | org.bukkit.configuration.InvalidConfigurationException ex) { rejected = true; }
            check("unsafe definition rejected", rejected);
        }
        failureAndConcurrency(root, plugin.log);
    }
    private static void failureAndConcurrency(Path root, Logger log) throws Exception {
        Path file = root.resolve("concurrent.properties"); SkinOwnershipStore store = new SkinOwnershipStore(file, log); store.load();
        List<UUID> ids = java.util.stream.IntStream.range(0, 24).mapToObj(i -> UUID.randomUUID()).toList();
        var pool = Executors.newFixedThreadPool(6); CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<SkinOwnershipStore.Result>> writes = new ArrayList<>();
            for (UUID id : ids) writes.add(pool.submit(() -> { start.await(); return store.grant(id, "custom_trident"); }));
            start.countDown(); for (var write : writes) eq("concurrent grant saved", write.get(30, TimeUnit.SECONDS), SkinOwnershipStore.Result.SAVED);
        } finally { pool.shutdownNow(); }
        SkinOwnershipStore read = new SkinOwnershipStore(file, log); read.load();
        for (UUID id : ids) check("concurrent grant survives restart", read.owns(id, "custom_trident"));
        UUID first = ids.get(0); Path backup = root.resolve("grants-backup"); Files.move(file, backup); Files.createDirectory(file);
        eq("failed save reported", store.grant(first, "other"), SkinOwnershipStore.Result.UNAVAILABLE);
        check("failed save did not publish grant", !store.owns(first, "other"));
        Files.delete(file); Files.move(backup, file);
        eq("retry works after repair", store.grant(first, "other"), SkinOwnershipStore.Result.SAVED);
        store.close(); eq("closed storage rejects writes", store.grant(first, "x"), SkinOwnershipStore.Result.UNAVAILABLE);
        for (String bad : List.of("not-uuid=theo_trident\n", first + "=bad!\n", first + "=x,x\n", first + "=x\n" + first + "=y\n")) {
            Path corrupt = root.resolve("corrupt.properties"); Files.writeString(corrupt, bad, StandardCharsets.ISO_8859_1);
            SkinOwnershipStore locked = new SkinOwnershipStore(corrupt, log); locked.load();
            check("corrupt ownership fails closed", !locked.available() && locked.grant(first, "x") == SkinOwnershipStore.Result.UNAVAILABLE);
            eq("corrupt file preserved", Files.readString(corrupt, StandardCharsets.ISO_8859_1), bad);
        }
    }
    private static void run(SkinCommands c, Viewer v, String label, String... args) { check("command handled", c.onCommand(v.player, null, label, args)); }
    private static void check(String name, boolean condition) { if (!condition) throw new AssertionError(name); checks++; }
    private static void eq(String name, Object actual, Object expected) { check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected)); }
    private static final class TestPlugin extends JavaPlugin {
        final Path dir; final Logger log = Logger.getLogger("skin-test");
        TestPlugin(Path dir) { this.dir = dir; log.setLevel(Level.OFF); }
        public java.io.File getDataFolder() { return dir.toFile(); } public Logger getLogger() { return log; }
        public java.io.InputStream getResource(String name) { try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); } catch (Exception ex) { return null; } }
    }
    private static final class Scheduler implements BukkitScheduler {
        final List<Runnable> next = new ArrayList<>(); final BukkitTask task = () -> { };
        public BukkitTask runTask(Plugin p, Runnable r) { next.add(r); return task; }
        public BukkitTask runTaskLater(Plugin p, Runnable r, long d) { next.add(r); return task; }
        public BukkitTask runTaskAsynchronously(Plugin p, Runnable r) { return runTask(p,r); }
        public BukkitTask runTaskTimer(Plugin p, Runnable r, long d, long every) { return task; }
    }
    private static class Inv implements Inventory {
        final InventoryHolder holder; final ItemStack[] slots;
        Inv(InventoryHolder holder, int size) { this.holder = holder; slots = new ItemStack[size]; }
        public void setItem(int i, ItemStack item) { slots[i] = item; } public ItemStack getItem(int i) { return slots[i]; }
        public int getSize() { return slots.length; } public ItemStack[] getContents() { return slots.clone(); } public InventoryHolder getHolder() { return holder; }
    }
    private static final class PlayerInv extends Inv implements PlayerInventory {
        int addCalls; Runnable beforeWrite; PlayerInv() { super(null, 36); }
        public ItemStack getChestplate() { return null; }
        public java.util.HashMap<Integer,ItemStack> addItem(ItemStack... items) { addCalls++; return new java.util.HashMap<>(); }
        public ItemStack getItemInMainHand() { return getItem(0); }
        public void setItemInMainHand(ItemStack item) { if (beforeWrite != null) beforeWrite.run(); setItem(0,item); }
        int count() { int total = 0; for (ItemStack stack : slots) if (stack != null) total += stack.getAmount(); return total; }
    }
    private static final class View implements InventoryView {
        final Inventory top, bottom; ItemStack cursor; View(Inventory a, Inventory b) { top=a; bottom=b; }
        public Inventory getTopInventory() { return top; } public Inventory getBottomInventory() { return bottom; }
        public ItemStack getCursor() { return cursor; } public void setCursor(ItemStack item) { cursor=item; }
    }
    private static final class Viewer {
        final UUID id = UUID.randomUUID(); final String name; final boolean op; final PlayerInv inv = new PlayerInv();
        Inventory top = new Inv(null,5); View view = new View(top,inv); final Player player; final List<Component> messages = new ArrayList<>();
        Viewer(String name, boolean op) {
            this.name=name; this.op=op;
            player=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},(p,m,a)->switch(m.getName()) {
                case "getUniqueId" -> id; case "getName" -> name; case "isOp" -> op;
                case "hasPermission", "isOnline", "hasPlayedBefore" -> true;
                case "getInventory" -> inv; case "getOpenInventory" -> view;
                case "openInventory" -> { top=(Inventory)a[0]; view=new View(top,inv); yield view; }
                case "sendMessage" -> { if(a != null && a.length==1 && a[0] instanceof Component c) messages.add(c); yield null; }
                case "hashCode" -> System.identityHashCode(p); case "equals" -> p == a[0]; default -> zero(m.getReturnType());
            });
        }
    }
    private static Object zero(Class<?> c) { if(!c.isPrimitive() || c==void.class)return null; if(c==boolean.class)return false; if(c==long.class)return 0L; if(c==double.class)return 0d; if(c==float.class)return 0f; return 0; }
    private static final class Click extends InventoryClickEvent {
        final Viewer viewer; final Player who; final int slot; final ClickType click;
        Click(Viewer viewer,Player who,int slot,ClickType click) { this.viewer=viewer;this.who=who;this.slot=slot;this.click=click; }
        public Inventory getInventory() { return viewer.top; } public org.bukkit.entity.HumanEntity getWhoClicked() { return who; }
        public int getRawSlot() { return slot; } public ClickType getClick() { return click; } public InventoryView getView() { return viewer.view; }
    }
    private static final class Drag extends InventoryDragEvent {
        final Viewer viewer; Drag(Viewer viewer) { this.viewer=viewer; } public InventoryView getView() { return viewer.view; }
    }
}
