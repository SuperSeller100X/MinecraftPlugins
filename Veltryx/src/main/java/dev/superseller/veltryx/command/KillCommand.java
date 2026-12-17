package dev.superseller.veltryx.command;

import dev.superseller.veltryx.config.Messages;
import java.util.List;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** Public, self-only alternative to the operator-only vanilla kill command. */
public final class KillCommand implements CommandExecutor, TabCompleter {
    private final Messages messages;

    public KillCommand(Messages messages) { this.messages = messages; }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            messages.send(sender, "general.players-only");
        } else if (args.length != 0) {
            messages.send(player, "kill.usage");
        } else {
            // Unlike damage(), this also works in creative and with absorption,
            // and follows Paper's normal player-death and drop handling.
            player.setHealth(0.0);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return List.of(); // Never suggest targets or fall through to player-name completion.
    }
}
