package dev.superseller.veltryx.home;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.model.HomeLocation;
import dev.superseller.veltryx.util.Money;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/** HomesGUI commands, with legacy names accepted alongside numbered slots. */
public final class HomeCommand implements CommandExecutor, TabCompleter {
    private final HomeService service;
    private final HomesGui gui;
    private final Messages messages;
    private final VeltryxConfig config;
    public HomeCommand(HomeService service, HomesGui gui, Messages messages, VeltryxConfig config) {
        this.service=service; this.gui=gui; this.messages=messages; this.config=config;
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        try { return runCommand(sender, command, args); }
        catch (RuntimeException ex) {
            java.util.logging.Logger.getLogger(HomeCommand.class.getName()).log(
                    java.util.logging.Level.SEVERE, "Home command failed; no further changes were attempted", ex);
            if (sender instanceof Player player) messages.send(player, "home.storage-error");
            return true;
        }
    }
    private boolean runCommand(CommandSender sender, Command command, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage(messages.render("shop.players-only")); return true; }
        if (!sender.hasPermission("veltryx.home")) { sender.sendMessage(messages.render("shop.no-permission")); return true; }
        String commandName=command.getName().toLowerCase(Locale.ROOT);
        if (commandName.equals("homes")) { gui.open(player); return true; }
        if (commandName.equals("sethome")) { set(player,args,0); return true; }
        if (commandName.equals("delhome")) { delete(player,args,0); return true; }
        if (commandName.equals("buyhome")) { buy(player,args,0); return true; }
        if (args.length==0 || (args.length==1 && (args[0].equalsIgnoreCase("gui") || args[0].equalsIgnoreCase("g")))) {
            gui.open(player); return true;
        }
        switch (args[0].toLowerCase(Locale.ROOT)) {
            case "set", "s" -> set(player,args,1);
            case "delete", "del", "d" -> delete(player,args,1);
            case "buy", "b" -> buy(player,args,1);
            case "price", "p" -> price(player,args,1);
            case "info", "i" -> {
                if (args.length!=1) usage(player);
                else {
                    int available=service.availableSlots(player), saved=service.list(player.getUniqueId()).size();
                    messages.send(player,"home.info",Map.of("saved",String.valueOf(saved),"available",String.valueOf(available),
                            "purchased",String.valueOf(service.purchasedSlots(player))));
                }
            }
            case "manage" -> { if(args.length!=2) usage(player); else gui.openDetail(player,args[1]); }
            case "rename" -> { if(args.length!=3) usage(player); else finish(player,service.rename(player,args[1],args[2])); }
            // Explicit teleport keeps legacy names such as "buy" or "set"
            // reachable even when they are also home subcommands.
            case "go", "teleport" -> { if(args.length!=2) usage(player); else finish(player,service.teleport(player,args[1])); }
            case "help", "h" -> usage(player);
            default -> { if(args.length!=1) usage(player); else finish(player,service.teleport(player,args[0])); }
        }
        return true;
    }
    private void set(Player player, String[] args, int offset) {
        if (args.length-offset>1) { usage(player); return; }
        finish(player,service.setHome(player,args.length==offset ? null : args[offset]));
    }
    private void delete(Player player, String[] args, int offset) {
        if (args.length-offset!=1) { usage(player); return; }
        finish(player,service.delete(player,args[offset]));
    }
    private void buy(Player player, String[] args, int offset) {
        Integer count=amount(args,offset);
        if (count==null) { messages.send(player,"home.bad-count",Map.of("max",String.valueOf(config.homeMaxBulkPurchase()))); return; }
        finish(player,service.purchase(player,count));
    }
    private void price(Player player, String[] args, int offset) {
        Integer count=amount(args,offset);
        if (count==null) { messages.send(player,"home.bad-count",Map.of("max",String.valueOf(config.homeMaxBulkPurchase()))); return; }
        messages.send(player,"home.price",Map.of("count",String.valueOf(count),"price",Money.formatNumber(service.priceFor(player,count))));
    }
    private Integer amount(String[] args, int offset) {
        if(args.length-offset>1) return null;
        try { int count=args.length==offset ? 1 : Integer.parseInt(args[offset]);
            return count>0 && count<=config.homeMaxBulkPurchase() ? count : null;
        } catch(NumberFormatException ex) { return null; }
    }
    private void finish(Player player, HomeService.Result result) { messages.send(player,result.templateKey(),result.values()); }
    private void usage(Player player) { messages.send(player,"home.usage"); }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        try { return tabComplete(sender, command, args); }
        catch (RuntimeException ex) {
            java.util.logging.Logger.getLogger(HomeCommand.class.getName()).log(java.util.logging.Level.WARNING, "Could not load home suggestions", ex);
            return List.of();
        }
    }
    private List<String> tabComplete(CommandSender sender, Command command, String[] args) {
        if (!(sender instanceof Player player) || !sender.hasPermission("veltryx.home") || args.length<1 || args.length>2) return List.of();
        List<String> options=new ArrayList<>();
        String name=command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("buyhome") || (name.equals("home") && args.length==2
                && List.of("buy","b","price","p").contains(args[0].toLowerCase(Locale.ROOT)))) options.addAll(List.of("1","2","3","5","10"));
        else {
            if (name.equals("home") && args.length==1) options.addAll(List.of("gui","set","delete","buy","price","info","manage","rename","go","teleport","help"));
            if (args.length==1 || List.of("set","delete","del","manage","rename","go","teleport").contains(args[0].toLowerCase(Locale.ROOT))) {
                service.availableSlots(player);
                for (HomeLocation home:service.list(player.getUniqueId())) {
                    options.add(String.valueOf(home.slot()));
                    if (!home.name().equals(String.valueOf(home.slot()))) options.add(home.name());
                }
            }
        }
        String prefix=args[args.length-1].toLowerCase(Locale.ROOT);
        return options.stream().distinct().filter(value -> value.startsWith(prefix)).toList();
    }
}
