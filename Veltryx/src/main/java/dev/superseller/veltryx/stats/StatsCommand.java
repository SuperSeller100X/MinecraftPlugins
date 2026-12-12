package dev.superseller.veltryx.stats;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.model.Profile;
import dev.superseller.veltryx.shards.ShardService;
import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.util.TimeUtil;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/** Displays the same Veltryx-tracked values as the stats sidebar. */
public final class StatsCommand implements CommandExecutor, TabCompleter {
    private final StatsService stats;
    private final EconomyService economy;
    private final ShardService shards;
    private final DataStore store;
    private final Messages messages;

    public StatsCommand(StatsService stats, EconomyService economy, ShardService shards,
                        DataStore store, Messages messages) {
        this.stats = stats;
        this.economy = economy;
        this.shards = shards;
        this.store = store;
        this.messages = messages;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!sender.hasPermission("veltryx.stats")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        if (args.length > 1 || (args.length == 0 && !(sender instanceof Player))) {
            messages.send(sender, "stats.usage", Map.of("command", "/" + label));
            return true;
        }
        Target target;
        if (args.length == 0) {
            Player player = (Player) sender;
            target = new Target(player.getUniqueId(), player.getName());
        } else {
            target = findTarget(sender, args[0]);
            if (target == null) {
                messages.send(sender, "general.player-not-found", Map.of("input", args[0]));
                return true;
            }
        }
        UUID id = target.id();
        messages.sendMultiline(sender, "stats.display", Map.of(
                "player", target.name(),
                "money", economy.format(economy.getBalanceExact(id)),
                "shards", number(shards.balance(id)),
                "playtime", TimeUtil.format(Math.max(0L, stats.playtimeMillis(id) / 1_000L)),
                "deaths", number(stats.deaths(id)),
                "kills", number(stats.kills(id))));
        return true;
    }

    /** Online players win over stale names. Offline lookup never contacts Mojang. */
    private Target findTarget(CommandSender sender, String name) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.getName().equalsIgnoreCase(name)) {
                return visible(sender, player) ? new Target(player.getUniqueId(), player.getName()) : null;
            }
        }
        Profile profile = store.findProfileByName(name);
        if (profile == null) return null;
        // A join may have raced the online-player snapshot. Do not bypass vanish.
        Player online = Bukkit.getPlayer(profile.uuid());
        if (online != null && !visible(sender, online)) return null;
        return new Target(profile.uuid(), online == null ? profile.name() : online.getName());
    }

    private static boolean visible(CommandSender sender, Player target) {
        return !(sender instanceof Player viewer) || viewer.getUniqueId().equals(target.getUniqueId())
                || viewer.canSee((Entity) target);
    }

    private static String number(long value) {
        return String.format(Locale.ROOT, "%,d", value);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1 || !sender.hasPermission("veltryx.stats")) return List.of();
        String prefix = args[0].toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (visible(sender, player) && player.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                names.add(player.getName());
            }
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    private record Target(UUID id, String name) { }
}
