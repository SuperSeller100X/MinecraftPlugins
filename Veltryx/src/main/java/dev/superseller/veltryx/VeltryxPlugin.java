package dev.superseller.veltryx;

import dev.superseller.veltryx.anticheat.AntiCheatService;
import dev.superseller.veltryx.anticheat.listener.AntiCheatListener;
import dev.superseller.veltryx.anticheat.xray.OreObfuscator;
import dev.superseller.veltryx.api.EconomyRegistry;
import dev.superseller.veltryx.backup.BackupCommand;
import dev.superseller.veltryx.backup.BackupService;
import dev.superseller.veltryx.command.EcoCommand;
import dev.superseller.veltryx.command.VeltryxCommand;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.countdown.CountdownCommand;
import dev.superseller.veltryx.countdown.CountdownService;
import dev.superseller.veltryx.vote.VoteService;
import dev.superseller.veltryx.vote.VoteCommand;
import dev.superseller.veltryx.economy.EconomyListener;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.home.HomeCommand;
import dev.superseller.veltryx.home.HomeService;
import dev.superseller.veltryx.home.HomesGui;
import dev.superseller.veltryx.market.AhService;
import dev.superseller.veltryx.market.OrderCommand;
import dev.superseller.veltryx.market.OrderGui;
import dev.superseller.veltryx.market.OrderService;
import dev.superseller.veltryx.teleport.TpaCommand;
import dev.superseller.veltryx.teleport.TpaService;
import dev.superseller.veltryx.punish.BanCommands;
import dev.superseller.veltryx.punish.BanCommand;
import dev.superseller.veltryx.punish.BanService;
import dev.superseller.veltryx.punish.MuteCommand;
import dev.superseller.veltryx.punish.MuteService;
import dev.superseller.veltryx.punish.OffendCommand;
import dev.superseller.veltryx.punish.WarnCommand;
import dev.superseller.veltryx.punish.WarnService;
import dev.superseller.veltryx.rank.RankCommand;
import dev.superseller.veltryx.rank.RankCatalog;
import dev.superseller.veltryx.rank.RankDisplayService;
import dev.superseller.veltryx.rank.RankStore;
import dev.superseller.veltryx.rules.RuleAgreementStore;
import dev.superseller.veltryx.rules.RulesCommand;
import dev.superseller.veltryx.rules.RulesListener;
import dev.superseller.veltryx.rules.RulesService;
import dev.superseller.veltryx.shop.SellCommand;
import dev.superseller.veltryx.shop.SellGui;
import dev.superseller.veltryx.staff.ChatListener;
import dev.superseller.veltryx.staff.FreezeService;
import dev.superseller.veltryx.staff.LookupCommand;
import dev.superseller.veltryx.staff.NotesCommand;
import dev.superseller.veltryx.staff.ReportCommand;
import dev.superseller.veltryx.staff.ReportService;
import dev.superseller.veltryx.staff.ReportsCommand;
import dev.superseller.veltryx.staff.StaffChatCommand;
import dev.superseller.veltryx.staff.StaffCommands;
import dev.superseller.veltryx.staff.VanishService;
import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.storage.SqliteDataStore;
import dev.superseller.veltryx.storage.YamlDataStore;
import dev.superseller.veltryx.sus.SusCommand;
import dev.superseller.veltryx.sus.OffendGui;
import dev.superseller.veltryx.sus.SusGui;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.io.File;
import java.util.logging.Level;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.PluginCommand;
import org.bukkit.command.TabCompleter;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Veltryx — the all-in-one server core: custom economy, anti-cheat with
 * anti-xray, custom category bans ({@code /offend}), the {@code /sus}
 * investigation GUI and staff tools.
 *
 * <p>Runs on Paper, Purpur and Folia for Minecraft 26.3 (Java 25). All
 * player-facing work is dispatched through {@link PlatformScheduler} so one
 * jar works on every platform. Storage is YAML or SQLite.
 */
