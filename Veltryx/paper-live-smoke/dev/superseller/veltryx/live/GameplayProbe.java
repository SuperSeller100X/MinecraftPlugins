package dev.superseller.veltryx.live;

import dev.superseller.veltryx.collectibles.CollectibleCatalog;
import dev.superseller.veltryx.collectibles.CollectibleItems;
import dev.superseller.veltryx.command.KillCommand;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rules.RulesService;
import dev.superseller.veltryx.shards.ShardCatalog;
import dev.superseller.veltryx.shards.ShardExpiryService;
import dev.superseller.veltryx.shards.ShardItems;
import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.util.Txt;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import java.lang.reflect.Field;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.PluginCommand;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Destructive opt-in probe for a disposable Paper 26.3 server. Uses two real
 * headless protocol clients; changes inventories and shuts the server down.
 * It is not a graphical-client, Purpur or actual Folia test.
 */
public final class GameplayProbe extends JavaPlugin implements Listener {
    private static final long HOUR = 3_600_000L;
    private static final NamespacedKey CREATED = NamespacedKey.fromString("veltryx:screated");
    private static final NamespacedKey LIFE = NamespacedKey.fromString("veltryx:slife");
    private static final NamespacedKey WARNED = NamespacedKey.fromString("veltryx:swarned");
    private static final NamespacedKey OTHER = NamespacedKey.fromString("other:probe");
    private static final NamespacedKey PENDING = NamespacedKey.fromString("veltryx:first_rtp_pending");
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private JavaPlugin veltryx;
    private RulesService rules;
    private ShardItems shardItems;
    private ShardCatalog shardCatalog;
    private ShardExpiryService expiry;
    private int passed, aliceTeleports, bobTeleports, bobJoins, loaded, deaths;
    private boolean prompted, gatedSent, targetSent, selfSent, reconnectRequested, awaitingAck, complete;

    @Override public void onEnable() {
        if (!Boolean.getBoolean("veltryx.gameplay-live-smoke")) {
            getLogger().warning("Gameplay probe disabled; use only on an explicitly opted-in disposable server.");
            return;
        }
        getServer().getScheduler().runTask(this, () -> guarded(() -> {
            veltryx = (JavaPlugin) Bukkit.getPluginManager().getPlugin("Veltryx");
            check("Veltryx enabled", veltryx != null && veltryx.isEnabled());
            rules = (RulesService) field(veltryx, "rules");
            shardItems = (ShardItems) field(veltryx, "shardItems");
            shardCatalog = (ShardCatalog) field(veltryx, "shardCatalog");
            expiry = (ShardExpiryService) field(veltryx, "shardExpiry");
            PluginCommand command = veltryx.getCommand("kill");
            check("bare kill command resolves to Veltryx", command != null && Bukkit.getCommandMap().getCommand("kill") == command);
            check("self-only executor and completer bound", command.getExecutor() instanceof KillCommand && command.getTabCompleter() instanceof KillCommand);
            check("no operator permission required on plugin command", command.getPermission() == null);
            itemChecks();
            Bukkit.getPluginManager().registerEvents(this, this);
            getLogger().info("LIVE_GAMEPLAY_READY");
            Bukkit.getScheduler().runTaskLater(this, () -> { if (!complete) fail(new AssertionError("client probe timed out")); }, 20L * 120);
        }));
    }

