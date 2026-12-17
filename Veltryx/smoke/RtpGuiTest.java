package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.rtp.RtpCommand;
import dev.superseller.veltryx.rtp.RtpGui;
import dev.superseller.veltryx.rtp.RtpService;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** Exercises the actual menu and click routing with offline Bukkit doubles. */
public final class RtpGuiTest {
    private static final Logger LOG = Logger.getLogger("rtp-gui-test");
    private static final Path RESOURCES = Path.of("src/main/resources");
    private static int passed, failed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("veltryx-rtp-gui-");
        try { run(dir); }
        finally {
            Bukkit.testScheduler = null;
            Bukkit.testInventoryFactory = null;
            Bukkit.testWorlds = List.of();
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("RTP GUI: " + passed + " passed, " + failed + " failed.");
        if (failed != 0) System.exit(1);
    }

    private static void run(Path dir) throws Exception {
        Scheduler scheduler = new Scheduler();
        FakePlugin plugin = new FakePlugin(dir);
        Bukkit.testScheduler = scheduler;
        Bukkit.testInventoryFactory = TestInventory::new;
        PlatformScheduler.init(plugin);
        Messages messages = new Messages(plugin);
        messages.reload();
        RtpService service = new RtpService(new VeltryxConfig(new YamlConfiguration()), messages);
        RtpGui gui = new RtpGui(service);
        List<World.Environment> searched = new ArrayList<>();
        List<java.util.concurrent.CompletableFuture<org.bukkit.Chunk>> loads = new ArrayList<>();
        Bukkit.testWorlds = List.of(world(World.Environment.NORMAL, searched, loads),
                world(World.Environment.NETHER, searched, loads), world(World.Environment.THE_END, searched, loads));

        Viewer viewer = new Viewer(scheduler);
        gui.open(viewer.player);
        check("menu presentation is scheduled", viewer.open == null);
        scheduler.drain();
        Inventory menu = viewer.open;
        check("menu opens on the player owner", menu != null && viewer.wrongOwner == 0);
        eq("menu size", menu.getSize(), 27);
        check("menu has its own holder", menu.getHolder() instanceof RtpGui.Holder && menu.getHolder().getInventory() == menu);
        check("old grass position is empty", menu.getItem(10) == null);
        eq("grass moves one slot right", menu.getItem(11).getType(), Material.GRASS_BLOCK);
        eq("nether stays centered", menu.getItem(13).getType(), Material.NETHERRACK);
        eq("end stays in its original slot", menu.getItem(15).getType(), Material.END_STONE);
        eq("caves appear below the Overworld", menu.getItem(20).getType(), Material.DEEPSLATE);
        eq("info clock stays in place", menu.getItem(22).getType(), Material.CLOCK);
        eq("world icons are evenly spaced", 13 - 11, 15 - 13);
        check("menu respects earlier cancellation", RtpGui.class.getMethod("onClick", InventoryClickEvent.class)
                .getAnnotation(EventHandler.class).ignoreCancelled());

        Click old = new Click(menu, menu, viewer.player, 10);
        scheduler.owned(() -> gui.onClick(old));
        check("old grass slot is cancelled and inert", old.isCancelled() && viewer.closes == 0 && searched.isEmpty());
        Click info = new Click(menu, menu, viewer.player, 22);
        scheduler.owned(() -> gui.onClick(info));
        check("information slot is inert", info.isCancelled() && viewer.closes == 0 && searched.isEmpty());
        Click bottom = new Click(menu, new TestInventory(null, 36), viewer.player, 11);
        scheduler.owned(() -> gui.onClick(bottom));
        check("same slot in player inventory cannot teleport", bottom.isCancelled() && viewer.closes == 0 && searched.isEmpty());
        Click outside = new Click(menu, null, viewer.player, 11);
        scheduler.owned(() -> gui.onClick(outside));
        check("outside click cannot teleport", outside.isCancelled() && viewer.closes == 0 && searched.isEmpty());
        Click alreadyCancelled = new Click(menu, menu, viewer.player, 11);
        alreadyCancelled.setCancelled(true);
        scheduler.owned(() -> gui.onClick(alreadyCancelled));
        check("previously cancelled grass click does not start RTP", viewer.closes == 0 && searched.isEmpty());
        Inventory other = new TestInventory(null, 27);
        Click unrelated = new Click(other, other, viewer.player, 11);
        scheduler.owned(() -> gui.onClick(unrelated));
        check("other inventories are untouched", !unrelated.isCancelled() && viewer.closes == 0 && searched.isEmpty());

        verifyDestination(gui, scheduler, searched, loads, 11, List.of(World.Environment.NORMAL), "Overworld");
        verifyDestination(gui, scheduler, searched, loads, 13, List.of(World.Environment.NORMAL, World.Environment.NETHER), "Nether");
        verifyDestination(gui, scheduler, searched, loads, 15, List.of(World.Environment.NORMAL, World.Environment.NETHER, World.Environment.THE_END), "End");
        verifyDestination(gui, scheduler, searched, loads, 20, List.of(World.Environment.NORMAL), "Caves");

        RtpCommand command = new RtpCommand(gui, service, messages);
        org.bukkit.command.Command rtp = new org.bukkit.command.Command() { };
        eq("tab completion lists caves", command.onTabComplete(viewer.player, rtp, "rtp", new String[]{"C"}), List.of("caves"));
        eq("tab completion keeps the existing destinations", command.onTabComplete(viewer.player, rtp, "rtp", new String[]{""}),
                List.of("overworld", "caves", "nether", "end"));
        for (String word : List.of("caves", "cave", "CAVES")) {
            Viewer direct = new Viewer(scheduler);
            searched.clear();
            int before = loads.size();
            scheduler.owned(() -> command.onCommand(direct.player, rtp, "rtp", new String[]{word}));
            scheduler.drain(); // global border planning, then the player-owned chunk request
            eq("/rtp " + word + " uses the Overworld", searched, List.of(World.Environment.NORMAL));
            eq("/rtp " + word + " requests a chunk", loads.size(), before + 1);
            check("/rtp " + word + " does not open the picker", direct.open == null && direct.wrongOwner == 0);
        }
        service.shutdown();
    }

