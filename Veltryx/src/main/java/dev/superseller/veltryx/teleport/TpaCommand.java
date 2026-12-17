package dev.superseller.veltryx.teleport;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.util.List;
import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * {@code /tpa}, {@code /tpahere}, {@code /tp} and {@code /tphere}.
 *
 * <ul>
 *   <li>{@code /tpa <player>} — ask to teleport to them (per-counterpart
 *       send cooldown, default 10s)</li>
 *   <li>{@code /tpahere <player>} — ask them to teleport to you (same
 *       cooldown; several different players can be asked at once)</li>
 *   <li>{@code /tp} — accept the request aimed at you (also {@code /tphere}
 *       with no argument), or {@code /tpaccept}</li>
 *   <li>{@code /tphere <player>} — another spelling of the consent-based request</li>
 *   <li>{@code /tp <player>} — instant staff teleport ({@code veltryx.tp})</li>
 * </ul>
 */
public final class TpaCommand implements CommandExecutor, TabCompleter {

    private final TpaService service;
    private final Messages messages;
    private final VeltryxConfig config;

    public TpaCommand(TpaService service, Messages messages, VeltryxConfig config) {
        this.service = service;
        this.messages = messages;
        this.config = config;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(messages.render("shop.players-only"));
            return true;
        }
        String name = command.getName();
        switch (name) {
            case "tpa" -> {
                return sendFlow(player, args, false);
            }
            case "tpahere" -> {
                return sendFlow(player, args, true);
            }
            case "tp" -> {
                if (args.length == 0) {
                    acceptFlow(player);
                    return true;
                }
                return staffFlow(player, args[0]);
            }
            case "tphere" -> {
                if (args.length == 0) { acceptFlow(player); return true; }
                return sendFlow(player, args, true);
            }
            case "tpaccept" -> {
                acceptFlow(player);
                return true;
            }
            default -> {
                return true;
            }
        }
    }

    private boolean sendFlow(Player player, String[] args, boolean here) {
        if (!player.hasPermission("veltryx.tpa")) {
            messages.send(player, "shop.no-permission");
            return true;
        }
        if (args.length == 0) {
            messages.send(player, here ? "tpa.usage-here" : "tpa.usage");
            return true;
        }
        Player target = Bukkit.getPlayerExact(args[0]);
        if (target == null) {
            messages.send(player, "tpa.not-found", Map.of("player", args[0]));
            return true;
        }
        if (target.equals(player)) {
            messages.send(player, "tpa.self");
            return true;
        }
        long now = System.currentTimeMillis();
        long cooldownMillis = config.tpaCooldownSeconds() * 1000L;
        long left = service.trySend(player.getUniqueId(), target.getUniqueId(), here, now, cooldownMillis);
        if (left > 0) {
            messages.send(player, "tpa.cooldown", Map.of(
                    "seconds", String.valueOf((left + 999) / 1000),
                    "player", target.getName()));
            return true;
        }
        messages.send(player, here ? "tpa.sent-here" : "tpa.sent", Map.of("player", target.getName()));
        String senderName = player.getName();
        PlatformScheduler.runForPlayer(target, () -> messages.send(target,
                here ? "tpa.received-here-request" : "tpa.received-request", Map.of(
                        "player", senderName, "seconds", String.valueOf(config.tpaTimeoutSeconds()))));
        return true;
    }

    private void acceptFlow(Player player) {
        if (!player.hasPermission("veltryx.tpa")) {
            messages.send(player, "shop.no-permission");
            return;
        }
        TpaService.Request request = service.takePending(player.getUniqueId());
        if (request == null) {
            messages.send(player, "tpa.none");
            return;
        }
        long now = System.currentTimeMillis();
        if (request.expired(now, config.tpaTimeoutSeconds() * 1000L)) {
            messages.send(player, "tpa.expired");
            return;
        }
        Player requester = Bukkit.getPlayer(request.from());
        if (requester == null) {
            messages.send(player, "tpa.not-found", Map.of("player", "?"));
            return;
        }
        // Snapshot the destination on its owning thread, then teleport on the
        // moving player's thread. This also works when the players are in
        // different Folia regions.
        Player moving = request.here() ? player : requester;
        Player destination = request.here() ? requester : player;
        PlatformScheduler.runForPlayer(destination, () -> {
            if (!destination.isOnline()) return;
            org.bukkit.Location location = destination.getLocation().clone();
            String destinationName = destination.getName();
            PlatformScheduler.runForPlayer(moving, () -> {
                if (!moving.isOnline()) return;
                String movingName = moving.getName();
                moving.teleportAsync(location).whenComplete((success, error) -> {
                    PlatformScheduler.runForPlayer(moving, () -> messages.send(moving,
                            error == null && Boolean.TRUE.equals(success) ? "tpa.you-teleported" : "tpa.teleport-failed",
                            Map.of("player", destinationName)));
                    if (error == null && Boolean.TRUE.equals(success)) {
                        PlatformScheduler.runForPlayer(destination, () -> messages.send(destination,
                                request.here() ? "tpa.accepted" : "tpa.completed", Map.of("player", movingName)));
                    }
                });
            });
        });
    }

    private boolean staffFlow(Player player, String arg) {
        if (!player.hasPermission("veltryx.tp")) {
            messages.send(player, "shop.no-permission");
            return true;
        }
        Player target = Bukkit.getPlayerExact(arg);
        if (target == null) {
            messages.send(player, "tpa.not-found", Map.of("player", arg));
            return true;
        }
        // The instant staff command still reads the destination on its owning
        // region, rather than accessing a different player's live location.
        PlatformScheduler.runForPlayer(target, () -> {
            org.bukkit.Location location = target.getLocation().clone();
            String targetName = target.getName();
            PlatformScheduler.runForPlayer(player, () -> player.teleportAsync(location).whenComplete((success, error) ->
                    PlatformScheduler.runForPlayer(player, () -> messages.send(player,
                            error == null && Boolean.TRUE.equals(success) ? "tpa.warped" : "tpa.teleport-failed",
                            Map.of("player", targetName)))));
        });
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length != 1) {
            return List.of();
        }
        String prefix = args[0].toLowerCase(java.util.Locale.ROOT);
        List<String> out = new java.util.ArrayList<>();
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.getName().toLowerCase(java.util.Locale.ROOT).startsWith(prefix)) {
                out.add(online.getName());
            }
        }
        return out;
    }
}