    private void itemChecks() throws Exception {
        DataStore data = (DataStore) field(veltryx, "store");
        UUID owner = UUID.randomUUID(), stranger = UUID.randomUUID();
        check("fixture ownership created", data.claimAdvent(owner, 2026, 24, 0, "christmas_hat"));
        CollectibleCatalog catalog = new CollectibleCatalog();
        CollectibleItems items = new CollectibleItems(data);
        ItemStack hat = items.create(catalog.find("christmas_hat"), owner);
        check("real Paper gives leather hat with the custom model", hat.getType() == Material.LEATHER_HELMET
                && catalog.find("christmas_hat").model().equals(hat.getItemMeta().getItemModel()) && items.validFor(hat, owner));
        ItemStack paper = hat.withType(Material.PAPER);
        var meta = paper.getItemMeta();
        meta.getPersistentDataContainer().set(OTHER, PersistentDataType.STRING, "custom metadata");
        meta.lore(List.of(Component.text("custom hat lore"))); paper.setItemMeta(meta);
        ItemStack migrated = items.removeInvalid(paper, owner);
        check("actual paper hat migrates before sanitization", migrated != null && migrated.getType() == Material.LEATHER_HELMET && items.validFor(migrated, owner));
        check("real Paper preserves all legacy hat components", migrated.withType(Material.PAPER).isSimilar(paper));
        check("foreign paper hat remains invalid", items.removeInvalid(paper, stranger) == null);
        ItemStack bundle = new ItemStack(Material.BUNDLE);
        BundleMeta bundleMeta = (BundleMeta) bundle.getItemMeta(); bundleMeta.addItem(paper); bundleMeta.addItem(new ItemStack(Material.DIAMOND, 3)); bundle.setItemMeta(bundleMeta);
        ItemStack clean = items.removeInvalid(bundle, owner);
        List<ItemStack> children = ((BundleMeta) clean.getItemMeta()).getItems();
        check("nested real Paper hat is converted without losing other items", children.size() == 2
                && children.stream().anyMatch(i -> items.validFor(i, owner))
                && children.stream().anyMatch(i -> i.getType() == Material.DIAMOND && i.getAmount() == 3));
        Messages messages = (Messages) field(veltryx, "messages");
        String rendered = PLAIN.serialize(messages.render("shards.info"));
        check("old unchanged messages file displays 48 hours", rendered.contains("48 hours") && !rendered.contains("24 hours"));
        check("totem remains permanent", shardCatalog.byId("void_totem").lifetimeMs() == 0);
    }

