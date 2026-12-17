package dev.superseller.veltryx.rules;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rules.RulesBook.Language;
import java.util.List;
import java.util.Locale;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** /rules opens the book; its language and explicit agreement actions are also commands. */
public final class RulesCommand implements CommandExecutor, TabCompleter {
    private final RulesService rules;
    private final Messages messages;

    public RulesCommand(RulesService rules, Messages messages) {
        this.rules = rules;
        this.messages = messages;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.players-only");
            return true;
        }
        if (args.length == 0) {
            rules.open(player, null);
        } else if (args.length == 1 && args[0].equalsIgnoreCase("de")) {
            rules.open(player, Language.DE);
        } else if (args.length == 1 && args[0].equalsIgnoreCase("en")) {
            rules.open(player, Language.EN);
        } else if (args.length == 1 && args[0].equalsIgnoreCase("agree")) {
            rules.agree(player);
        } else {
            messages.send(player, "rules.usage");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!(sender instanceof Player) || args.length != 1) return List.of();
        String prefix = args[0].toLowerCase(Locale.ROOT);
        return List.of("de", "en", "agree").stream().filter(option -> option.startsWith(prefix)).toList();
    }
}
