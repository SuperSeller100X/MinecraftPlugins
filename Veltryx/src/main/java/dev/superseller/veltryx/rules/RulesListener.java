package dev.superseller.veltryx.rules;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import java.util.Locale;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRiptideEvent;
import org.bukkit.event.player.PlayerShearEntityEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;

/**
 * Keeps unagreed players from ordinary gameplay without changing permissions,
 * inventory, game mode, moderation state or persistent player attributes.
 * Cancellation runs early so Veltryx's anti-cheat and menus can respect it.
 */
public final class RulesListener implements Listener {
    private final RulesService rules;
    private final Predicate<PlayerTeleportEvent> firstJoinTeleport;

    public RulesListener(RulesService rules) { this(rules, event -> false); }
    public RulesListener(RulesService rules, Predicate<PlayerTeleportEvent> firstJoinTeleport) {
        this.rules = rules;
        this.firstJoinTeleport = firstJoinTeleport;
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) { rules.prepareJoin(event.getPlayer()); }
    // A book sent during the downloading-terrain screen may not be visible.
    // Paper fires this after the client reports world load, or after its 60-tick timeout.
    @EventHandler public void onClientLoaded(PlayerClientLoadedWorldEvent event) { rules.promptWhenReady(event.getPlayer()); }
    @EventHandler public void onQuit(PlayerQuitEvent event) { rules.forget(event.getPlayer()); }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onMove(PlayerMoveEvent event) {
        Player player = event.getPlayer();
        if (!rules.needsAgreement(player)) return;
        // Cancel rotation-only events too: the anti-cheat must not mistake a
        // player frozen in midair for hovering while they read the book.
        event.setCancelled(true);
        Location from = event.getFrom(), to = event.getTo();
        if (from != null && to != null && (from.getWorld() != to.getWorld()
                || from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ())) {
            rules.remind(player);
        }
    }

    // Teleports have their own handler list, separate from PlayerMoveEvent.
    @EventHandler(priority = EventPriority.LOWEST)
    public void onTeleport(PlayerTeleportEvent event) {
        // Do not clear another plugin's cancellation; only exempt Veltryx's
        // single, verified first-join destination from this gate.
        if (rules.needsAgreement(event.getPlayer()) && !firstJoinTeleport.test(event)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (!rules.needsAgreement(player) || isRulesCommand(event.getMessage())) return;
        event.setCancelled(true);
        rules.remind(player);
    }

    static boolean isRulesCommand(String message) {
        if (message == null || !message.startsWith("/")) return false;
        String command = message.substring(1).split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        return command.equals("rules") || command.equals("veltryx:rules");
    }

    @SuppressWarnings("deprecation")
    @EventHandler(priority = EventPriority.LOWEST)
    public void onLegacyChat(AsyncPlayerChatEvent event) {
        if (rules.needsAgreement(event.getPlayer())) {
            event.setCancelled(true);
            rules.remind(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent event) {
        if (rules.needsAgreement(event.getPlayer())) {
            event.setCancelled(true);
            rules.remind(event.getPlayer());
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteract(PlayerInteractEvent event) {
        if (rules.needsAgreement(event.getPlayer())) { event.setCancelled(true); rules.remind(event.getPlayer()); }
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        if (rules.needsAgreement(event.getPlayer())) { event.setCancelled(true); rules.remind(event.getPlayer()); }
    }
    // Armor-stand manipulation has its own handler list.
    @EventHandler(priority = EventPriority.LOWEST)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        if (rules.needsAgreement(event.getPlayer())) { event.setCancelled(true); rules.remind(event.getPlayer()); }
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent event) {
        if (rules.needsAgreement(event.getPlayer())) { event.setCancelled(true); rules.remind(event.getPlayer()); }
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent event) {
        if (rules.needsAgreement(event.getPlayer())) { event.setCancelled(true); rules.remind(event.getPlayer()); }
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player && rules.needsAgreement(player)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && rules.needsAgreement(player)) {
            event.setCancelled(true);
            rules.remind(player);
        }
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && rules.needsAgreement(player)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(PlayerDropItemEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onHeld(PlayerItemHeldEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onConsume(PlayerItemConsumeEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onBookEdit(PlayerEditBookEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onSignChange(SignChangeEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onUncheckedSign(UncheckedSignChangeEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onFish(PlayerFishEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onShear(PlayerShearEntityEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onBucketFill(PlayerBucketFillEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onBed(PlayerBedEnterEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onRiptide(PlayerRiptideEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (event.getEntered() instanceof Player player && rules.needsAgreement(player)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onProjectile(ProjectileLaunchEvent event) {
        if (event.getEntity().getShooter() instanceof Player player && rules.needsAgreement(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDamage(EntityDamageEvent event) {
        // Protect players while they are reading, and prevent them attacking
        // any entity, including with projectiles launched before the gate.
        if (event.getEntity() instanceof Player victim && rules.needsAgreement(victim)) {
            event.setCancelled(true);
        }
        if (event instanceof EntityDamageByEntityEvent hit) {
            Player attacker = hit.getDamager() instanceof Player player ? player
                    : hit.getDamager() instanceof Projectile projectile && projectile.getShooter() instanceof Player player
                            ? player : null;
            if (attacker != null && rules.needsAgreement(attacker)) event.setCancelled(true);
        }
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player && rules.needsAgreement(player)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickupExperience(PlayerPickupExperienceEvent event) {
        if (rules.needsAgreement(event.getPlayer())) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onFood(FoodLevelChangeEvent event) {
        if (event.getEntity() instanceof Player player && rules.needsAgreement(player)) event.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST)
    public void onExhaustion(EntityExhaustionEvent event) {
        if (event.getEntity() instanceof Player player && rules.needsAgreement(player)) event.setCancelled(true);
    }
}
