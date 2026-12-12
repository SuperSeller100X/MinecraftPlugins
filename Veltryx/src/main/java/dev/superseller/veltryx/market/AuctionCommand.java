package dev.superseller.veltryx.market;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.Money;
import dev.superseller.veltryx.util.VirtualSignPrompt;
import java.math.BigInteger;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

public final class AuctionCommand implements CommandExecutor, TabCompleter {
    private final AuctionGui gui; private final AhService service; private final Messages messages; private final VirtualSignPrompt sign;
    public AuctionCommand(AuctionGui gui, AhService service, Messages messages, VirtualSignPrompt sign) {
        this.gui = gui; this.service = service; this.messages = messages; this.sign = sign;
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { messages.send(sender, "general.players-only"); return true; }
        if (!player.hasPermission("veltryx.ah")) { messages.send(player, "general.no-permission"); return true; }
        sign.cancelAll(player);
        if (args.length == 0) { gui.open(player, false, 0); return true; }
        if (args[0].equalsIgnoreCase("mine") && args.length == 1) { gui.open(player, true, 0); return true; }
        if (args[0].equalsIgnoreCase("sell") && args.length == 2) {
            BigInteger amount = Money.parseExact(args[1]);
            if (amount == null || amount.signum() <= 0) messages.send(player, "general.invalid-amount", Map.of("input", args[1]));
            else { AhService.Result result = service.listHeldItem(player, amount); messages.send(player, result.templateKey(), result.values()); }
            return true;
        }
        messages.send(player, "ah.usage-sell"); return true;
    }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1 || !sender.hasPermission("veltryx.ah")) return List.of();
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return List.of("mine", "sell").stream().filter(s -> s.startsWith(prefix)).toList();
    }
}
