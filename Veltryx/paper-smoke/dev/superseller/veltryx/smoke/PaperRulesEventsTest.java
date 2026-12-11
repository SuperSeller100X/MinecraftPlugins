package dev.superseller.veltryx.smoke;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rules.RuleAgreementStore;
import dev.superseller.veltryx.rules.RulesListener;
import dev.superseller.veltryx.rules.RulesService;
import io.papermc.paper.event.player.AsyncChatEvent;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.inventory.EquipmentSlot;

/** Real Paper event objects and Adventure book presentation without booting a server. */
public final class PaperRulesEventsTest {
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("paper-rules-events-");
        try {
            UUID id = UUID.randomUUID();
            List<Book> books = new ArrayList<>();
            int[] inventoryAccesses = {0};
            Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                    (proxy, method, values) -> switch (method.getName()) {
                        case "getUniqueId" -> id;
                        case "getName" -> "Paper test";
                        case "isOnline", "isOp", "hasPermission" -> true;
                        case "locale" -> Locale.ENGLISH;
                        case "openBook" -> { books.add((Book) values[0]); yield null; }
                        case "getInventory" -> { inventoryAccesses[0]++; yield null; }
                        case "equals" -> proxy == values[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> defaultValue(method.getReturnType());
                    });
            Block block = proxy(Block.class);
            Item item = proxy(Item.class);
            ExperienceOrb orb = proxy(ExperienceOrb.class);
            RuleAgreementStore store = new RuleAgreementStore(dir.resolve("rules-agreements.properties"), Logger.getLogger("paper-rules"));
            store.load();
            Messages messages = new Messages(null);
            Field templates = Messages.class.getDeclaredField("templates");
            templates.setAccessible(true);
            templates.set(messages, Map.of("rules.accepted-en", "saved", "rules.already-en", "already",
                    "rules.open-first-en", "read first", "rules.open-failed-en", "failed", "rules.save-failed-en", "failed"));
            RulesService rules = new RulesService(store, messages, Logger.getLogger("paper-rules"));
            RulesListener gate = new RulesListener(rules);
            check("real API precedes the offline stubs", !String.valueOf(Player.class.getProtectionDomain()
                    .getCodeSource().getLocation()).contains("offline-classes"));
            check("teleports use a separate handler list", PlayerMoveEvent.getHandlerList() != PlayerTeleportEvent.getHandlerList());
            check("armor stands use a separate handler list", PlayerInteractEntityEvent.getHandlerList() != PlayerArmorStandManipulateEvent.getHandlerList());
            check("interact-at inherits the general entity handler list", PlayerInteractEntityEvent.getHandlerList() == PlayerInteractAtEntityEvent.getHandlerList());
            check("creative inventory clicks share the inventory click handler", InventoryClickEvent.getHandlerList() == InventoryCreativeEvent.getHandlerList());
            check("entity damage subclasses share the damage handler", EntityDamageEvent.getHandlerList() == EntityDamageByEntityEvent.getHandlerList());

            // No session is present yet, so attempted actions cannot enqueue reminders.
            checkEvents(gate, player, block, item, orb, true);
            rules.open(player, null);
            check("real Adventure Book is sent to the player", books.size() == 1 && books.get(0).pages().size() == 4);
            check("book presentation never accesses the player's inventory", inventoryAccesses[0] == 0);
            rules.agree(player);
            check("explicit agreement is saved on the real API path", store.hasAgreed(id) && Files.isRegularFile(dir.resolve("rules-agreements.properties")));
            checkEvents(gate, player, block, item, orb, false);
            System.out.println("Real Paper rules event integration: " + passed + " passed.");
        } finally {
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
    }

