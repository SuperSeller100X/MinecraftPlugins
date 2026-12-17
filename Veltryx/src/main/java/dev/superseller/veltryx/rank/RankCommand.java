package dev.superseller.veltryx.rank;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.util.Players;
import dev.superseller.veltryx.util.TimeUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** /rank and operator-only rank assignment/removal. */
public final class RankCommand implements CommandExecutor, TabCompleter {
    private final RankStore ranks;
    private final Messages messages;
    private final Consumer<UUID> onChange;

    public RankCommand(RankStore ranks, Messages messages) { this(ranks, messages, id -> { }); }
    public RankCommand(RankStore ranks, Messages messages, Consumer<UUID> onChange) {
        this.ranks = ranks; this.messages = messages; this.onChange = onChange;
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player player)) { messages.send(sender, "general.players-only"); return true; }
            List<RankStore.View> views = ranks.views(player.getUniqueId());
            if (views == null) messages.send(sender, "rank.unavailable");
            else messages.send(sender, "rank.self-multiple", Map.of("ranks", views.stream().map(view ->
                    view.rank().displayName() + (view.remainingSeconds() == RankStore.PERMANENT ? ""
                            : " (expires in " + TimeUtil.format(view.remainingSeconds()) + ")"))
                    .collect(Collectors.joining(", "))));
            return true;
        }
        boolean set = args[0].equalsIgnoreCase("set"), remove = args[0].equalsIgnoreCase("remove");
        if (!set && !remove) { usage(sender, label); return true; }
        // A rank label or a granted permission must never substitute for OP.
        if (!sender.isOp()) { messages.send(sender, "general.no-permission"); return true; }
        if ((set && args.length != 3 && args.length != 4) || (remove && args.length != 3)) {
            usage(sender, label); return true;
        }
        Rank rank = ranks.findRank(args[2]);
        // Removal accepts a formerly configured ID, so an orphaned assignment
        // can be cleared even if its definition was removed from ranks.yml.
        if (rank == null && (!remove || !Rank.validId(args[2]))) {
            messages.send(sender, "rank.invalid-rank-list", Map.of("ranks", ranks.definitions().stream()
                    .map(r -> r.displayName().equalsIgnoreCase(r.name()) ? r.displayName() : r.name().toLowerCase(Locale.ROOT))
                    .collect(Collectors.joining(", "))));
            return true;
        }
        long duration = set && args.length == 4 ? duration(args[3]) : RankStore.PERMANENT;
        if (duration == TimeUtil.INVALID) { messages.send(sender, "rank.invalid-duration"); return true; }
        OfflinePlayer target = Players.offline(args[1]);
        if (target == null) { messages.send(sender, "general.player-not-found", Map.of("input", args[1])); return true; }
        String rankName = rank == null ? args[2] : rank.displayName();
        RankStore.Result result = set ? ranks.set(target.getUniqueId(), rank, duration)
                : ranks.remove(target.getUniqueId(), args[2]);
        if (result == RankStore.Result.SAVED) onChange.accept(target.getUniqueId());
        String playerName = Players.name(target, args[1]);
        switch (result) {
            case INVALID_DURATION -> messages.send(sender, "rank.invalid-duration");
            case UNAVAILABLE -> messages.send(sender, "rank.unavailable");
            case FULL -> messages.send(sender, "rank.full", Map.of("player", playerName));
            case NOT_ASSIGNED -> messages.send(sender, "rank.not-assigned", Map.of("player", playerName, "rank", rankName));
            case SAVED -> {
                if (remove) messages.send(sender, "rank.removed", Map.of("player", playerName, "rank", rankName));
                else if (rank.name().equals("PLAYER")) messages.send(sender, "rank.cleared", Map.of("player", playerName));
                else if (duration == RankStore.PERMANENT) messages.send(sender, "rank.added", Map.of("player", playerName, "rank", rankName));
                else messages.send(sender, "rank.added-temporary", Map.of("player", playerName, "rank", rankName, "time", TimeUtil.format(duration)));
            }
        }
        return true;
    }

    private static long duration(String input) {
        long seconds = TimeUtil.parseSeconds(input);
        if (seconds == Long.MAX_VALUE && !List.of("perm", "permanent", "forever", "perma")
                .contains(input.trim().toLowerCase(Locale.ROOT))) return TimeUtil.INVALID;
        return seconds;
    }
    private void usage(CommandSender sender, String label) { messages.send(sender, "rank.multi-usage", Map.of("command", "/" + label)); }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.isOp() || args.length == 0) return List.of();
        List<String> options = new ArrayList<>();
        if (args.length == 1) options.addAll(List.of("set", "remove"));
        else if (args[0].equalsIgnoreCase("set") || args[0].equalsIgnoreCase("remove")) {
            if (args.length == 2) for (Player player : Bukkit.getOnlinePlayers()) options.add(player.getName());
            else if (args.length == 3) for (Rank rank : ranks.definitions()) options.add(rank.displayName().equalsIgnoreCase(rank.name())
                    ? rank.displayName() : rank.name().toLowerCase(Locale.ROOT));
            else if (args.length == 4 && args[0].equalsIgnoreCase("set")) options.addAll(List.of("30s", "30m", "1h", "1d", "7d", "perm"));
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(option -> !option.toLowerCase(Locale.ROOT).startsWith(prefix));
        return options;
    }
}
