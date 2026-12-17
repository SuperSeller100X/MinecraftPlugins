package dev.superseller.veltryx.countdown;

import dev.superseller.veltryx.config.Messages;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

/** Operator-only, server-wide countdown bossbars. */
public final class CountdownCommand implements CommandExecutor, TabCompleter {
    private final CountdownService countdowns;
    private final Messages messages;

    public CountdownCommand(CountdownService countdowns, Messages messages) {
        this.countdowns = countdowns;
        this.messages = messages;
    }

    private static boolean allowed(CommandSender sender) {
        // A granted permission alone must not bypass the requested OP requirement.
        return sender.isOp() && sender.hasPermission("veltryx.admin.countdown");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!allowed(sender)) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            usage(sender, label);
            return true;
        }
        if (args[0].equalsIgnoreCase("list")) {
            if (args.length != 1) usage(sender, label);
            else list(sender);
            return true;
        }
        if (args[0].equalsIgnoreCase("stop")) {
            stop(sender, label, args);
            return true;
        }

        int index = args[0].equalsIgnoreCase("create") || args[0].equalsIgnoreCase("start") ? 1 : 0;
        if (index >= args.length) { usage(sender, label); return true; }
        String duration = args[index++];
        // Both "5m" and the natural "5 minutes" form are accepted.
        if (duration.matches("[0-9]+") && index < args.length && CountdownDuration.isUnit(args[index])) {
            duration += args[index++];
        }
        long seconds = CountdownDuration.parseSeconds(duration);
        if (seconds == CountdownDuration.INVALID) {
            messages.send(sender, "countdown.invalid-duration");
            return true;
        }

        BossBar.Color color = BossBar.Color.PURPLE;
        if (index < args.length && args[index].equals("--")) {
            index++;
        } else if (index < args.length && args[index].startsWith("--")
                && !args[index].equalsIgnoreCase("--command")) {
            String option = args[index++].substring(2).toLowerCase(Locale.ROOT);
            if (option.startsWith("color=")) option = option.substring("color=".length());
            try { color = BossBar.Color.valueOf(option.toUpperCase(Locale.ROOT)); }
            catch (IllegalArgumentException ex) {
                messages.send(sender, "countdown.invalid-color");
                return true;
            }
        }
        int commandIndex = -1;
        boolean marker = false;
        for (int i = index; i < args.length; i++) {
            if (args[i].equalsIgnoreCase("--command")) { commandIndex = i; marker = true; break; }
            if (args[i].startsWith("/")) { commandIndex = i; break; }
        }
        String finishCommand = null;
        if (commandIndex >= 0) {
            int first = commandIndex + (marker ? 1 : 0);
            finishCommand = String.join(" ", Arrays.copyOfRange(args, first, args.length)).trim();
            String raw = finishCommand.startsWith("/") ? finishCommand.substring(1).trim() : finishCommand;
            if (raw.isEmpty() || raw.startsWith("/") || finishCommand.length() > 512
                    || finishCommand.codePoints().anyMatch(Character::isISOControl)) {
                messages.send(sender, "countdown.invalid-command");
                return true;
            }
        }
        int titleEnd = commandIndex < 0 ? args.length : commandIndex;
        String title = String.join(" ", Arrays.copyOfRange(args, index, titleEnd)).trim();
        if (title.isEmpty()) title = "Countdown";
        if (title.length() > CountdownService.MAX_TITLE_LENGTH || title.codePoints().anyMatch(Character::isISOControl)) {
            messages.send(sender, "countdown.invalid-title", Map.of("limit", Integer.toString(CountdownService.MAX_TITLE_LENGTH)));
            return true;
        }
        long id = countdowns.create(seconds, title, color, finishCommand);
        if (id == CountdownService.FULL) {
            messages.send(sender, "countdown.full", Map.of("limit", Integer.toString(CountdownService.MAX_ACTIVE)));
        } else if (id == CountdownService.UNAVAILABLE) {
            messages.send(sender, "countdown.unavailable");
        } else {
            messages.send(sender, "countdown.started", Map.of("id", Long.toString(id), "title", title,
                    "time", CountdownService.formatTime(seconds), "color", color.name().toLowerCase(Locale.ROOT)));
        }
        return true;
    }

    private void usage(CommandSender sender, String label) {
        messages.send(sender, "countdown.usage-command", Map.of("command", "/" + label));
    }

    private void list(CommandSender sender) {
        List<CountdownService.Snapshot> active = countdowns.list();
        if (active.isEmpty()) { messages.send(sender, "countdown.none"); return; }
        messages.send(sender, "countdown.list-header", Map.of("count", Integer.toString(active.size())));
        for (CountdownService.Snapshot item : active) {
            messages.send(sender, "countdown.list-entry", Map.of("id", Long.toString(item.id()),
                    "title", item.title(), "time", CountdownService.formatTime(item.remainingSeconds()),
                    "color", item.color().name().toLowerCase(Locale.ROOT)));
        }
    }

    private void stop(CommandSender sender, String label, String[] args) {
        if (args.length > 2) { usage(sender, label); return; }
        if (args.length == 1 || args[1].equalsIgnoreCase("all")) {
            int count = countdowns.stopAll();
            if (count == 0) messages.send(sender, "countdown.none");
            else messages.send(sender, "countdown.stopped-all", Map.of("count", Integer.toString(count)));
            return;
        }
        long id;
        try { id = Long.parseLong(args[1]); }
        catch (NumberFormatException ex) { messages.send(sender, "countdown.not-found", Map.of("id", args[1])); return; }
        if (id <= 0 || !countdowns.stop(id)) messages.send(sender, "countdown.not-found", Map.of("id", args[1]));
        else messages.send(sender, "countdown.stopped", Map.of("id", Long.toString(id)));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!allowed(sender) || args.length == 0) return List.of();
        if (args.length > 1 && (args[0].equalsIgnoreCase("list") || args[0].equalsIgnoreCase("help")
                || (args[0].equalsIgnoreCase("stop") && args.length > 2))) return List.of();
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.addAll(List.of("30s", "5m", "1h", "1h30m", "create", "start", "list", "stop", "help"));
        } else if (args[0].equalsIgnoreCase("stop") && args.length == 2) {
            options.add("all");
            for (CountdownService.Snapshot snapshot : countdowns.list()) options.add(Long.toString(snapshot.id()));
        } else {
            int durationIndex = args[0].equalsIgnoreCase("create") || args[0].equalsIgnoreCase("start") ? 1 : 0;
            if (durationIndex == 1 && args.length == 2) options.addAll(List.of("30s", "5m", "1h", "1h30m"));
            else if (args.length == durationIndex + 2) {
                if (args[durationIndex].matches("[0-9]+")) options.addAll(List.of("seconds", "minutes", "hours"));
                for (BossBar.Color color : BossBar.Color.values()) options.add("--" + color.name().toLowerCase(Locale.ROOT));
            } else if (args.length == durationIndex + 3 && args[durationIndex].matches("[0-9]+")
                    && CountdownDuration.isUnit(args[durationIndex + 1])) {
                for (BossBar.Color color : BossBar.Color.values()) options.add("--" + color.name().toLowerCase(Locale.ROOT));
            }
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(option -> !option.toLowerCase(Locale.ROOT).startsWith(prefix));
        return options;
    }
}