    @SuppressWarnings("deprecation")
    private static void checkEvents(RulesListener gate, Player player, Block block, Item item, ExperienceOrb orb, boolean pending) {
        Location from = new Location(null, 1, 64, 1, 0, 0);
        Location rotation = new Location(null, 1, 64, 1, 90, 0);
        PlayerMoveEvent move = new PlayerMoveEvent(player, from, rotation);
        gate.onMove(move);
        check("real movement cancellation=" + pending, move.isCancelled() == pending);
        PlayerTeleportEvent teleport = new PlayerTeleportEvent(player, from, new Location(null, 2, 64, 1));
        gate.onTeleport(teleport);
        check("real teleport cancellation=" + pending, teleport.isCancelled() == pending);
        PlayerCommandPreprocessEvent command = new PlayerCommandPreprocessEvent(player, "/spawn", Set.of(player));
        gate.onCommand(command);
        check("real command cancellation=" + pending, command.isCancelled() == pending);
        PlayerCommandPreprocessEvent allow = new PlayerCommandPreprocessEvent(player, "/veltryx:rules agree", Set.of(player));
        gate.onCommand(allow);
        check("namespaced book command stays available", !allow.isCancelled());
        AsyncPlayerChatEvent chat = new AsyncPlayerChatEvent(true, player, "hello", Set.of(player));
        gate.onLegacyChat(chat);
        check("real legacy chat cancellation=" + pending, chat.isCancelled() == pending);
        Component message = Component.text("hello");
        AsyncChatEvent modern = new AsyncChatEvent(true, player, Set.of(), (source, name, body, viewer) -> body,
                message, message, SignedMessage.system("hello", message));
        gate.onChat(modern);
        check("real modern chat cancellation=" + pending, modern.isCancelled() == pending);
        BlockBreakEvent breaking = new BlockBreakEvent(block, player);
        gate.onBreak(breaking);
        check("real block break cancellation=" + pending, breaking.isCancelled() == pending);
        PlayerInteractEvent interaction = new PlayerInteractEvent(player, Action.RIGHT_CLICK_BLOCK, null, block, BlockFace.UP, EquipmentSlot.HAND);
        gate.onInteract(interaction);
        check("real interaction cancellation=" + pending, interaction.isCancelled() == pending);
        if (pending) check("cancelled interaction also denies item use", interaction.useItemInHand() == org.bukkit.event.Event.Result.DENY);
        PlayerItemHeldEvent held = new PlayerItemHeldEvent(player, 0, 1);
        gate.onHeld(held);
        check("real hotbar cancellation=" + pending, held.isCancelled() == pending);
        PlayerInteractEntityEvent entityInteraction = new PlayerInteractEntityEvent(player, item);
        gate.onInteractEntity(entityInteraction);
        check("real entity interaction cancellation=" + pending, entityInteraction.isCancelled() == pending);
        var source = proxy(org.bukkit.damage.DamageSource.class);
        EntityDamageByEntityEvent attack = new EntityDamageByEntityEvent(player, item,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK, source, 1.0);
        gate.onDamage(attack);
        check("real attack cancellation=" + pending, attack.isCancelled() == pending);
        EntityDamageByEntityEvent victim = new EntityDamageByEntityEvent(item, player,
                EntityDamageEvent.DamageCause.ENTITY_ATTACK, source, 1.0);
        gate.onDamage(victim);
        check("real player damage protection=" + pending, victim.isCancelled() == pending);
        VehicleEnterEvent vehicle = new VehicleEnterEvent(proxy(org.bukkit.entity.Vehicle.class), player);
        gate.onVehicleEnter(vehicle);
        check("real vehicle entry cancellation=" + pending, vehicle.isCancelled() == pending);
        EntityPickupItemEvent pickup = new EntityPickupItemEvent(player, item, 0);
        gate.onPickup(pickup);
        check("real item pickup cancellation=" + pending, pickup.isCancelled() == pending);
        PlayerPickupExperienceEvent xp = new PlayerPickupExperienceEvent(player, orb);
        gate.onPickupExperience(xp);
        check("real experience pickup cancellation=" + pending, xp.isCancelled() == pending);
        FoodLevelChangeEvent food = new FoodLevelChangeEvent(player, 10);
        gate.onFood(food);
        check("real hunger protection=" + pending, food.isCancelled() == pending);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> defaultValue(method.getReturnType()));
    }
    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == int.class) return 0;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return null;
    }
    private static void check(String name, boolean condition) {
        if (!condition) throw new AssertionError(name);
        passed++;
    }
}
