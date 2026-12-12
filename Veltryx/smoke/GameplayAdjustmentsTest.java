package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.command.KillCommand;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.shards.ShardCatalog;
import dev.superseller.veltryx.shards.ShardExpiryService;
import dev.superseller.veltryx.shards.ShardItems;
import dev.superseller.veltryx.util.Txt;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/** Focused command and item migration checks using in-memory Bukkit doubles. */
public final class GameplayAdjustmentsTest {
    private static final long HOUR = 3_600_000L;
    private static final NamespacedKey CREATED = NamespacedKey.fromString("veltryx:screated");
    private static final NamespacedKey LIFE = NamespacedKey.fromString("veltryx:slife");
    private static final NamespacedKey WARNED = NamespacedKey.fromString("veltryx:swarned");
    private static final NamespacedKey OTHER = NamespacedKey.fromString("other:important");
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path root = Files.createTempDirectory("veltryx-gameplay-adjustments-");
        try {
            PluginDouble plugin = new PluginDouble(root);
            Messages messages = new Messages(plugin); messages.reload();
            selfKill(messages);
            shardLifetimes(plugin, messages);
            messageUpgrade();
        } finally {
            ItemStack.testRejectItemMeta = false;
            try (var paths = Files.walk(root)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("Self-kill and shard lifetime doubles: " + passed + " passed.");
    }

    private static void selfKill(Messages messages) throws Exception {
        KillCommand command = new KillCommand(messages);
        Command kill = new Command() { @Override public String getName() { return "kill"; } };
        Viewer alice = new Viewer(), bob = new Viewer();
        check("sender starts non-op and with no permissions", !alice.player.isOp() && !alice.player.hasPermission("minecraft.command.kill"));
        command.onCommand(alice.player, kill, "kill", new String[0]);
        check("non-op /kill sets only the caller's health to zero", alice.health == 0 && alice.kills == 1 && bob.health == 20 && bob.kills == 0);
        alice.health = 20;
        for (String target : List.of("Bob", "@a", "@e", "Alice")) {
            command.onCommand(alice.player, kill, "kill", new String[]{target});
            check("target argument rejected: " + target, alice.health == 20 && bob.health == 20 && alice.last().contains("yourself only"));
        }
        command.onCommand(alice.player, kill, "veltryx:kill", new String[0]);
        check("namespaced command remains self-only", alice.health == 0 && bob.health == 20);
        check("tab completion never suggests players", command.onTabComplete(alice.player, kill, "kill", new String[]{""}).isEmpty());
        TestSender console = new TestSender();
        command.onCommand(console, kill, "kill", new String[]{"Bob"});
        check("console cannot kill a target", console.last().contains("Only players") && bob.health == 20);
        var descriptor = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/plugin.yml").toFile());
        check("plugin command is registered without vanilla kill permission", descriptor.getString("commands.kill.description") != null
                && descriptor.getString("commands.kill.permission") == null);
    }

    private static void shardLifetimes(PluginDouble plugin, Messages messages) {
        ShardItems items = new ShardItems(plugin);
        ShardCatalog catalog = new ShardCatalog();
        ShardExpiryService expiry = new ShardExpiryService(items, catalog, messages);
        long created = 1_000_000_000L;
        for (String id : List.of("shard_spear", "shard_trident", "shard_axe", "shard_pickaxe")) {
            var entry = catalog.byId(id);
            ItemStack fresh = items.create(entry, 0);
            check(id + " new lifetime is 48 hours", entry.lifetimeMs() == 48 * HOUR && items.lifetime(fresh) == 48 * HOUR);
            check(id + " item and shop describe 48 hours", lore(fresh).contains("48 hours") && lore(items.displayIcon(entry, 400)).contains("48 hours"));
            ItemStack legacy = oldItem(items, fresh, created);
            ItemStack before = legacy.clone();
            Viewer owner = new Viewer(); owner.inventory.setItem(0, legacy);
            expiry.sweep(owner.player, created + 25 * HOUR);
            ItemStack migrated = owner.inventory.getItem(0);
            check(id + " survives the old 24-hour expiry", migrated != null && migrated.getType() != Material.AIR);
            check(id + " upgraded from its original purchase time", items.created(migrated) == created && items.lifetime(migrated) == 48 * HOUR);
            check(id + " old default lore updated and custom lore retained", lore(migrated).contains("48 hours")
                    && !lore(migrated).contains("24 hours") && lore(migrated).contains("My custom line"));
            check(id + " warnings rearmed and ability state preserved", items.warnedBits(migrated) == 4 && !items.abilityEnabled(migrated));
            check(id + " custom PDC and name preserved", "keep".equals(migrated.getItemMeta().getPersistentDataContainer().get(OTHER, PersistentDataType.STRING))
                    && Objects.equals(before.getItemMeta().displayName(), migrated.getItemMeta().displayName()));
            check(id + " durability, enchantments and skin preserved", ((Damageable)migrated.getItemMeta()).getDamage() == 37
                    && before.getEnchantments().equals(migrated.getEnchantments())
                    && Objects.equals(before.getItemMeta().getItemModel(), migrated.getItemMeta().getItemModel()));
            check(id + " original stack not mutated during migration", items.lifetime(before) == 24 * HOUR && lore(before).contains("24 hours"));
            expiry.sweep(owner.player, created + 47 * HOUR + 1);
            check(id + " warns again at the new deadline", items.warnedBits(owner.inventory.getItem(0)) == 5 && owner.last().contains("self-destructs in"));
            expiry.sweep(owner.player, created + 48 * HOUR - 1);
            check(id + " still exists just before 48 hours", owner.inventory.getItem(0).getType() != Material.AIR);
            expiry.sweep(owner.player, created + 48 * HOUR);
            check(id + " is removed at 48 hours", owner.inventory.getItem(0).getType() == Material.AIR && owner.last().contains("self-destructed"));
        }
        ItemStack permanent = items.create(catalog.byId("void_totem"), 0);
        check("void totem remains permanent", items.lifetime(permanent) == 0 && !items.expired(permanent, Long.MAX_VALUE));
        check("permanent totem is not lifetime-migrated", items.upgradeLifetime(permanent) == permanent);
        ItemStack differentLifetime = oldItem(items, items.create(catalog.byId("shard_axe"), 0), created);
        var meta = differentLifetime.getItemMeta(); meta.getPersistentDataContainer().set(LIFE, PersistentDataType.LONG, 12 * HOUR); differentLifetime.setItemMeta(meta);
        check("non-default custom lifetimes are not changed", items.upgradeLifetime(differentLifetime) == differentLifetime
                && items.expired(differentLifetime, created + 12 * HOUR));
        ItemStack brokenWrite = oldItem(items, items.create(catalog.byId("shard_pickaxe"), 0), created);
        Viewer owner = new Viewer(); owner.inventory.setItem(0, brokenWrite);
        ItemStack.testRejectItemMeta = true;
        try { expiry.sweep(owner.player, created + 25 * HOUR); }
        finally { ItemStack.testRejectItemMeta = false; }
        check("refused metadata write cannot delete a 25-hour old tool", owner.inventory.getItem(0) == brokenWrite && !items.expired(brokenWrite, created + 25 * HOUR));
        expiry.sweep(owner.player, created + 25 * HOUR);
        check("a later sweep retries the refused migration", items.lifetime(owner.inventory.getItem(0)) == 48 * HOUR);

        ItemStack customLore = oldItem(items, items.create(catalog.byId("shard_trident"), 0), created);
        var custom = customLore.getItemMeta(); custom.lore(List.of(Component.text("My own 24-hour description"))); customLore.setItemMeta(custom);
        check("custom lore is not rewritten", items.upgradeLifetime(customLore).getItemMeta().lore().equals(custom.lore()));
    }

    private static ItemStack oldItem(ShardItems items, ItemStack fresh, long created) {
        ItemStack old = fresh.clone();
        var meta = old.getItemMeta();
        var pdc = meta.getPersistentDataContainer();
        pdc.set(CREATED, PersistentDataType.LONG, created);
        pdc.set(LIFE, PersistentDataType.LONG, 24 * HOUR);
        pdc.set(WARNED, PersistentDataType.INTEGER, 7);
        pdc.set(OTHER, PersistentDataType.STRING, "keep");
        meta.displayName(Component.text("Special custom name"));
        meta.lore(List.of(Txt.legacy("§8Self-destructs §c24 hours §8after purchase."), Component.text("My custom line")));
        ((Damageable)meta).setDamage(37);
        if (old.getType() == Material.TRIDENT) meta.setItemModel(NamespacedKey.fromString("veltryx:theo_trident"));
        old.setItemMeta(meta); items.toggleAbility(old); return old;
    }

    private static void messageUpgrade() {
        var defaults = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/messages.yml").toFile());
        var legacy = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/legacy-message-colors.yml").toFile());
        String old = legacy.getString("shards.info"), current = defaults.getString("shards.info");
        check("unchanged shipped shard-info template upgrades at runtime", Messages.mergeTemplates(
                Map.of("shards.info", current), Map.of("shards.info", old), Map.of("shards.info", old)).get("shards.info").contains("48 hours"));
        check("custom shard-info template remains untouched", Messages.mergeTemplates(
                Map.of("shards.info", current), Map.of("shards.info", "custom translation"), Map.of("shards.info", old)).get("shards.info").equals("custom translation"));
    }

    private static String lore(ItemStack item) {
        StringBuilder result = new StringBuilder();
        for (Component line : item.getItemMeta().lore()) result.append(((StubComponent)line).content).append('\n');
        return result.toString();
    }
    private static void check(String name, boolean condition) { if (!condition) throw new AssertionError(name); passed++; }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == double.class) return 0d;
        if (type == float.class) return 0f;
        return 0;
    }
    private static final class PluginDouble extends JavaPlugin {
        final Path root; final Logger logger = Logger.getLogger("gameplay-adjustments-test");
        PluginDouble(Path root) { this.root = root; logger.setLevel(Level.OFF); }
        @Override public java.io.File getDataFolder() { return root.toFile(); }
        @Override public Logger getLogger() { return logger; }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); } catch (Exception ex) { return null; }
        }
    }
    private static final class Inventory implements PlayerInventory {
        final ItemStack[] slots = new ItemStack[41];
        public void setItem(int index, ItemStack item) { slots[index] = item; }
        public ItemStack getItem(int index) { return slots[index]; }
        public int getSize() { return slots.length; }
        public ItemStack[] getContents() { return slots.clone(); }
        public InventoryHolder getHolder() { return null; }
        public ItemStack getChestplate() { return slots[38]; }
        public ItemStack getItemInMainHand() { return slots[0]; }
        public void setItemInMainHand(ItemStack item) { slots[0] = item; }
        public HashMap<Integer, ItemStack> addItem(ItemStack... items) { return new HashMap<>(); }
    }
    private static final class Viewer {
        final UUID id = UUID.randomUUID(); final Inventory inventory = new Inventory(); final List<String> messages = new ArrayList<>();
        double health = 20; int kills;
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> id; case "getName" -> "NonOp"; case "isOnline" -> true;
            case "isOp", "hasPermission" -> false; case "getInventory" -> inventory;
            case "getHealth" -> health;
            case "setHealth" -> { health = (Double) args[0]; if (health == 0) kills++; yield null; }
            case "sendMessage" -> { for (Object arg : args) if (arg instanceof StubComponent c) messages.add(c.content); yield null; }
            case "equals" -> proxy == args[0]; case "hashCode" -> System.identityHashCode(proxy);
            default -> empty(method.getReturnType());
        });
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
    }
    private static final class TestSender implements CommandSender {
        final List<String> messages = new ArrayList<>();
        public void sendMessage(Component message) { messages.add(((StubComponent)message).content); }
        public boolean hasPermission(String permission) { return false; }
        public String getName() { return "console"; }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
    }
}
