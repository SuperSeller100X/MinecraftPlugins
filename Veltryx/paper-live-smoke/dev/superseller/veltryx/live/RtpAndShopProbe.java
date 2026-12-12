package dev.superseller.veltryx.live;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.rtp.RtpSafety;
import dev.superseller.veltryx.rtp.RtpService;
import dev.superseller.veltryx.shards.ShardCatalog;
import dev.superseller.veltryx.shards.ShardItems;
import dev.superseller.veltryx.skins.SkinCatalog;
import dev.superseller.veltryx.skins.SkinOwnershipStore;
import dev.superseller.veltryx.skins.SkinService;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Destructive, opt-in integration probe for a disposable Paper server only.
 * It changes world borders, generates chunks and shuts the server down. Proxy
 * players exercise the real RTP flow and real terrain, not a client or actual
 * player teleport. See paper-live-smoke/README.md before running it.
 */
public final class RtpAndShopProbe extends JavaPlugin {
    private static final UUID LEGACY_OWNER = UUID.fromString("c0ffee00-0000-4000-8000-000000000001");
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private final List<String> cases = List.of("overworld", "caves", "nether", "end",
            "overworld", "caves", "nether", "end", "overworld", "caves", "nether", "end",
            "centered-overworld", "centered-caves", "centered-nether", "centered-end", "moving-border");
    private int passed, index;
    private JavaPlugin veltryx;
    private Messages messages;
    private Viewer viewer;
    private RtpService service;
    private World activeWorld;
    private String activeCase;
    private long started;
    private boolean complete;

    @Override public void onEnable() {
        if (!Boolean.getBoolean("veltryx.live-smoke")) {
            getLogger().warning("Live probe disabled: it is only for an explicitly opted-in disposable server.");
            return;
        }
        getServer().getScheduler().runTaskLater(this, () -> {
            try {
                veltryx = (JavaPlugin) Bukkit.getPluginManager().getPlugin("Veltryx");
                check("Veltryx enabled", veltryx != null && veltryx.isEnabled());
                messages = (Messages) field(veltryx, "messages");
                testLegacyShopSkin();
                for (World.Environment environment : List.of(World.Environment.NORMAL, World.Environment.NETHER, World.Environment.THE_END)) {
                    World world = findWorld(environment);
                    check(environment + " world is loaded", world != null);
                    world.getWorldBorder().setCenter(3000, -3000);
                    world.getWorldBorder().setSize(4000);
                }
                next();
                getServer().getScheduler().runTaskTimer(this, this::poll, 5L, 5L);
            } catch (Throwable failure) { fail(failure); }
        }, 20L);
    }

    private void testLegacyShopSkin() throws Exception {
        SkinService skins = (SkinService) field(veltryx, "skins");
        ShardItems items = (ShardItems) field(veltryx, "shardItems");
        ShardCatalog shop = (ShardCatalog) field(veltryx, "shardCatalog");
        String before = Files.readString(veltryx.getDataFolder().toPath().resolve("skins.yml"));
        check("legacy fixture actually contains the old shop skin", before.contains("shard_trident:"));
        check("legacy shop ID and model alias absent from real Paper catalog", skins.catalog().find("shard_trident") == null
                && skins.catalog().find("legacy_alias") == null);
        check("unrelated custom skin survives legacy catalog", skins.catalog().find("custom_trident") != null);
        check("legacy ownership records retained", skins.ownership().owns(LEGACY_OWNER, "shard_trident")
                && skins.ownership().owns(LEGACY_OWNER, "legacy_alias"));
        check("new raw shop-item grants are rejected", skins.ownership().grant(UUID.randomUUID(), "shard_trident") == SkinOwnershipStore.Result.UNAVAILABLE);
        check("legacy grants do not expose any skin", skins.availableTo(LEGACY_OWNER).isEmpty());
        skins.reload();
        check("legacy file not rewritten", before.equals(Files.readString(veltryx.getDataFolder().toPath().resolve("skins.yml"))));
        check("shop price unchanged", shop.byId("shard_trident").priceShards() == 400);
        ItemStack shard = items.create(shop.byId("shard_trident"), 0);
        check("actual shop item keeps its model and identity", ShardItems.SHARD_TRIDENT_MODEL.equals(shard.getItemMeta().getItemModel())
                && "shard_trident".equals(items.itemId(shard)));
        Viewer player = new Viewer(LEGACY_OWNER); player.hand = shard;
        check("old shop ID cannot be applied", skins.apply(player.player, "shard_trident") == SkinService.Result.UNKNOWN);
        check("old model alias cannot be applied", skins.apply(player.player, "legacy_alias") == SkinService.Result.UNKNOWN);
        check("Theo directly granted without a rank", skins.ownership().grant(LEGACY_OWNER, "theo_trident") == SkinOwnershipStore.Result.SAVED);
        check("Theo still applies to an existing matching item", skins.apply(player.player, "theo_trident") == SkinService.Result.APPLIED
                && SkinCatalog.THEO_MODEL.equals(player.hand.getItemMeta().getItemModel()) && "shard_trident".equals(items.itemId(player.hand)));
        check("applying a skin never delivered an item", player.deliveries == 0);
    }