    private void shardChecks(Player player) {
        long created = System.currentTimeMillis() - 25 * HOUR;
        int slot = 0;
        for (String id : List.of("shard_spear", "shard_trident", "shard_axe", "shard_pickaxe")) {
            var entry = shardCatalog.byId(id);
            ItemStack item = shardItems.create(entry, 0);
            check(id + " new real-Paper item lasts 48 hours", shardItems.lifetime(item) == 48 * HOUR
                    && item.getItemMeta().lore().stream().anyMatch(c -> PLAIN.serialize(c).contains("48 hours")));
            var meta = item.getItemMeta();
            meta.getPersistentDataContainer().set(CREATED, PersistentDataType.LONG, created);
            meta.getPersistentDataContainer().set(LIFE, PersistentDataType.LONG, 24 * HOUR);
            meta.getPersistentDataContainer().set(WARNED, PersistentDataType.INTEGER, 3);
            meta.getPersistentDataContainer().set(OTHER, PersistentDataType.STRING, "keep");
            meta.lore(List.of(Txt.legacy("§8Self-destructs §c24 hours §8after purchase."), Component.text("custom lore")));
            ((Damageable) meta).setDamage(11);
            if (id.equals("shard_trident")) meta.setItemModel(NamespacedKey.fromString("veltryx:theo_trident"));
            item.setItemMeta(meta); shardItems.toggleAbility(item); player.getInventory().setItem(slot++, item);
        }
        expiry.sweep(player, created + 25 * HOUR);
        slot = 0;
        for (String id : List.of("shard_spear", "shard_trident", "shard_axe", "shard_pickaxe")) {
            ItemStack item = player.getInventory().getItem(slot++);
            check(id + " survives and migrates before old expiry", item != null && item.getType() != Material.AIR
                    && shardItems.created(item) == created && shardItems.lifetime(item) == 48 * HOUR);
            check(id + " preserves custom metadata and rearms warning", "keep".equals(item.getItemMeta().getPersistentDataContainer().get(OTHER, PersistentDataType.STRING))
                    && shardItems.warnedBits(item) == 0 && !shardItems.abilityEnabled(item)
                    && ((Damageable) item.getItemMeta()).getDamage() == 11
                    && item.getItemMeta().lore().stream().anyMatch(c -> PLAIN.serialize(c).contains("48 hours"))
                    && item.getItemMeta().lore().stream().anyMatch(c -> PLAIN.serialize(c).equals("custom lore")));
            if (id.equals("shard_trident")) check("Theo skin and Riptide survive 48-hour migration",
                    NamespacedKey.fromString("veltryx:theo_trident").equals(item.getItemMeta().getItemModel())
                            && item.getEnchantmentLevel(Enchantment.RIPTIDE) == 3);
        }
        expiry.sweep(player, created + 48 * HOUR);
        for (int i = 0; i < 4; i++) check("expired item removed at 48 hours, slot " + i,
                player.getInventory().getItem(i) == null || player.getInventory().getItem(i).getType() == Material.AIR);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (!ready() || !isProbe(event.getPlayer())) return;
        guarded(() -> {
            Player p = event.getPlayer();
            check(p.getName() + " is not an operator and lacks vanilla kill permission", !p.isOp() && !p.hasPermission("minecraft.command.kill"));
            if (!p.hasPlayedBefore()) {
                check("new player has a pending starting teleport before rules", p.getPersistentDataContainer().has(PENDING)
                        && rules.needsAgreement(p));
                // Exercise an impatient attempt deterministically, before the
                // next-tick search or client-loaded event can complete.
                rules.open(p, null);
                rules.agree(p);
                check("early book and agreement cannot skip starting RTP", p.getPersistentDataContainer().has(PENDING)
                        && rules.needsAgreement(p));
            }
            if (p.getName().equals("vxBob")) {
                bobJoins++;
                if (bobJoins == 1) check("Bob is a new server player", !p.hasPlayedBefore());
                else {
                    check("Bob reconnects only after the self-kill test", reconnectRequested);
                    check("Bob is recognized as returning on reconnect", p.hasPlayedBefore());
                    check("successful first RTP marker remains cleared on reconnect", !p.getPersistentDataContainer().has(PENDING));
                    Bukkit.getScheduler().runTaskLater(this, () -> guarded(() -> {
                        check("reconnecting does not trigger a second automatic RTP", bobTeleports == 1);
                        check("reconnecting does not lose rules agreement", !rules.needsAgreement(p));
                        check("Alice died exactly once; Bob was never killed", deaths == 1 && !p.isDead() && p.getHealth() > 0);
                        // Wait for the reconnecting client to acknowledge that it
                        // drained its packet queue before declaring success.
                        awaitingAck = true; signal(p, "VX_DONE");
                    }), 100L);
                }
            } else check("Alice is a new server player", !p.hasPlayedBefore());
        });
    }

