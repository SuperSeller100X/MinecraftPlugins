package dev.superseller.veltryx.vote;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.countdown.CountdownDuration;
import dev.superseller.veltryx.countdown.CountdownService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** /vote create, list, cast and operator-only close. */
public final class VoteCommand implements CommandExecutor, TabCompleter {
    private final VoteService votes;
    private final Messages messages;
    public VoteCommand(VoteService votes, Messages messages) { this.votes = votes; this.messages = messages; }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] raw) {
        if (!sender.hasPermission("veltryx.vote")) { messages.send(sender, "general.no-permission"); return true; }
        List<String> args = tokenize(raw);
        if (args == null) { messages.send(sender, "vote.bad-quotes"); return true; }
        if (args.isEmpty() || args.get(0).equalsIgnoreCase("list")) {
            if (args.size() > 1) usage(sender); else list(sender);
            return true;
        }
        if (args.get(0).equalsIgnoreCase("create")) {
            if (!sender.isOp()) { messages.send(sender, "general.no-permission"); return true; }
            create(sender, args);
            return true;
        }
        if (args.get(0).equalsIgnoreCase("close")) {
            if (!sender.isOp()) { messages.send(sender, "general.no-permission"); return true; }
            if (args.size() != 2) { usage(sender); return true; }
            if (!votes.close(args.get(1))) messages.send(sender, "vote.not-found", Map.of("vote", args.get(1)));
            else messages.send(sender, "vote.closed", Map.of("vote", args.get(1)));
            return true;
        }
        if (args.size() == 1) {
            VoteService.Snapshot vote = votes.get(args.get(0));
            if (vote == null) messages.send(sender, "vote.not-found", Map.of("vote", args.get(0)));
            else describe(sender, vote);
            return true;
        }
        if (args.size() != 2) { usage(sender); return true; }
        if (!(sender instanceof Player player)) { messages.send(sender, "general.players-only"); return true; }
        VoteService.CastStatus status = votes.cast(player.getUniqueId(), args.get(0), args.get(1));
        switch (status) {
            case RECORDED -> messages.send(sender, "vote.recorded", Map.of("vote", args.get(0), "option", args.get(1)));
            case CHANGED -> messages.send(sender, "vote.changed", Map.of("vote", args.get(0), "option", args.get(1)));
            case ALREADY -> messages.send(sender, "vote.already");
            case NOT_FOUND -> messages.send(sender, "vote.not-found", Map.of("vote", args.get(0)));
            case INVALID_OPTION -> messages.send(sender, "vote.invalid-option", Map.of("vote", args.get(0)));
            case UNAVAILABLE -> messages.send(sender, "vote.unavailable");
        }
        return true;
    }

    private void create(CommandSender sender, List<String> args) {
        if (args.size() < 4) { usage(sender); return; }
        String question = args.get(1);
        List<String> options = new ArrayList<>();
        long duration = 0;
        boolean specified = false;
        for (int i = 2; i < args.size(); i++) {
            String token = args.get(i);
            if (token.equalsIgnoreCase("--time")) {
                if (specified || ++i >= args.size()) { messages.send(sender, "vote.invalid-duration"); return; }
                specified = true;
                duration = CountdownDuration.parseSeconds(args.get(i));
                if (duration == CountdownDuration.INVALID) { messages.send(sender, "vote.invalid-duration"); return; }
            } else options.add(token);
        }
        VoteService.Creation created = votes.create(question, options, duration);
        switch (created.status()) {
            case CREATED -> messages.send(sender, "vote.created", Map.of("id", Long.toString(created.id()), "question", question));
            case DUPLICATE -> messages.send(sender, "vote.duplicate");
            case FULL -> messages.send(sender, "vote.full", Map.of("limit", Integer.toString(VoteService.MAX_ACTIVE)));
            case INVALID -> messages.send(sender, "vote.invalid");
            case UNAVAILABLE -> messages.send(sender, "vote.unavailable");
        }
    }
    private void usage(CommandSender sender) { messages.send(sender, "vote.usage"); }
    private void list(CommandSender sender) {
        List<VoteService.Snapshot> active = votes.list();
        if (active.isEmpty()) { messages.send(sender, "vote.none"); return; }
        messages.send(sender, "vote.list-header", Map.of("count", Integer.toString(active.size())));
        for (VoteService.Snapshot vote : active) describe(sender, vote);
    }
    private void describe(CommandSender sender, VoteService.Snapshot vote) {
        String time = vote.remainingSeconds() > 0 ? CountdownService.formatTime(vote.remainingSeconds()) : "manual close";
        messages.send(sender, "vote.list-entry", Map.of("id", Long.toString(vote.id()), "question", vote.question(),
                "results", VoteService.results(vote), "time", time));
    }

    /** Bukkit passes quotes through: join and group quoted multi-word values. */
    static List<String> tokenize(String[] input) {
        String text = String.join(" ", input);
        List<String> result = new ArrayList<>();
        StringBuilder token = new StringBuilder();
        char quote = 0;
        boolean tokenStarted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else if (c == '\\' && i + 1 < text.length() && (text.charAt(i + 1) == quote || text.charAt(i + 1) == '\\')) {
                    token.append(text.charAt(++i));
                } else token.append(c);
            } else if ((c == '"' || c == '\'') && !tokenStarted) {
                quote = c; tokenStarted = true;
            } else if (Character.isWhitespace(c)) {
                if (tokenStarted) { result.add(token.toString()); token.setLength(0); tokenStarted = false; }
            } else { token.append(c); tokenStarted = true; }
        }
        if (quote != 0) return null;
        if (tokenStarted) result.add(token.toString());
        return result;
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("veltryx.vote") || args.length == 0) return List.of();
        List<String> choices = new ArrayList<>();
        if (args.length == 1) {
            choices.add("list");
            if (sender.isOp()) choices.addAll(List.of("create", "close"));
            for (VoteService.Snapshot vote : votes.list()) choices.add(Long.toString(vote.id()));
        } else if (args.length == 2 && args[0].equalsIgnoreCase("close") && sender.isOp()) {
            for (VoteService.Snapshot vote : votes.list()) choices.add(Long.toString(vote.id()));
        } else if (args.length == 2 && !args[0].equalsIgnoreCase("create")) {
            VoteService.Snapshot vote = votes.get(args[0]);
            if (vote != null) for (VoteService.Option option : vote.options()) {
                choices.add(option.name().contains(" ") ? "\"" + option.name() + "\"" : option.name());
            }
        }
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        choices.removeIf(choice -> !choice.toLowerCase(Locale.ROOT).startsWith(prefix));
        return choices;
    }
}