    private void next() {
        if (index == cases.size()) {
            complete = true;
            getLogger().info("LIVE_RTP_SHOP_ALL_PASS " + passed + " (16 real-terrain searches, 1 moving-border rejection; proxy players)");
            Bukkit.shutdown();
            return;
        }
        activeCase = cases.get(index++);
        boolean moveBorder = activeCase.equals("moving-border");
        boolean centered = activeCase.startsWith("centered-");
        String destination = moveBorder ? "overworld" : centered ? activeCase.substring("centered-".length()) : activeCase;
        World.Environment env = destination.equals("nether") ? World.Environment.NETHER
                : destination.equals("end") ? World.Environment.THE_END : World.Environment.NORMAL;
        activeWorld = findWorld(env);
        activeWorld.getWorldBorder().setCenter(centered ? 0 : 3000, centered ? 0 : -3000);
        activeWorld.getWorldBorder().setSize(centered ? 8000 : 4000);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("rtp.radius", 10_000_000);
        yaml.set("rtp.min-distance", 500);
        yaml.set("rtp.max-attempts", 25);
        yaml.set("rtp.countdown-seconds", 1);
        yaml.set("rtp.cooldown-seconds", moveBorder ? 60 : 0);
        service = new RtpService(new VeltryxConfig(yaml), messages);
        viewer = new Viewer(UUID.randomUUID());
        if (moveBorder) viewer.countdownHook = () -> {
            activeWorld.getWorldBorder().setCenter(20_000_000, 20_000_000);
            activeWorld.getWorldBorder().setSize(100);
        };
        started = System.nanoTime();
        service.start(viewer.player, destination);
    }

    private void poll() {
        if (complete) return;
        try {
            if ((System.nanoTime() - started) > java.util.concurrent.TimeUnit.SECONDS.toNanos(120))
                throw new AssertionError(activeCase + " timed out");
            if (viewer.hasMessage("Could not find")) {
                check("only the moving-border scenario fails", activeCase.equals("moving-border"));
                check("moving border prevented teleport", viewer.destination == null);
                check("failed search refunded cooldown", service.cooldownLeft(viewer.player) == 0);
                service.shutdown(); next(); return;
            }
            if (viewer.hasMessage("Teleported to")) {
                check("moving-border search never succeeds", !activeCase.equals("moving-border"));
                check(activeCase + " called asynchronous teleport once", viewer.teleports == 1 && viewer.destination != null);
                String kind = activeCase.startsWith("centered-") ? activeCase.substring("centered-".length()) : activeCase;
                verifyTerrain(kind, viewer.destination);
                service.shutdown(); next();
            }
        } catch (Throwable failure) { fail(failure); }
    }