    @EventHandler public void onLoaded(PlayerClientLoadedWorldEvent event) {
        if (ready() && isProbe(event.getPlayer())) loaded++;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        if (!ready() || !isProbe(event.getPlayer()) || event.getCause() != PlayerTeleportEvent.TeleportCause.PLUGIN) return;
        guarded(() -> {
            Player p = event.getPlayer(); Location to = event.getTo();
            check("automatic RTP happens before rules acceptance", rules.needsAgreement(p));
            check("automatic RTP goes to a safe Overworld surface", to != null && to.getWorld().getEnvironment() == World.Environment.NORMAL
                    && to.getBlock().isPassable() && to.clone().add(0, 1, 0).getBlock().isPassable()
                    && to.clone().subtract(0, 1, 0).getBlock().getType().isSolid());
            if (p.getName().equals("vxAlice")) aliceTeleports++; else bobTeleports++;
            if (!prompted && aliceTeleports == 1 && bobTeleports == 1) {
                prompted = true;
                Bukkit.getScheduler().runTaskLater(this, () -> guarded(() -> {
                    Player alice = Bukkit.getPlayerExact("vxAlice"), bob = Bukkit.getPlayerExact("vxBob");
                    check("both clients reached the loaded event", loaded >= 2 && alice != null && bob != null);
                    check("both successful RTP pending markers cleared", !alice.getPersistentDataContainer().has(PENDING)
                            && !bob.getPersistentDataContainer().has(PENDING));
                    shardChecks(alice);
                    gatedSent = true; signal(alice, "VX_GATED_NOW");
                }), 30L);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        if (!ready() || !isProbe(event.getPlayer())) return;
        guarded(() -> {
            String message = event.getMessage();
            if (message.equalsIgnoreCase("/rules vxprobe-done")) {
                check("reconnected client acknowledges completion", awaitingAck && !event.isCancelled()
                        && event.getPlayer().getName().equals("vxBob"));
                signal(event.getPlayer(), "VX_CONFIRMED");
                complete = true; getLogger().info("LIVE_GAMEPLAY_ALL_PASS " + passed + " (two real headless 26.3 clients)");
                Bukkit.getScheduler().runTaskLater(this, Bukkit::shutdown, 200L);
            } else if (message.equalsIgnoreCase("/rules agree")) {
                check("rules command is not blocked", !event.isCancelled());
                Bukkit.getScheduler().runTaskLater(this, () -> guarded(() -> {
                    Player a = Bukkit.getPlayerExact("vxAlice"), b = Bukkit.getPlayerExact("vxBob");
                    if (!targetSent && a != null && b != null && !rules.needsAgreement(a) && !rules.needsAgreement(b)) {
                        targetSent = true; signal(a, "VX_TARGET_NOW");
                    }
                }), 10L);
            } else if (message.equalsIgnoreCase("/kill vxBob")) {
                check("targeted kill reaches the command after agreement", targetSent && !event.isCancelled());
                Bukkit.getScheduler().runTaskLater(this, () -> guarded(() -> {
                    Player a = Bukkit.getPlayerExact("vxAlice"), b = Bukkit.getPlayerExact("vxBob");
                    check("target argument kills neither caller nor target", a != null && b != null && !a.isDead() && !b.isDead()
                            && a.getHealth() > 0 && b.getHealth() > 0 && deaths == 0);
                    selfSent = true; signal(a, "VX_SELF_NOW");
                }), 10L);
            } else if (message.equalsIgnoreCase("/kill")) {
                if (!selfSent) {
                    check("rules gate blocks /kill before agreement", gatedSent && event.isCancelled()
                            && rules.needsAgreement(event.getPlayer()));
                    Bukkit.getScheduler().runTaskLater(this, () -> guarded(() -> {
                        Player a = Bukkit.getPlayerExact("vxAlice"), b = Bukkit.getPlayerExact("vxBob");
                        check("blocked pre-agreement command killed neither player", a != null && b != null
                                && !a.isDead() && !b.isDead() && deaths == 0);
                        signal(a, "VX_AGREE_NOW"); signal(b, "VX_AGREE_NOW");
                    }), 10L);
                } else check("bare kill reaches command without OP", !event.isCancelled() && !event.getPlayer().isOp());
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent event) {
        if (!ready() || !isProbe(event.getEntity())) return;
        guarded(() -> {
            deaths++;
            check("non-op dies from own /kill", event.getEntity().getName().equals("vxAlice") && selfSent && deaths == 1);
            Bukkit.getScheduler().runTaskLater(this, () -> guarded(() -> {
                Player bob = Bukkit.getPlayerExact("vxBob");
                check("other player remains alive", bob != null && !bob.isDead() && bob.getHealth() > 0);
                reconnectRequested = true; signal(bob, "VX_RECONNECT_NOW");
            }), 10L);
        });
    }

    private boolean ready() { return veltryx != null && !complete; }
    private boolean isProbe(Player player) { return player.getName().equals("vxAlice") || player.getName().equals("vxBob"); }
    private void signal(Player player, String message) { player.sendMessage(Component.text(message)); }
    private void check(String name, boolean ok) { if (!ok) throw new AssertionError(name); passed++; }
    private static Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }
    private void guarded(Checked task) { try { task.run(); } catch (Throwable ex) { fail(ex); } }
    private void fail(Throwable failure) {
        if (complete) return;
        complete = true; getLogger().log(Level.SEVERE, "LIVE_GAMEPLAY_FAILURE", failure);
        Bukkit.getScheduler().runTaskLater(this, Bukkit::shutdown, 1L);
    }
    @FunctionalInterface private interface Checked { void run() throws Exception; }
}