public final class VeltryxPlugin extends JavaPlugin {

    private VeltryxConfig config;
    private Messages messages;
    private DataStore store;
    private BackupService backups;
    private EconomyService economy;
    private BanService bans;
    private MuteService mutes;
    private WarnService warns;
    private AntiCheatService anticheat;
    private OreObfuscator obfuscator;
    private VanishService vanish;
    private FreezeService freeze;
    private ChatListener chatListener;
    private CountdownService countdowns;
    private VoteService votes;
    private RulesService rules;
    private RankStore ranks;
    private RankDisplayService rankDisplay;
    private dev.superseller.veltryx.skins.SkinOwnershipStore skinOwnership;
    private dev.superseller.veltryx.skins.SkinService skins;
    private dev.superseller.veltryx.skins.SkinCommands skinCommands;
    private SusGui susGui;
    private OffendGui offendGui;
    private dev.superseller.veltryx.shop.SellPrices sellPrices;
    private dev.superseller.veltryx.christmas.ChristmasClock christmasClock;
    private dev.superseller.veltryx.christmas.ChristmasProgress christmasProgress;
    private dev.superseller.veltryx.christmas.SnowViewService snowView;
    private dev.superseller.veltryx.christmas.AdventCommand adventCommand;
    private dev.superseller.veltryx.christmas.CandyCaneService candyCane;
    private dev.superseller.veltryx.collectibles.CollectiblesGui collectiblesGui;
    private dev.superseller.veltryx.collectibles.CollectibleProtection collectibleProtection;
    private dev.superseller.veltryx.links.LinksGui linksGui;
    private dev.superseller.veltryx.bounty.BountyService bountyService;
    private dev.superseller.veltryx.bounty.BountyGui bountyGui;
    private dev.superseller.veltryx.util.VirtualSignPrompt virtualSign;
    private HomeService homeService;
    private HomesGui homesGui;
    private TpaService tpaService;
    private AhService ahService;
    private dev.superseller.veltryx.market.AuctionGui auctionGui;
    private dev.superseller.veltryx.market.MarketPricePrompt marketPricePrompt;
    private OrderService orderService;
    private OrderGui orderGui;
    private SellGui sellGui;
    private dev.superseller.veltryx.shards.ShardService shardService;
    private dev.superseller.veltryx.stats.StatsService statsService;
    private dev.superseller.veltryx.stats.ScoreboardService scoreboardService;
    private dev.superseller.veltryx.shards.ShardCatalog shardCatalog;
    private dev.superseller.veltryx.shards.ShardItems shardItems;
    private dev.superseller.veltryx.shards.ShardShopGui shardShopGui;
    private dev.superseller.veltryx.shards.ShardExpiryService shardExpiry;
    private dev.superseller.veltryx.spawner.SpawnerShopGui spawnerShopGui;
    private dev.superseller.veltryx.spawner.SpawnerLootGui spawnerLootGui;
    private dev.superseller.veltryx.spawner.SpawnerListener spawnerListener;
    private dev.superseller.veltryx.rtp.RtpService rtpService;
    private dev.superseller.veltryx.rtp.RtpGui rtpGui;
    private dev.superseller.veltryx.settings.PreferencesStore preferences;
    private dev.superseller.veltryx.settings.SettingsGui settingsGui;
    private dev.superseller.veltryx.settings.SettingsListener settingsListener;

