package dev.superseller.veltryx.bounty;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.Money;
import dev.superseller.veltryx.util.Players;
import java.math.BigInteger;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class BountyCommand implements CommandExecutor, TabCompleter {
    private final BountyService service;
    private final BountyGui gui;
    private final Messages messages;
    public BountyCommand(BountyService service, BountyGui gui, Messages messages) {
        this.service = service; this.gui = gui; this.messages = messages;
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("veltryx.bounty")) { messages.send(sender, "general.no-permission"); return true; }
        if (args.length == 0) {
            if (sender instanceof Player player) gui.open(player, 0);
            else messages.send(sender, "general.players-only");
            return true;
        }
        OfflinePlayer target = Players.offline(args[0]);
        if (target == null) { messages.send(sender, "general.player-not-found", Map.of("input", args[0])); return true; }
        String name = Players.name(target, args[0]);
        if (args.length == 1) {
            var bounty = service.get(target.getUniqueId());
            messages.send(sender, "bounty.view", Map.of("player", name,
                    "amount", Money.formatNumber(bounty == null ? BigInteger.ZERO : bounty.amount())));
            return true;
        }
        if (args.length != 3 || !args[1].equalsIgnoreCase("add")) { messages.send(sender, "bounty.usage"); return true; }
        if (!(sender instanceof Player player)) { messages.send(sender, "general.players-only"); return true; }
        BigInteger amount = Money.parseExact(args[2]);
        if (amount == null || amount.signum() <= 0) {
            messages.send(sender, "general.invalid-amount", Map.of("input", args[2])); return true;
        }
        boolean added;
        try { added = service.add(player.getUniqueId(), player.getName(), target.getUniqueId(), name, amount); }
        catch (RuntimeException ex) {
            java.util.logging.Logger.getLogger(BountyCommand.class.getName()).log(java.util.logging.Level.SEVERE,
                    "Could not save bounty contribution", ex);
            messages.send(sender, "bounty.storage-error"); return true;
        }
        if (!added) messages.send(sender, "economy.not-enough", Map.of("amount", "$" + Money.formatNumber(amount)));
        else messages.send(sender, "bounty.added", Map.of("player", name, "amount", Money.formatNumber(amount)));
        return true;
    }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("veltryx.bounty")) return List.of();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream().map(Player::getName)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(prefix)).sorted(String.CASE_INSENSITIVE_ORDER).toList();
        }
        if (args.length == 2 && "add".startsWith(args[1].toLowerCase(Locale.ROOT))) return List.of("add");
        return List.of();
    }
}
