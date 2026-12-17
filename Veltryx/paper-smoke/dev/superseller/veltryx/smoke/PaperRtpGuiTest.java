package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rtp.RtpGui;
import dev.superseller.veltryx.rtp.RtpService;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;

/** Real Paper inventory-click objects and Adventure messages, without a running server. */
public final class PaperRtpGuiTest {
    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static int passed;

    public static void main(String[] args) throws Exception {
        Messages messages = new Messages(null);
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(Path.of("src/main/resources/messages.yml").toFile());
        Field templates = Messages.class.getDeclaredField("templates");
        templates.setAccessible(true);
        templates.set(messages, Map.of("rtp.world-missing", yaml.getString("rtp.world-missing")));
        Server server = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(), new Class<?>[]{Server.class},
                (proxy, method, values) -> method.getName().equals("getWorlds") ? List.of() : defaultValue(method.getReturnType()));
        Field serverField = Bukkit.class.getDeclaredField("server");
        serverField.setAccessible(true);
        serverField.set(null, server);
        RtpGui gui = new RtpGui(new RtpService(null, messages));
        Viewer viewer = new Viewer();
        Inventory top = inventory(new RtpGui.Holder(), 27);
        Inventory bottom = inventory(null, 36);
        InventoryView view = view(top, bottom, viewer.player);

        InventoryClickEvent old = click(view, 10);
        gui.onClick(old);
        check("old slot remains protected and inert", old.isCancelled() && viewer.closes == 0 && viewer.messages.isEmpty());
        assertDestination(gui, view, viewer, 11, "overworld");
        assertDestination(gui, view, viewer, 13, "nether");
        assertDestination(gui, view, viewer, 15, "end");
        assertDestination(gui, view, viewer, 20, "overworld"); // caves use the Overworld
        int before = viewer.messages.size(), closes = viewer.closes;
        InventoryClickEvent bottomClick = click(view, 38); // raw 38 is local player-inventory slot 11
        gui.onClick(bottomClick);
        check("bottom inventory slot 11 cannot start RTP", bottomClick.isCancelled() && viewer.messages.size() == before && viewer.closes == closes);
        InventoryClickEvent info = click(view, 22);
        gui.onClick(info);
        check("clock slot is inert", info.isCancelled() && viewer.messages.size() == before && viewer.closes == closes);
        InventoryClickEvent cancelled = click(view, 11);
        cancelled.setCancelled(true);
        gui.onClick(cancelled);
        check("earlier cancellation is respected", viewer.messages.size() == before && viewer.closes == closes);
        InventoryView other = view(inventory(null, 27), bottom, viewer.player);
        InventoryClickEvent unrelated = click(other, 11);
        gui.onClick(unrelated);
        check("other inventories are not affected", !unrelated.isCancelled() && viewer.messages.size() == before);
        System.out.println("Real Paper RTP click integration: " + passed + " passed.");
    }

    private static void assertDestination(RtpGui gui, InventoryView view, Viewer viewer, int slot, String kind) {
        int before = viewer.messages.size(), closes = viewer.closes;
        InventoryClickEvent event = click(view, slot);
        gui.onClick(event);
        check(kind + " inventory click is cancelled", event.isCancelled());
        check(kind + " closes the menu", viewer.closes == closes + 1);
        check(kind + " routes to the matching world", viewer.messages.size() == before + 1
                && viewer.messages.get(before).equals("The " + kind + " is not loaded on this server."));
    }
    private static InventoryClickEvent click(InventoryView view, int rawSlot) {
        return new InventoryClickEvent(view, InventoryType.SlotType.CONTAINER, rawSlot, ClickType.LEFT, InventoryAction.PICKUP_ALL);
    }
    private static Inventory inventory(InventoryHolder holder, int size) {
        return (Inventory) Proxy.newProxyInstance(Inventory.class.getClassLoader(), new Class<?>[]{Inventory.class},
                (proxy, method, values) -> switch (method.getName()) {
                    case "getHolder" -> holder;
                    case "getSize" -> size;
                    default -> defaultValue(method.getReturnType());
                });
    }
    private static InventoryView view(Inventory top, Inventory bottom, Player player) {
        return (InventoryView) Proxy.newProxyInstance(InventoryView.class.getClassLoader(), new Class<?>[]{InventoryView.class},
                (proxy, method, values) -> switch (method.getName()) {
                    case "getTopInventory" -> top;
                    case "getBottomInventory" -> bottom;
                    case "getPlayer" -> player;
                    case "getInventory" -> (int) values[0] < 0 ? null : ((int) values[0] < top.getSize() ? top : bottom);
                    case "convertSlot" -> (int) values[0] < top.getSize() ? (int) values[0] : (int) values[0] - top.getSize();
                    default -> defaultValue(method.getReturnType());
                });
    }
    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        passed++;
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
    private static final class Viewer implements InvocationHandler {
        final UUID id = UUID.randomUUID();
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        final List<String> messages = new ArrayList<>();
        int closes;
        public Object invoke(Object proxy, Method method, Object[] values) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "isOnline" -> true;
                case "closeInventory" -> { closes++; yield null; }
                case "sendMessage" -> {
                    for (Object value : values) if (value instanceof Component component) messages.add(PLAIN.serialize(component));
                    yield null;
                }
                case "equals" -> proxy == values[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> defaultValue(method.getReturnType());
            };
        }
    }
}