    @Override
    public void onEnable() {
        String stage = "resource defaults";
        try {
            syncResources();

            stage = "scheduler init";
            PlatformScheduler.init(this);

            stage = "configuration";
            config = new VeltryxConfig(getConfig());
            messages = new Messages(this);
            messages.reload();

            stage = "storage";
            store = createDataStore();
            store.load();

            stage = "backup service";
            backups = new BackupService(java.nio.file.Path.of(""), getDataFolder().toPath(), getLogger());

            stage = "rules agreements";
            RuleAgreementStore agreements = new RuleAgreementStore(
                    getDataFolder().toPath().resolve("rules-agreements.properties"), getLogger());
            agreements.load();
            rules = new RulesService(agreements, messages, getLogger(),
                    dev.superseller.veltryx.rtp.RtpService::pendingFirstRtp);

            stage = "ranks";
            ranks = new RankStore(getDataFolder().toPath().resolve("ranks.properties"), getLogger());
            ranks.load();
            reloadRankCatalog();
            rankDisplay = new RankDisplayService(ranks, getLogger());

            stage = "skins";
            skinOwnership = new dev.superseller.veltryx.skins.SkinOwnershipStore(
                    getDataFolder().toPath().resolve("skin-ownership.properties"), getLogger());
            skinOwnership.load();
            skins = new dev.superseller.veltryx.skins.SkinService(
                    getDataFolder().toPath().resolve("skins.yml"), skinOwnership, ranks, getLogger());
            skins.reload();
            skinCommands = new dev.superseller.veltryx.skins.SkinCommands(skins, messages);

            stage = "services";
            economy = new EconomyService(store, config);
            bans = new BanService(store, messages, config);
            mutes = new MuteService(store);
            warns = new WarnService(store, config.warnExpirySeconds());
            anticheat = new AntiCheatService(store, messages, config, bans);
            obfuscator = new OreObfuscator(config);
            vanish = new VanishService(this, config.joinVanishRemembers());
            freeze = new FreezeService();
            chatListener = new ChatListener(messages, mutes);
            chatListener.setSlowchatSeconds(0);
            countdowns = new CountdownService();
            votes = new VoteService(messages);
            ReportService reports = new ReportService(store, messages);
            offendGui = new OffendGui(config, messages, bans, anticheat);
            susGui = new SusGui(anticheat, bans, freeze, config, messages, offendGui);
            offendGui.attach(susGui);
            linksGui = new dev.superseller.veltryx.links.LinksGui(getDataFolder().toPath().resolve("links.yml"), messages, getLogger());
            linksGui.reload();
            sellPrices = new dev.superseller.veltryx.shop.SellPrices(getDataFolder().toPath().resolve("sell-prices.yml"));
            christmasClock = new dev.superseller.veltryx.christmas.ChristmasClock();
            snowView = new dev.superseller.veltryx.christmas.SnowViewService(christmasClock, getLogger(), config::christmasSnowEnabled);
            sellGui = new SellGui(new dev.superseller.veltryx.shop.SellService(economy, sellPrices,
                    () -> christmasClock.eventActive() ? config.christmasSellBonusPercent() : 0), messages);
            bountyService = new dev.superseller.veltryx.bounty.BountyService(store, economy);
            bountyGui = new dev.superseller.veltryx.bounty.BountyGui(bountyService);
            virtualSign = new dev.superseller.veltryx.util.VirtualSignPrompt();
            homeService = new HomeService(store, economy, messages, config);
            homesGui = new HomesGui(homeService, economy, messages, config);
            tpaService = new TpaService();
            marketPricePrompt = new dev.superseller.veltryx.market.MarketPricePrompt(messages);
            ahService = new AhService(store, economy, messages, config);
            orderService = new OrderService(store, economy, messages, config);
            orderGui = new OrderGui(orderService, economy, messages, marketPricePrompt);
            shardCatalog = new dev.superseller.veltryx.shards.ShardCatalog();
            shardItems = new dev.superseller.veltryx.shards.ShardItems(this);
            shardService = new dev.superseller.veltryx.shards.ShardService(store);
            christmasProgress = new dev.superseller.veltryx.christmas.ChristmasProgress(
                    getDataFolder().toPath().resolve("christmas-progress.properties"), christmasClock, getLogger());
            christmasProgress.load();
            var advent = new dev.superseller.veltryx.christmas.AdventService(christmasClock, christmasProgress, store, shardService, getLogger());
            candyCane = new dev.superseller.veltryx.christmas.CandyCaneService(this, store, messages, getLogger());
            adventCommand = new dev.superseller.veltryx.christmas.AdventCommand(christmasClock, advent, messages, candyCane);
            var collectibles = new dev.superseller.veltryx.collectibles.CollectibleCatalog();
            var collectibleItems = new dev.superseller.veltryx.collectibles.CollectibleItems(store);
            collectiblesGui = new dev.superseller.veltryx.collectibles.CollectiblesGui(
                    collectibles, collectibleItems, store, christmasProgress, messages);
            collectibleProtection = new dev.superseller.veltryx.collectibles.CollectibleProtection(collectibleItems, christmasProgress);
            shardShopGui = new dev.superseller.veltryx.shards.ShardShopGui(
                    shardCatalog, shardItems, shardService, messages);
            var spawnerItems = new dev.superseller.veltryx.spawner.SpawnerItems(this);
            var spawnerStore = new dev.superseller.veltryx.spawner.SpawnerStore(
                    getDataFolder().toPath().resolve("spawners"), getLogger());
            spawnerLootGui = new dev.superseller.veltryx.spawner.SpawnerLootGui(spawnerStore, messages);
            spawnerShopGui = new dev.superseller.veltryx.spawner.SpawnerShopGui(
                    shardService, spawnerItems, spawnerStore, messages, getLogger(), shardShopGui::open);
            spawnerListener = new dev.superseller.veltryx.spawner.SpawnerListener(
                    spawnerItems, spawnerStore, spawnerLootGui, messages, getLogger());
            shardShopGui.attachSpawnerOpener(spawnerShopGui::open);
            shardExpiry = new dev.superseller.veltryx.shards.ShardExpiryService(
                    shardItems, shardCatalog, messages);
            virtualSign.attachPromptCancellation(player -> {
                homesGui.cancelPendingRename(player); marketPricePrompt.cancelPending(player);
            });
            homesGui.attachPromptCancellation(player -> {
                virtualSign.cancelPending(player); marketPricePrompt.cancelPending(player);
            });
            marketPricePrompt.attachPromptCancellation(player -> {
                homesGui.cancelPendingRename(player); virtualSign.cancelPending(player);
            });
            rtpService = new dev.superseller.veltryx.rtp.RtpService(config, messages, rules::promptWhenReady);
            rtpGui = new dev.superseller.veltryx.rtp.RtpGui(rtpService);
            preferences = new dev.superseller.veltryx.settings.PreferencesStore(
                    getDataFolder().toPath().resolve("player-preferences.properties"), getLogger());
            preferences.load();
            settingsListener = new dev.superseller.veltryx.settings.SettingsListener(preferences, this);
            settingsGui = new dev.superseller.veltryx.settings.SettingsGui(preferences, settingsListener, messages, virtualSign);
            auctionGui = new dev.superseller.veltryx.market.AuctionGui(ahService, economy, messages, preferences, virtualSign);
            statsService = new dev.superseller.veltryx.stats.StatsService(store);
            if (config.scoreboardEnabled()) {
                scoreboardService = new dev.superseller.veltryx.stats.ScoreboardService(
                        statsService, economy, shardService, config.scoreboardUpdateSeconds(),
                        config.scoreboardNametag());
                economy.onChange(scoreboardService::refreshChanged);
                shardService.onChange(scoreboardService::refreshChanged);
            }

            stage = "timers";
            EconomyRegistry.register(economy);
            anticheat.startTimer();
            freeze.startGuard();
            startAutosave();
            startShardTimers();
            settingsListener.startTimer();
            if (scoreboardService != null) {
                scoreboardService.startTimer();
            }

            stage = "commands";
            registerCommands(reports);

            stage = "listeners";
            registerListeners(reports);
            candyCane.start();
            collectibleProtection.start();
            snowView.start();
            rankDisplay.start();
            // This also gates players already online when the plugin is enabled or reloaded.
            rules.promptOnlinePlayers();
            rtpService.resumePendingForOnlinePlayers();
            stage = "countdown timer";
            countdowns.start();
            votes.start();

            getLogger().info("Veltryx " + getPluginMeta().getVersion() + " enabled on "
                    + (PlatformScheduler.isFolia() ? "Folia" : "Paper/Purpur")
                    + " using " + config.storageType() + " storage. Anti-cheat: "
                    + (config.anticheatEnabled() ? "on" : "off")
                    + ", xray obfuscation: " + (config.xrayObfuscation() ? "on" : "off") + ".");
        } catch (Throwable e) {
            getLogger().log(Level.SEVERE, "Veltryx failed to enable during stage '" + stage
                    + "'. Please report this error with the stack trace below.", e);
            if (e instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (e instanceof Error error) {
                throw error;
            }
            throw new RuntimeException(e);
        }
    }

    /**
     * Copies the default config and messages out of the jar. If the jar was
     * repacked without its resources, log exactly what is missing instead of
     * crashing the whole plugin.
     */
    /**
     * Creates or updates config.yml and messages.yml from the jar templates:
     * keys added by a plugin update appear automatically with their defaults,
     * while every value the user changed is kept exactly as it is.
     */
    public void syncResources() {
        mergeResource("config.yml");
        mergeResource("messages.yml");
        mergeResource("sell-prices.yml");
        copyResourceIfMissing("ranks.yml");
        copyResourceIfMissing("links.yml");
        copyResourceIfMissing("skins.yml");
    }

    // This is a user-editable catalog, not a set of defaults to merge: a
    // deliberately removed rank must not reappear on the next reload.
    private void copyResourceIfMissing(String name) {
        java.nio.file.Path path = getDataFolder().toPath().resolve(name);
        if (java.nio.file.Files.exists(path)) return;
        String contents = readResource(name);
        if (contents == null) { getLogger().severe("Missing bundled " + name); return; }
        try {
            java.nio.file.Files.createDirectories(path.getParent());
            java.nio.file.Files.writeString(path, contents, java.nio.charset.StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE_NEW);
        } catch (java.nio.file.FileAlreadyExistsException ignored) {
            // Another initialization created it without overwriting any edits.
        } catch (java.io.IOException | SecurityException ex) {
            getLogger().log(Level.SEVERE, "Could not create " + name, ex);
        }
    }

    private void reloadRankCatalog() {
        try {
            ranks.setCatalog(RankCatalog.load(getDataFolder().toPath().resolve("ranks.yml")));
            if (rankDisplay != null) rankDisplay.refreshDefinitions();
        } catch (java.io.IOException | org.bukkit.configuration.InvalidConfigurationException
                | IllegalArgumentException ex) {
            getLogger().log(Level.SEVERE, "Could not load ranks.yml; keeping the previous rank definitions", ex);
        }
    }

    private void mergeResource(String name) {
        File file = new File(getDataFolder(), name);
        String template = readResource(name);
        if (template == null) {
            getLogger().severe(name + " is missing from the plugin jar! Build the plugin with "
                    + "'mvn -B clean package' in Veltryx/ and use target/vx-<version>.jar.");
            return;
        }
        try {
            getDataFolder().mkdirs();
            if (!file.exists()) {
                java.nio.file.Files.writeString(file.toPath(), template);
                return;
            }
            boolean changed;
            try {
                if (name.equals("sell-prices.yml")) {
                    changed = dev.superseller.veltryx.shop.SellPriceMerge.updateFile(file.toPath(), template);
                } else {
                    String user = java.nio.file.Files.readString(file.toPath());
                    String merged = switch (name) {
                        case "shop.yml" -> dev.superseller.veltryx.shop.ShopConfigMerge.merge(template, user);
                        default -> dev.superseller.veltryx.util.YamlTextMerge.merge(template, user);
                    };
                    changed = !merged.equals(user);
                    if (changed) java.nio.file.Files.writeString(file.toPath(), merged);
                }
            } catch (IllegalArgumentException ex) {
                getLogger().warning("Left " + name + " untouched: " + ex.getMessage()
                        + ". Fix the file or merge new defaults manually.");
                return;
            }
            if (changed) {
                getLogger().info("Updated " + name + " with new default settings (your values were kept).");
            }
        } catch (java.io.IOException e) {
            getLogger().log(Level.SEVERE, "Could not update " + name, e);
        }
    }

    private String readResource(String name) {
        try (java.io.InputStream in = getResource(name)) {
            if (in == null) {
                return null;
            }
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            return null;
        }
    }

    @Override
    public void onDisable() {
        if (backups != null) backups.close();
        if (rules != null) rules.shutdown();
        if (rankDisplay != null) rankDisplay.shutdown();
        if (skinOwnership != null) skinOwnership.close();
        if (ranks != null) ranks.close();
        if (countdowns != null) countdowns.shutdown();
        if (votes != null) votes.shutdown();
        if (rtpService != null) rtpService.shutdown();
        if (candyCane != null) candyCane.stop();
        if (christmasProgress != null) christmasProgress.close();
        if (snowView != null) snowView.stop();
        EconomyRegistry.unregister();
        if (preferences != null) preferences.save();
        if (store != null) {
            store.save();
            store.close();
        }
    }

    /** Reloads config, messages and the anti-cheat plans (/veltryx reload). */
    public void reloadEverything() {
        syncResources();
        if (sellPrices != null) sellPrices.reload();
        reloadConfig();
        config.reload(getConfig());
        messages.reload();
        reloadRankCatalog();
        if (skins != null) skins.reload();
        if (linksGui != null) linksGui.reload();
        anticheat.reload();
    }

    /** Name of the active storage backend. */
    public String storageTypeName() {
        return config.storageType();
    }

    private DataStore createDataStore() {
        File dataFolder = getDataFolder();
        if ("sqlite".equals(config.storageType())) {
            return new SqliteDataStore(new File(dataFolder, "veltryx.db"), getLogger());
        }
        return new YamlDataStore(dataFolder, getLogger());
    }

    private void registerCommands(ReportService reports) {
        BackupCommand backupCommand = new BackupCommand(backups, config, messages);
        bind("backup", backupCommand, backupCommand);
        RankCommand rankCommand = new RankCommand(ranks, messages, rankDisplay::rankChanged);
        bind("rank", rankCommand, rankCommand);
        bind("skin", skinCommands, skinCommands);
        bind("skins", skinCommands, skinCommands);
        RulesCommand rulesCommand = new RulesCommand(rules, messages);
        bind("rules", rulesCommand, rulesCommand);
        EcoCommand ecoCommand = new EcoCommand(economy, messages, config);
        bind("eco", ecoCommand, ecoCommand);
        bind("balance", ecoCommand, ecoCommand);
        var statsCommand = new dev.superseller.veltryx.stats.StatsCommand(statsService, economy, shardService, store, messages);
        bind("stats", statsCommand, statsCommand);
        var killCommand = new dev.superseller.veltryx.command.KillCommand(messages);
        bind("kill", killCommand, killCommand);
        bind("pay", ecoCommand, ecoCommand);
        bind("baltop", ecoCommand, ecoCommand);
        SellCommand sellCommand = new SellCommand(sellGui, messages);
        bind("sell", sellCommand, sellCommand);
        bind("adventcalender", adventCommand, null);
        bind("collectibles", collectiblesGui, null);
        bind("links", linksGui, null);
        var auctionCommand = new dev.superseller.veltryx.market.AuctionCommand(auctionGui, ahService, messages, virtualSign);
        bind("ah", auctionCommand, auctionCommand);
        var bountyCommand = new dev.superseller.veltryx.bounty.BountyCommand(bountyService, bountyGui, messages);
        bind("bounty", bountyCommand, bountyCommand);
        OrderCommand orderCommand = new OrderCommand(orderGui, orderService, messages);
        bind("order", orderCommand, orderCommand);
        bind("orders", orderCommand, orderCommand);
        HomeCommand homeCommand = new HomeCommand(homeService, homesGui, messages, config);
        bind("home", homeCommand, homeCommand);
        bind("sethome", homeCommand, homeCommand);
        bind("homes", homeCommand, homeCommand);
        bind("delhome", homeCommand, homeCommand);
        bind("buyhome", homeCommand, homeCommand);
        bind("settings", settingsGui, settingsGui);
        dev.superseller.veltryx.rtp.RtpCommand rtpCommand =
                new dev.superseller.veltryx.rtp.RtpCommand(rtpGui, rtpService, messages);
        bind("rtp", rtpCommand, rtpCommand);
        dev.superseller.veltryx.shards.ShardCommand shardCommand = new dev.superseller.veltryx.shards.ShardCommand(
                shardService, shardCatalog, shardItems, shardShopGui, messages);
        bind("shard", shardCommand, shardCommand);
        TpaCommand tpaCommand = new TpaCommand(tpaService, messages, config);
        bind("tpa", tpaCommand, tpaCommand);
        bind("tpahere", tpaCommand, tpaCommand);
        bind("tpaccept", tpaCommand, tpaCommand);
        bind("tp", tpaCommand, tpaCommand);
        bind("tphere", tpaCommand, tpaCommand);
        OffendCommand offendCommand = new OffendCommand(config, messages, bans, anticheat, offendGui);
        bind("offend", offendCommand, offendCommand);
        BanCommand banCommand = new BanCommand(messages, bans, anticheat);
        bind("ban", banCommand, banCommand);
        BanCommands banCommands = new BanCommands(messages, bans);
        bind("bans", banCommands, banCommands);
        bind("unban", banCommands, banCommands);
        SusCommand susCommand = new SusCommand(messages, susGui);
        bind("sus", susCommand, susCommand);
        LookupCommand lookupCommand = new LookupCommand(messages, store, economy, bans, mutes, warns, anticheat);
        bind("lookup", lookupCommand, lookupCommand);
        NotesCommand notesCommand = new NotesCommand(messages, store);
        bind("notes", notesCommand, notesCommand);
        WarnCommand warnCommand = new WarnCommand(messages, config, warns, mutes, bans);
        bind("warn", warnCommand, warnCommand);
        bind("warns", warnCommand, warnCommand);
        MuteCommand muteCommand = new MuteCommand(messages, config, mutes);
        bind("mute", muteCommand, muteCommand);
        bind("unmute", muteCommand, muteCommand);
        StaffChatCommand staffChatCommand = new StaffChatCommand(messages);
        bind("staffchat", staffChatCommand, staffChatCommand);
        ReportCommand reportCommand = new ReportCommand(messages, reports);
        bind("report", reportCommand, reportCommand);
        ReportsCommand reportsCommand = new ReportsCommand(messages, reports);
        bind("reports", reportsCommand, reportsCommand);
        StaffCommands staffCommands = new StaffCommands(messages, config, vanish, freeze, chatListener);
        bind("ping", staffCommands, staffCommands);
        bind("tps", staffCommands, staffCommands);
        bind("broadcast", staffCommands, staffCommands);
        CountdownCommand countdownCommand = new CountdownCommand(countdowns, messages);
        bind("countdown", countdownCommand, countdownCommand);
        VoteCommand voteCommand = new VoteCommand(votes, messages);
        bind("vote", voteCommand, voteCommand);
        bind("clearchat", staffCommands, staffCommands);
        bind("slowchat", staffCommands, staffCommands);
        bind("vanish", staffCommands, staffCommands);
        bind("freeze", staffCommands, staffCommands);
        VeltryxCommand veltryxCommand = new VeltryxCommand(this, messages);
        bind("veltryx", veltryxCommand, veltryxCommand);
    }

    private void registerListeners(ReportService reports) {
        // Register first at LOWEST so other Veltryx listeners see cancelled actions.
        register(new RulesListener(rules, rtpService::permitFirstJoinTeleport));
        register(rankDisplay);
        register(new EconomyListener(store, economy, messages));
        register(new AntiCheatListener(anticheat, config, obfuscator));
        register(bans);
        register(virtualSign);
        register(bountyGui);
        register(new dev.superseller.veltryx.bounty.BountyListener(bountyService, messages));
        register(marketPricePrompt); // private price input runs before chat moderation
        register(chatListener);
        register(countdowns);
        register(votes);
        register(vanish);
        register(freeze);
        register(susGui);
        register(offendGui);
        register(collectibleProtection);
        register(snowView);
        register(candyCane);
        register(adventCommand);
        register(collectiblesGui);
        register(skinCommands);
        register(linksGui);
        register(sellGui);
        register(homesGui);
        register(auctionGui);
        register(orderGui);
        register(shardShopGui);
        register(shardExpiry);
        register(spawnerShopGui);
        register(spawnerLootGui);
        register(spawnerListener);
        spawnerListener.repairLoadedSpawners();
        register(settingsGui);
        register(settingsListener);
        register(rtpGui);
        register(rtpService);
        Runnable statsRefresh = () -> { };
        if (scoreboardService != null) {
            statsRefresh = scoreboardService::refreshAll;
            register(scoreboardService);
        }
        register(new dev.superseller.veltryx.stats.StatsListener(statsService, statsRefresh));
        register(new dev.superseller.veltryx.shards.ShardToolListener(shardItems, shardCatalog, config));
        register(new dev.superseller.veltryx.shards.ShardPotionListener(
                shardItems, shardCatalog, messages, config));
        register(new dev.superseller.veltryx.shards.ShardVoidListener(shardItems, shardCatalog, messages));
        register(new dev.superseller.veltryx.shards.ShardWeaponListener(shardItems, shardCatalog, messages));
    }

    private void startShardTimers() {
        // Passive income: every online player earns 1 shard per minute of play.
        PlatformScheduler.runTimer(() -> {
            long perMinute = config.shardsPerMinute();
            if (perMinute <= 0) {
                return;
            }
            for (org.bukkit.entity.Player player : org.bukkit.Bukkit.getOnlinePlayers()) {
                if (!rules.hasAgreed(player.getUniqueId())) continue;
                shardService.give(player.getUniqueId(), perMinute);
                if (config.shardIncomeMessage()) {
                    messages.send(player, "shards.income", java.util.Map.of());
                }
            }
        }, 60L * 20L);
        // Refresh items for players already online (e.g. after a plugin reload),
        // then keep checking newly acquired items and expiry every 30 seconds.
        PlatformScheduler.runGlobal(() -> shardExpiry.sweepAll(
                org.bukkit.Bukkit.getOnlinePlayers(), System.currentTimeMillis()));
        PlatformScheduler.runTimer(() -> shardExpiry.sweepAll(
                org.bukkit.Bukkit.getOnlinePlayers(), System.currentTimeMillis()), 30L * 20L);
    }

    private void startAutosave() {
        PlatformScheduler.runTimer(() -> store.save(), Math.max(1L, config.autosaveSeconds() * 20L));
    }

    private void bind(String name, CommandExecutor executor, TabCompleter completer) {
        PluginCommand command = getCommand(name);
        if (command == null) {
            getLogger().warning("Command '" + name + "' is missing from plugin.yml!");
            return;
        }
        command.setExecutor(executor);
        command.setTabCompleter(completer);
    }

    private void register(Listener listener) {
        getServer().getPluginManager().registerEvents(listener, this);
    }
}
