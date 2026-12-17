package dev.superseller.veltryx.christmas;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.FoodProperties;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerToggleSprintEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

/** Candy delivery and a transient, sprint-only 20% movement modifier. */
public final class CandyCaneService implements Listener {
    public static final int DURATION_TICKS = 400;
    public static final double SPRINT_BONUS = 0.20;
    public static final NamespacedKey MODEL = NamespacedKey.fromString("veltryx:candy_cane");
    public static final NamespacedKey SPEED_KEY = NamespacedKey.fromString("veltryx:candy_cane_sprint");
    private final NamespacedKey itemKey;
    private final DataStore store;
    private final Messages messages;
    private final Logger logger;
    // Entity access only happens on its region thread; the map itself also supports Folia's parallel regions.
    private final Map<UUID, Boost> boosts = new ConcurrentHashMap<>();
    private final Object lifecycleLock = new Object();
    private volatile boolean stopped;
    private record Boost(Player player, UUID token) { }

    public CandyCaneService(Plugin plugin, DataStore store, Messages messages, Logger logger) {
        this.itemKey = new NamespacedKey(plugin, "candy_cane");
        this.store = store; this.messages = messages; this.logger = logger;
    }
    public ItemStack create() {
        ItemStack stack = new ItemStack(Material.PAPER);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) throw new IllegalStateException("Candy item metadata unavailable");
        meta.displayName(Txt.legacy("§cCandy §fCane"));
        meta.lore(Txt.legacy(List.of("§7Restores 5 hunger bars and full saturation.",
                "§7Eat for 4 seconds; sprint 20% faster for 20 seconds.")));
        meta.setItemModel(MODEL);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.BYTE, (byte) 1);
        if (!stack.setItemMeta(meta)) throw new IllegalStateException("Could not set candy item metadata");
        // Paper's 26.3 saturation value is the absolute amount added; 20 fills
        // it to the post-eating food level (which is at most 20).
        stack.setData(DataComponentTypes.FOOD, FoodProperties.food()
                .nutrition(10).saturation(20.0f).canAlwaysEat(true).build());
        stack.setData(DataComponentTypes.CONSUMABLE, Consumable.consumable().consumeSeconds(4.0f).build());
        return stack;
    }
    public boolean isCandy(ItemStack stack) {
        if (stack == null || stack.getType() != Material.PAPER) return false;
        ItemMeta meta = stack.getItemMeta();
        return meta != null && Byte.valueOf((byte) 1).equals(meta.getPersistentDataContainer().get(itemKey, PersistentDataType.BYTE));
    }
    public int pending(UUID id) { return store.pendingCandyCanes(id); }

    /** Called on the player's owning region. No item is dropped when full. */
    public void deliver(Player player) {
        UUID id = player.getUniqueId();
        while (store.pendingCandyCanes(id) > 0) {
            ItemStack[] slots = player.getInventory().getStorageContents();
            int empty = -1;
            for (int i = 0; i < slots.length; i++) {
                if (slots[i] == null || slots[i].getType().isAir() || slots[i].getAmount() <= 0) { empty = i; break; }
            }
            if (empty < 0) { messages.send(player, "advent.candy-pending"); return; }
            ItemStack item;
            try { item = create(); }
            catch (RuntimeException ex) { logger.log(Level.SEVERE, "Could not create candy reward for " + id, ex); messages.send(player, "advent.unavailable"); return; }
            try {
                if (!store.takePendingCandyCane(id)) return;
            } catch (RuntimeException ex) {
                logger.log(Level.SEVERE, "Could not reserve candy reward for " + id, ex);
                messages.send(player, "advent.unavailable"); return;
            }
            try { player.getInventory().setItem(empty, item); }
            catch (RuntimeException ex) {
                // A database transaction cannot include Minecraft's player inventory file.
                logger.log(Level.SEVERE, "Candy reward reserved but inventory delivery failed for " + id + "; manual replacement may be needed", ex);
                messages.send(player, "advent.candy-delivery-failed"); return;
            }
            messages.send(player, "advent.candy-given");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (!isCandy(event.getItem())) return;
        Player player = event.getPlayer(); UUID id = player.getUniqueId();
        Boost next = new Boost(player, UUID.randomUUID());
        synchronized (lifecycleLock) {
            if (stopped) return;
            // Do not apply a modifier without an accepted scheduled cleanup.
            if (!PlatformScheduler.tryRunForPlayerLater(player, () -> expire(id, next), DURATION_TICKS)) {
                logger.warning("Could not schedule candy sprint expiration for " + id);
                return;
            }
            boosts.put(id, next);
            syncModifier(player, player.isSprinting());
        }
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSprint(PlayerToggleSprintEvent event) {
        Player player = event.getPlayer();
        synchronized (lifecycleLock) {
            syncModifier(player, !stopped && boosts.containsKey(player.getUniqueId()) && event.isSprinting());
        }
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        synchronized (lifecycleLock) { boosts.remove(player.getUniqueId()); syncModifier(player, false); }
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        // Transient modifiers normally do not survive logout; also repair a hot-reload orphan.
        Player player = event.getPlayer();
        synchronized (lifecycleLock) { boosts.remove(player.getUniqueId()); syncModifier(player, false); }
    }
    private void expire(UUID id, Boost expected) {
        synchronized (lifecycleLock) {
            if (boosts.remove(id, expected)) syncModifier(expected.player(), false);
        }
    }
    private static void syncModifier(Player player, boolean shouldApply) {
        AttributeInstance speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed == null) return;
        boolean found = false;
        for (AttributeModifier modifier : speed.getModifiers()) {
            if (!SPEED_KEY.equals(modifier.getKey())) continue;
            if (shouldApply) found = true; else speed.removeModifier(modifier);
        }
        if (shouldApply && !found) speed.addTransientModifier(new AttributeModifier(
                SPEED_KEY, SPRINT_BONUS, AttributeModifier.Operation.MULTIPLY_SCALAR_1));
    }
    /** Called by Veltryx's movement check to account for the server-granted speed. */
    public static boolean sprintBoostApplied(Player player) {
        AttributeInstance speed = player.getAttribute(Attribute.MOVEMENT_SPEED);
        if (speed == null) return false;
        for (AttributeModifier modifier : speed.getModifiers()) if (SPEED_KEY.equals(modifier.getKey())) return true;
        return false;
    }
    /** Remove leftovers for players already online after a plugin hot reload. */
    public void start() {
        for (Player player : Bukkit.getOnlinePlayers()) PlatformScheduler.tryRunForPlayer(player, () -> {
            synchronized (lifecycleLock) {
                if (!boosts.containsKey(player.getUniqueId())) syncModifier(player, false);
            }
        });
    }
    /** Paper can clean up inline. Folia requires entity scheduling, which may fail during hot-disable. */
    public void stop() {
        List<Boost> active;
        synchronized (lifecycleLock) {
            stopped = true;
            active = List.copyOf(boosts.values()); boosts.clear();
        }
        for (Boost boost : active) {
            Player player = boost.player();
            if (!PlatformScheduler.isFolia()) syncModifier(player, false);
            else if (!PlatformScheduler.tryRunForPlayer(player, () -> syncModifier(player, false)))
                logger.warning("Could not remove candy sprint modifier during Folia disable; reconnect the player or restart the server.");
        }
    }
}
