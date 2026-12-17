package dev.superseller.veltryx.backup;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.util.List;
import java.util.Map;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** Creates a server ZIP only when invoked by an operator or the console. */
public final class BackupCommand implements CommandExecutor, TabCompleter {
    private final BackupService backups;
    private final VeltryxConfig config;
    private final Messages messages;

    public BackupCommand(BackupService backups, VeltryxConfig config, Messages messages) {
        this.backups = backups;
        this.config = config;
        this.messages = messages;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        // A permission grant or a cosmetic rank must never substitute for OP.
        // Do not allow command blocks or other non-console synthetic senders.
        if (!sender.isOp() || !(sender instanceof Player || sender instanceof ConsoleCommandSender
                || sender instanceof RemoteConsoleCommandSender)) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (args.length != 0) {
            messages.send(sender, "backup.usage");
            return true;
        }
        BackupService.Start start = backups.start(config.backupFolder(), config.backupMinFreeBytes(),
                (result, failure) -> reportLater(sender, result, failure));
        switch (start) {
            case STARTED -> messages.send(sender, "backup.started");
            case BUSY -> messages.send(sender, "backup.busy");
            case CLOSED -> messages.send(sender, "backup.unavailable");
        }
        return true;
    }

    private void reportLater(CommandSender sender, BackupService.Result result, Throwable failure) {
        // An RCON response is scoped to the original request; a delayed message
        // can be lost or attributed to another request. The service logs the result.
        if (sender instanceof RemoteConsoleCommandSender) return;
        Runnable reply = () -> {
            // An operator can be de-opped while a long backup is running.
            if (!sender.isOp()) return;
            if (failure != null || result == null) {
                messages.send(sender, failure instanceof BackupService.LowSpaceException ? "backup.low-space" : "backup.failed");
                return;
            }
            messages.send(sender, "backup.complete", Map.of("path", result.archive().toString(),
                    "files", Long.toString(result.files())));
            if (result.previous() != null) {
                messages.send(sender, "backup.previous", Map.of("path", result.previous().toString()));
            }
            if (result.changedFiles() > 0) {
                messages.send(sender, "backup.changed", Map.of("count", Long.toString(result.changedFiles())));
            }
        };
        // Player feedback must run on the player's own region on Folia. The
        // service logs the result even if the player leaves or scheduling fails.
        if (sender instanceof Player player) {
            PlatformScheduler.tryRunForPlayerCancellableFromAsync(player, reply, () -> { });
        } else {
            PlatformScheduler.tryRunGlobalCancellable(reply);
        }
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return List.of();
    }
}