    private static void verifyDestination(RtpGui gui, Scheduler scheduler, List<World.Environment> searched,
                                          List<java.util.concurrent.CompletableFuture<org.bukkit.Chunk>> loads,
                                          int slot, List<World.Environment> expected, String name) {
        Viewer player = new Viewer(scheduler);
        gui.open(player.player);
        scheduler.drain();
        searched.clear();
        int before = loads.size();
        Click click = new Click(player.open, player.open, player.player, slot);
        scheduler.owned(() -> gui.onClick(click));
        scheduler.drain(); // global border planning, then the player-owned chunk request
        check(name + " click is cancelled to protect inventory", click.isCancelled());
        eq(name + " closes the menu", player.closes, 1);
        eq(name + " routes to the correct world environment", searched, expected);
        eq(name + " requests a chunk asynchronously", loads.size(), before + 1);
        eq(name + " player interactions use the owner", player.wrongOwner, 0);
    }

    private static World world(World.Environment environment, List<World.Environment> searched,
                               List<java.util.concurrent.CompletableFuture<org.bukkit.Chunk>> loads) {
        return (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getEnvironment")) { searched.add(environment); return environment; }
                    if (method.getName().equals("getWorldBorder")) {
                        return (org.bukkit.WorldBorder) Proxy.newProxyInstance(org.bukkit.WorldBorder.class.getClassLoader(),
                                new Class<?>[]{org.bukkit.WorldBorder.class}, (border, called, values) -> switch (called.getName()) {
                                    case "getCenter" -> new org.bukkit.Location((World) proxy, 0, 0, 0);
                                    case "getSize" -> 60_000_000d;
                                    case "isInside" -> true;
                                    default -> defaultValue(called.getReturnType());
                                });
                    }
                    if (method.getName().equals("getChunkAtAsync")) {
                        var future = new java.util.concurrent.CompletableFuture<org.bukkit.Chunk>();
                        loads.add(future);
                        return future;
                    }
                    return defaultValue(method.getReturnType());
                });
    }
    private static void check(String name, boolean value) {
        if (value) passed++; else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(String name, Object actual, Object expected) {
        check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected));
    }
    private static Object defaultValue(Class<?> type) {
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
    private static final class FakePlugin extends JavaPlugin {
        final Path data;
        FakePlugin(Path data) { this.data = data; }
        @Override public java.io.File getDataFolder() { return data.toFile(); }
        @Override public Logger getLogger() { return LOG; }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(RESOURCES.resolve(name)); } catch (Exception ex) { return null; }
        }
    }
    private static final class Scheduler implements BukkitScheduler {
        final Deque<Runnable> tasks = new ArrayDeque<>();
        final Deque<Runnable> async = new ArrayDeque<>();
        boolean inOwner;
        public BukkitTask runTask(Plugin plugin, Runnable task) { tasks.add(task); return () -> { }; }
        public BukkitTask runTaskAsynchronously(Plugin plugin, Runnable task) { async.add(task); return () -> { }; }
        public BukkitTask runTaskLater(Plugin plugin, Runnable task, long delay) { tasks.add(task); return () -> { }; }
        public BukkitTask runTaskTimer(Plugin plugin, Runnable task, long delay, long period) { return () -> { }; }
        void owned(Runnable task) {
            boolean previous = inOwner; inOwner = true;
            try { task.run(); } finally { inOwner = previous; }
        }
        void drain() { while (!tasks.isEmpty()) owned(tasks.removeFirst()); }
    }
    private static final class TestInventory implements Inventory {
        final InventoryHolder holder;
        final ItemStack[] items;
        TestInventory(InventoryHolder holder, int size) { this.holder = holder; items = new ItemStack[size]; }
        public void setItem(int slot, ItemStack item) { items[slot] = item; }
        public ItemStack getItem(int slot) { return items[slot]; }
        public int getSize() { return items.length; }
        public ItemStack[] getContents() { return items; }
        public InventoryHolder getHolder() { return holder; }
    }
    private static final class Viewer implements InvocationHandler {
        final UUID id = UUID.randomUUID();
        final Scheduler scheduler;
        final Player player;
        Inventory open;
        int closes, wrongOwner;
        Viewer(Scheduler scheduler) {
            this.scheduler = scheduler;
            player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        private void requireOwner() { if (!scheduler.inOwner) wrongOwner++; }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> "RtpViewer";
                case "isOnline", "hasPermission" -> true;
                case "openInventory" -> { requireOwner(); open = (Inventory) args[0]; yield null; }
                case "closeInventory" -> { requireOwner(); closes++; yield null; }
                case "sendMessage" -> { requireOwner(); yield null; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
    }
    private static final class Click extends InventoryClickEvent {
        final Inventory top, clicked;
        final Player player;
        final int slot;
        Click(Inventory top, Inventory clicked, Player player, int slot) {
            this.top = top; this.clicked = clicked; this.player = player; this.slot = slot;
        }
        @Override public Inventory getInventory() { return top; }
        @Override public Inventory getClickedInventory() { return clicked; }
        @Override public HumanEntity getWhoClicked() { return player; }
        @Override public int getSlot() { return slot; }
    }
}