    private void verifyTerrain(String kind, Location spot) {
        World world = spot.getWorld();
        check(kind + " selected the intended world", world == activeWorld);
        double left = world.getWorldBorder().getCenter().getX() - world.getWorldBorder().getSize() / 2;
        double right = world.getWorldBorder().getCenter().getX() + world.getWorldBorder().getSize() / 2;
        double front = world.getWorldBorder().getCenter().getZ() - world.getWorldBorder().getSize() / 2;
        double back = world.getWorldBorder().getCenter().getZ() + world.getWorldBorder().getSize() / 2;
        int x = spot.getBlockX(), y = spot.getBlockY(), z = spot.getBlockZ();
        check(kind + " fully inside actual border", world.getWorldBorder().isInside(spot)
                && x >= left && x + 1 <= right && z >= front && z + 1 <= back);
        check(kind + " respects configured minimum", Math.abs(x) >= 500 || Math.abs(z) >= 500);
        Block ground = world.getBlockAt(x, y - 1, z), feet = world.getBlockAt(x, y, z), head = world.getBlockAt(x, y + 1, z);
        check(kind + " has safe footing and air in actual terrain", RtpSafety.isSafe(ground.getType().name(), ground.getType().isSolid(),
                feet.getType().name(), head.getType().name()));
        if (kind.equals("nether")) {
            boolean air = y <= 110;
            for (int n = 2; n < 8; n++) air &= RtpSafety.isAir(world.getBlockAt(x, y + n, z).getType().name());
            check("Nether has eight blocks of air below its roof", air);
        } else {
            int top = world.getHighestBlockYAt(x, z, HeightMap.WORLD_SURFACE);
            if (kind.equals("caves")) {
                boolean naturalRoof = false;
                for (int roof = y + 2; roof <= Math.min(top, y + 64); roof++) {
                    var type = world.getBlockAt(x, roof, z).getType();
                    if (!RtpSafety.isAir(type.name())) { naturalRoof = type.isSolid() && RtpSafety.isNaturalCaveRoof(type.name()); break; }
                }
                check("cave is below terrain with a natural roof", y <= top - 4 && naturalRoof);
            } else check(kind + " is the actual surface", y == top + 1);
        }
        getLogger().info("LIVE_RTP_DESTINATION " + kind + " " + world.getName() + " " + x + " " + y + " " + z);
    }

    private World findWorld(World.Environment environment) {
        return Bukkit.getWorlds().stream().filter(world -> world.getEnvironment() == environment).findFirst().orElse(null);
    }
    private Object field(Object object, String name) throws Exception {
        Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return field.get(object);
    }
    private void check(String name, boolean value) { if (!value) throw new AssertionError(name); passed++; }
    private void fail(Throwable failure) {
        if (complete) return;
        complete = true;
        getLogger().log(Level.SEVERE, "LIVE_RTP_SHOP_FAILURE " + activeCase, failure);
        if (service != null) service.shutdown();
        Bukkit.shutdown();
    }

    private static final class Viewer {
        final UUID id; final List<String> messages = new ArrayList<>(); final Player player;
        ItemStack hand; Location destination; int teleports, deliveries; Runnable countdownHook;
        @SuppressWarnings("unchecked") Viewer(UUID id) {
            this.id = id;
            EntityScheduler scheduler = (EntityScheduler) Proxy.newProxyInstance(EntityScheduler.class.getClassLoader(),
                    new Class<?>[]{EntityScheduler.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "run" -> Bukkit.getGlobalRegionScheduler().run((Plugin) args[0], (Consumer<ScheduledTask>) args[1]);
                        case "runDelayed" -> Bukkit.getGlobalRegionScheduler().runDelayed((Plugin) args[0], (Consumer<ScheduledTask>) args[1], (long) args[3]);
                        default -> zero(method.getReturnType());
                    });
            PlayerInventory inventory = (PlayerInventory) Proxy.newProxyInstance(PlayerInventory.class.getClassLoader(),
                    new Class<?>[]{PlayerInventory.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getItemInMainHand" -> hand == null ? null : hand.clone();
                        case "setItemInMainHand" -> { hand = ((ItemStack) args[0]).clone(); yield null; }
                        case "addItem" -> { deliveries++; yield new java.util.HashMap<>(); }
                        default -> zero(method.getReturnType());
                    });
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, (proxy, method, args) -> switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> "LiveProbe";
                case "isOnline" -> true;
                case "getScheduler" -> scheduler;
                case "getInventory" -> inventory;
                case "sendMessage" -> { if (args != null) for (Object arg : args) if (arg instanceof Component c) messages.add(PLAIN.serialize(c)); yield null; }
                case "sendActionBar" -> { if (countdownHook != null) { Runnable hook = countdownHook; countdownHook = null; hook.run(); } yield null; }
                case "teleportAsync" -> { teleports++; destination = ((Location) args[0]).clone(); yield CompletableFuture.completedFuture(true); }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> zero(method.getReturnType());
            });
        }
        boolean hasMessage(String text) { return messages.stream().anyMatch(message -> message.contains(text)); }
    }
    private static Object zero(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == double.class) return 0d;
        if (type == float.class) return 0f;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return 0;
    }
}
