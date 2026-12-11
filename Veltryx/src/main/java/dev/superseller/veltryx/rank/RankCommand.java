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
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** /rank and operator-only /rank set &lt;player&gt; &lt;rank&gt; [time]. */
public final class RankCommand implements CommandExecutor, TabCompleter {
    private final RankStore ranks;
    private final Messages messages;
    private final Consumer<UUID> onChange;

    public RankCommand(RankStore ranks, Messages messages) {
        this(ranks, messages, id -> { });
    }

    public RankCommand(RankStore ranks, Messages messages, Consumer<UUID> onChange) {
        this.ranks = ranks;
        this.messages = messages;
        this.onChange = onChange;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            if (!(sender instanceof Player player)) {
                messages.send(sender, "general.players-only");
                return true;
            }
            RankStore.View view = ranks.view(player.getUniqueId());
            if (view == null) messages.send(sender, "rank.unavailable");
            else if (view.remainingSeconds() == RankStore.PERMANENT) {
                messages.send(sender, "rank.self", Map.of("rank", view.rank().displayName()));
            } else {
                messages.send(sender, "rank.self-temporary", Map.of("rank", view.rank().displayName(),
                        "time", TimeUtil.format(view.remainingSeconds())));
            }
            return true;
        }
        if (!args[0].equalsIgnoreCase("set")) {
            usage(sender, label);
            return true;
        }
        // A rank label or a granted permission must never substitute for OP.
        if (!sender.isOp()) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (args.length != 3 && args.length != 4) {
            usage(sender, label);
            return true;
        }
        Rank rank = ranks.findRank(args[2]);
        if (rank == null) {
            messages.send(sender, "rank.invalid-rank-list", Map.of("ranks",
                    ranks.definitions().stream().map(r -> r.displayName().equalsIgnoreCase(r.name())
                            ? r.displayName() : r.name().toLowerCase(Locale.ROOT))
                            .collect(java.util.stream.Collectors.joining(", "))));
            return true;
        }
        long duration = args.length == 4 ? duration(args[3]) : RankStore.PERMANENT;
        if (duration == TimeUtil.INVALID) {
            messages.send(sender, "rank.invalid-duration");
            return true;
        }
        OfflinePlayer target = Players.offline(args[1]);
        if (target == null) {
            messages.send(sender, "general.player-not-found", Map.of("input", args[1]));
            return true;
        }
        RankStore.Result result = ranks.set(target.getUniqueId(), rank, duration);
        if (result == RankStore.Result.SAVED) onChange.accept(target.getUniqueId());
        if (result == RankStore.Result.INVALID_DURATION) {
            messages.send(sender, "rank.invalid-duration");
        } else if (result == RankStore.Result.UNAVAILABLE) {
            messages.send(sender, "rank.unavailable");
        } else if (duration == RankStore.PERMANENT || rank.name().equals("PLAYER")) {
            messages.send(sender, "rank.set-permanent", Map.of("player", Players.name(target, args[1]),
                    "rank", rank.displayName()));
        } else {
            messages.send(sender, "rank.set-temporary", Map.of("player", Players.name(target, args[1]),
                    "rank", rank.displayName(), "time", TimeUtil.format(duration)));
        }
        return true;
    }

    private static long duration(String input) {
        long seconds = TimeUtil.parseSeconds(input);
        if (seconds == Long.MAX_VALUE) {
            // A numeric overflow-sized input must not accidentally mean permanent.
            String value = input.trim().toLowerCase(Locale.ROOT);
            if (!List.of("perm", "permanent", "forever", "perma").contains(value)) return TimeUtil.INVALID;
        }
        return seconds;
    }

    private void usage(CommandSender sender, String label) {
        messages.send(sender, "rank.usage", Map.of("command", "/" + label));
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.isOp() || args.length == 0) return List.of();
        List<String> options = new ArrayList<>();
        if (args.length == 1) {
            options.add("set");
        } else if (args[0].equalsIgnoreCase("set")) {
            if (args.length == 2) {
                for (Player player : Bukkit.getOnlinePlayers()) options.add(player.getName());
            } else if (args.length == 3) {
                for (Rank rank : ranks.definitions()) {
                    options.add(rank.displayName().equalsIgnoreCase(rank.name())
                            ? rank.displayName() : rank.name().toLowerCase(Locale.ROOT));
                }
            } else if (args.length == 4) {
                options.addAll(List.of("30s", "30m", "1h", "1d", "7d", "perm"));
            }
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        options.removeIf(option -> !option.toLowerCase(Locale.ROOT).startsWith(prefix));
        return options;
    }
}
