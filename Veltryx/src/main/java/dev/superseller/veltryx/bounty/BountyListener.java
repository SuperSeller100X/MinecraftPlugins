package dev.superseller.veltryx.bounty;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.Money;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.math.BigInteger;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

public final class BountyListener implements Listener {
    private final BountyService service;
    private final Messages messages;
    public BountyListener(BountyService service, Messages messages) { this.service = service; this.messages = messages; }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDeath(PlayerDeathEvent event) {
        if (event.isCancelled() || !(event.getDamageSource().getCausingEntity() instanceof Player killer)) return;
        Player victim = event.getEntity();
        if (killer.getUniqueId().equals(victim.getUniqueId())) return;
        try {
            BigInteger reward = service.claim(victim.getUniqueId(), killer.getUniqueId(), killer.getName());
            if (reward.signum() <= 0) return;
            String amount = Money.formatNumber(reward), victimName = victim.getName(), killerName = killer.getName();
            messages.send(victim, "bounty.claimed-victim", Map.of("killer", killerName, "amount", amount));
            PlatformScheduler.runForPlayer(killer, () -> messages.send(killer, "bounty.claimed-killer",
                    Map.of("player", victimName, "amount", amount)));
        } catch (RuntimeException ex) {
            Logger.getLogger(BountyListener.class.getName()).log(Level.SEVERE,
                    "Bounty payout failed for " + victim.getUniqueId() + "; bounty remains for administrator review", ex);
        }
    }
}
