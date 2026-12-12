package dev.superseller.veltryx.smoke;

import com.destroystokyo.paper.event.player.PlayerPickupExperienceEvent;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rules.*;
import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.event.packet.UncheckedSignChangeEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.sign.Side;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Vector;

/** Stateful offline doubles: no live server or client is started. */
public final class RulesTest {
    private static int passed, failed;
    private static final Logger LOG = Logger.getLogger("rules-test");
    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Block BLOCK = (Block) Proxy.newProxyInstance(Block.class.getClassLoader(),
            new Class<?>[]{Block.class}, (proxy, method, arguments) -> defaultValue(method.getReturnType()));

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path dir = Files.createTempDirectory("veltryx-rules-");
        try {
            storage(dir.resolve("storage"));
            serviceAndEvents(dir.resolve("server"));
            startingTeleportOrder(dir.resolve("starting-teleport"));
            staleConnections(dir.resolve("reconnect"));
            failedPresentationAndSave(dir.resolve("failures"));
            cancellationContracts();
        } finally {
            Bukkit.testScheduler = null;
            Bukkit.testOnlinePlayers = List.of();
            try (var files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("Rules: " + passed + " passed, " + failed + " failed.");
        if (failed != 0) System.exit(1);
    }

    private static void storage(Path root) throws Exception {
        Path path = root.resolve("agreements.properties");
        RuleAgreementStore store = new RuleAgreementStore(path, LOG);
        store.load();
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        check("new and returning players have no implicit consent", !store.hasAgreed(first) && !store.hasAgreed(second));
        eq("first explicit agreement saved", store.agree(first), RuleAgreementStore.Result.SAVED);
        check("file exists before consent is published", Files.isRegularFile(path) && store.hasAgreed(first));
        eq("same player agrees only once", store.agree(first), RuleAgreementStore.Result.ALREADY_AGREED);
        check("a different player remains gated", !store.hasAgreed(second));
        RuleAgreementStore restarted = new RuleAgreementStore(path, LOG);
        restarted.load();
        check("agreement survives a restart", restarted.hasAgreed(first) && !restarted.hasAgreed(second));

        Path backup = root.resolve("backup.properties");
        Files.move(path, backup, StandardCopyOption.REPLACE_EXISTING);
        Files.createDirectory(path); // replacement of a directory with a file must fail
        eq("failed disk replacement rejects agreement", restarted.agree(second), RuleAgreementStore.Result.FAILED);
        check("failed save does not unlock player", !restarted.hasAgreed(second));
        check("failed save does not revoke other players in memory", restarted.hasAgreed(first));
        try (var entries = Files.list(root)) {
            check("failed save removes its temporary file", entries.noneMatch(p -> p.getFileName().toString().endsWith(".tmp")));
        }
        Files.delete(path);
        Files.move(backup, path);
        eq("retry works after disk is repaired", restarted.agree(second), RuleAgreementStore.Result.SAVED);
        RuleAgreementStore retried = new RuleAgreementStore(path, LOG);
        retried.load();
        check("retry preserves both agreements on restart", retried.hasAgreed(first) && retried.hasAgreed(second));

        Path malformed = root.resolve("malformed.properties");
        String broken = first + "=true\nnot-a-uuid=true\n";
        Files.writeString(malformed, broken);
        RuleAgreementStore corrupt = new RuleAgreementStore(malformed, LOG);
        corrupt.load();
        check("malformed file fails closed for every player", !corrupt.hasAgreed(first));
        eq("corrupt file cannot be overwritten by a new agreement", corrupt.agree(second), RuleAgreementStore.Result.FAILED);
        eq("bad file is preserved for repair", Files.readString(malformed), broken);
        Files.writeString(malformed, first + "=false\n");
        corrupt.load();
        check("false is not an agreement", !corrupt.hasAgreed(first));
        eq("invalid value also prevents overwrite", corrupt.agree(second), RuleAgreementStore.Result.FAILED);
        Files.writeString(malformed, "bad=\\uNOTHEX\n", StandardCharsets.US_ASCII);
        corrupt.load();
        eq("malformed properties escape is fail-closed", corrupt.agree(second), RuleAgreementStore.Result.FAILED);

        Path concurrentPath = root.resolve("concurrent.properties");
        RuleAgreementStore concurrent = new RuleAgreementStore(concurrentPath, LOG);
        concurrent.load();
        List<UUID> ids = java.util.stream.IntStream.range(0, 40).mapToObj(i -> UUID.randomUUID()).toList();
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Callable<RuleAgreementStore.Result>> jobs = ids.stream()
                    .<Callable<RuleAgreementStore.Result>>map(id -> () -> concurrent.agree(id)).toList();
            var futures = pool.invokeAll(jobs);
            check("concurrent Folia-region writes all succeed", futures.stream().allMatch(f -> {
                try { return f.get() == RuleAgreementStore.Result.SAVED; } catch (Exception ex) { return false; }
            }));
            pool.shutdown();
            check("agreement writers terminate", pool.awaitTermination(10, TimeUnit.SECONDS));
        }
        concurrent.close();
        eq("a stopped plugin instance rejects late writes", concurrent.agree(UUID.randomUUID()), RuleAgreementStore.Result.FAILED);
        check("shutdown retains already recorded agreements", ids.stream().allMatch(concurrent::hasAgreed));
        RuleAgreementStore concurrentRestart = new RuleAgreementStore(concurrentPath, LOG);
        concurrentRestart.load();
        check("concurrent saves do not lose records after restart", ids.stream().allMatch(concurrentRestart::hasAgreed));
        eq("a restarted store can accept new agreements", concurrentRestart.agree(UUID.randomUUID()), RuleAgreementStore.Result.SAVED);
    }

    private static void serviceAndEvents(Path root) throws Exception {
        TestEnvironment env = new TestEnvironment(root);
        PlayerState returning = new PlayerState(env.scheduler, UUID.randomUUID(), Locale.GERMANY, true);
        returning.riding = true;
        Bukkit.testOnlinePlayers = List.of(returning.player);
        env.listener.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return returning.player; } });
        check("join opens no GUI off-thread", returning.books.isEmpty());
        check("an operator who played before is still gated", env.rules.needsAgreement(returning.player));
        PlayerMoveEvent early = move(returning.player);
        env.scheduler.owned(() -> env.listener.onMove(early));
        check("movement is blocked before the scheduled book opens", early.isCancelled());
        env.scheduler.drain();
        check("join gate dismounts before the client is ready", !returning.riding && returning.leftVehicle == 1);
        check("book is not sent during the loading screen", returning.books.isEmpty());
        check("blocked attempt gets a German reminder", returning.lastMessage().contains("Bitte öffne"));
        env.listener.onClientLoaded(new PlayerClientLoadedWorldEvent() { @Override public Player getPlayer() { return returning.player; } });
        check("client-ready presentation is entity-scheduled", returning.books.isEmpty());
        env.scheduler.drain();
        eq("returning player sees one virtual book once ready", returning.books.size(), 1);
        check("German client starts in German", text(returning.books.get(0).pages().get(0)).contains("Serverregeln"));
        check("inventory screen is closed on owner before the virtual book", returning.closed == 1);
        check("opening the book never obtains or changes player inventory", returning.inventoryAccesses == 0);

        command(env, returning, "en");
        check("English selection opens English pages", text(returning.lastBook().pages().get(0)).contains("Server Rules"));
        command(env, returning, "de");
        check("German selection opens German pages", text(returning.lastBook().pages().get(0)).contains("Serverregeln"));
        check("language selection itself is not agreement", env.rules.needsAgreement(returning.player));
        check("tab completion offers both languages and agree", env.command.onTabComplete(returning.player, null, "rules", new String[]{""})
                .equals(List.of("de", "en", "agree")));
        check("tab completion filters and never invents extra arguments", env.command.onTabComplete(returning.player, null, "rules", new String[]{"E"}).equals(List.of("en"))
                && env.command.onTabComplete(returning.player, null, "rules", new String[]{"de", ""}).isEmpty());
        TestSender console = new TestSender();
        env.command.onCommand(console, null, "rules", new String[]{"agree"});
        check("console cannot agree on a player's behalf", console.last().contains("Only players") && env.rules.needsAgreement(returning.player));

        // All ordinary actions are tested both before and after explicit agreement.
        List<GuardCase> cases = guardedEvents();
        for (GuardCase test : cases) {
            Cancellable event = test.create.apply(returning.player);
            env.scheduler.owned(() -> test.fire.accept(env.listener, event));
            check(test.name + " is blocked before agreement", event.isCancelled());
        }
        commandFiltering(env, returning, true);
        damageCases(env, returning, true);
        PlayerTeleportEvent cancelledByAnotherPlugin = new PlayerTeleportEvent() {
            @Override public Player getPlayer() { return returning.player; }
        };
        cancelledByAnotherPlugin.setCancelled(true);
        RulesListener narrowException = new RulesListener(env.rules, event -> true);
        env.scheduler.owned(() -> narrowException.onTeleport(cancelledByAnotherPlugin));
        check("permitted first-join teleport never clears another plugin's cancellation", cancelledByAnotherPlugin.isCancelled());

        command(env, returning, "agree");
        check("explicit agreement unlocks the player", !env.rules.needsAgreement(returning.player));
        check("successful save gives a localized confirmation", returning.lastMessage().contains("Zustimmung wurde gespeichert"));
        check("agreement persisted to disk", Files.isRegularFile(env.path));
        for (GuardCase test : cases) {
            Cancellable event = test.create.apply(returning.player);
            env.scheduler.owned(() -> test.fire.accept(env.listener, event));
            check(test.name + " is allowed after agreement", !event.isCancelled());
        }
        commandFiltering(env, returning, false);
        damageCases(env, returning, false);
        command(env, returning, "agree");
        check("repeating agreement reports already accepted", returning.lastMessage().contains("bereits zugestimmt"));
        command(env, returning);
        check("accepted player can reread the virtual book", returning.lastBook() != null);
        check("no display or message touched a player off their owner", returning.wrongThread == 0);

        TestEnvironment rebooted = new TestEnvironment(root);
        PlayerState reconnect = new PlayerState(rebooted.scheduler, returning.id, Locale.ENGLISH, true);
        rebooted.listener.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return reconnect.player; } });
        rebooted.listener.onClientLoaded(new PlayerClientLoadedWorldEvent() { @Override public Player getPlayer() { return reconnect.player; } });
        rebooted.scheduler.drain();
        check("accepted player is not prompted again after restart", reconnect.books.isEmpty() && !rebooted.rules.needsAgreement(reconnect.player));
        PlayerState newcomer = new PlayerState(rebooted.scheduler, UUID.randomUUID(), Locale.ENGLISH, false);
        rebooted.listener.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return newcomer.player; } });
        rebooted.listener.onClientLoaded(new PlayerClientLoadedWorldEvent() { @Override public Player getPlayer() { return newcomer.player; } });
        rebooted.scheduler.drain();
        check("new player must also agree", rebooted.rules.needsAgreement(newcomer.player) && newcomer.books.size() == 1);
        check("English player starts in English", text(newcomer.lastBook().pages().get(0)).contains("Server Rules"));
        check("new player does not inherit someone else's consent", !newcomer.id.equals(reconnect.id));
    }

    private static void startingTeleportOrder(Path root) throws Exception {
        TestEnvironment env = new TestEnvironment(root);
        Messages messages = new Messages(new FakePlugin(root));
        messages.reload();
        var pending = new java.util.concurrent.atomic.AtomicBoolean(true);
        RulesService rules = new RulesService(env.store, messages, LOG, player -> pending.get());
        RulesCommand command = new RulesCommand(rules, messages);
        PlayerState player = new PlayerState(env.scheduler, UUID.randomUUID(), Locale.ENGLISH, false);

        env.scheduler.owned(() -> {
            command.onCommand(player.player, null, "rules", new String[0]);
            command.onCommand(player.player, null, "rules", new String[]{"agree"});
        });
        check("pending starting teleport delays book and consent", player.books.isEmpty()
                && rules.needsAgreement(player.player) && player.lastMessage().contains("still pending"));
        rules.promptWhenReady(player.player); env.scheduler.drain();
        check("client-ready prompt also waits for starting teleport", player.books.isEmpty());

        pending.set(false);
        rules.promptWhenReady(player.player); env.scheduler.drain();
        check("successful starting teleport can open the rules book", player.books.size() == 1
                && rules.needsAgreement(player.player));
        pending.set(true);
        env.scheduler.owned(() -> command.onCommand(player.player, null, "rules", new String[]{"agree"}));
        check("even a previously opened book cannot bypass a pending teleport", rules.needsAgreement(player.player));
        pending.set(false);
        env.scheduler.owned(() -> command.onCommand(player.player, null, "rules", new String[]{"agree"}));
        check("explicit consent works after starting teleport", !rules.needsAgreement(player.player));
        pending.set(true);
        env.scheduler.owned(() -> command.onCommand(player.player, null, "rules", new String[0]));
        check("an already-agreed player can reread the rules while a retry is pending", player.books.size() == 2);
        PlayerState german = new PlayerState(env.scheduler, UUID.randomUUID(), Locale.GERMAN, false);
        env.scheduler.owned(() -> command.onCommand(german.player, null, "rules", new String[]{"agree"}));
        check("pending notice is localized", german.books.isEmpty() && german.lastMessage().contains("Start-Teleport"));
        check("deferred rules interactions stay on the player's owner", player.wrongThread == 0 && german.wrongThread == 0);
    }

    private static void commandFiltering(TestEnvironment env, PlayerState player, boolean pending) {
        String[] allowed = {"/rules", "/RULES de", "/rules agree", "/veltryx:rules en", "/VELTRYX:RULES agree"};
        for (String line : allowed) {
            PlayerCommandPreprocessEvent event = commandEvent(player.player, line);
            env.scheduler.owned(() -> env.listener.onCommand(event));
            check("rules command remains reachable " + line, !event.isCancelled());
        }
        String[] other = {"/spawn", "/msg friend hi", "/minecraft:give x diamond", "/rulesx", "/other:rules", "/ rules"};
        for (String line : other) {
            PlayerCommandPreprocessEvent event = commandEvent(player.player, line);
            env.scheduler.owned(() -> env.listener.onCommand(event));
            check((pending ? "blocked " : "allowed ") + line, event.isCancelled() == pending);
        }
    }

    private static void damageCases(TestEnvironment env, PlayerState player, boolean pending) {
        PlayerState other = new PlayerState(env.scheduler, UUID.randomUUID(), Locale.ENGLISH, false);
        // Explicitly record only the other participant, so both attacker and victim cases are isolated.
        eq("other participant's agreement is present", env.store.agree(other.id), RuleAgreementStore.Result.SAVED);
        EntityDamageEvent victim = new EntityDamageEvent() { @Override public org.bukkit.entity.Entity getEntity() { return player.player; } };
        env.listener.onDamage(victim);
        check("pending player protected from environmental damage", victim.isCancelled() == pending);
        EntityDamageByEntityEvent direct = new EntityDamageByEntityEvent() {
            @Override public org.bukkit.entity.Entity getEntity() { return other.player; }
            @Override public org.bukkit.entity.Entity getDamager() { return player.player; }
        };
        env.listener.onDamage(direct);
        check("pending player cannot attack another entity", direct.isCancelled() == pending);
        Projectile arrow = (Projectile) Proxy.newProxyInstance(Projectile.class.getClassLoader(), new Class<?>[]{Projectile.class},
                (proxy, method, args) -> method.getName().equals("getShooter") ? player.player : defaultValue(method.getReturnType()));
        EntityDamageByEntityEvent projectile = new EntityDamageByEntityEvent() {
            @Override public org.bukkit.entity.Entity getEntity() { return other.player; }
            @Override public org.bukkit.entity.Entity getDamager() { return arrow; }
        };
        env.listener.onDamage(projectile);
        check("pending player's earlier projectile cannot damage entities", projectile.isCancelled() == pending);
        ProjectileLaunchEvent launch = new ProjectileLaunchEvent() { @Override public Projectile getEntity() { return arrow; } };
        env.listener.onProjectile(launch);
        check("pending player cannot launch projectiles", launch.isCancelled() == pending);
    }

    private record GuardCase(String name, Function<Player, Cancellable> create,
                             BiConsumer<RulesListener, Cancellable> fire) { }

    private static List<GuardCase> guardedEvents() {
        return List.of(
            new GuardCase("movement", RulesTest::move, (l,e) -> l.onMove((PlayerMoveEvent)e)),
            new GuardCase("teleport", p -> new PlayerTeleportEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onTeleport((PlayerTeleportEvent)e)),
            new GuardCase("legacy chat", p -> new AsyncPlayerChatEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onLegacyChat((AsyncPlayerChatEvent)e)),
            new GuardCase("modern Paper chat", p -> new AsyncChatEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onChat((AsyncChatEvent)e)),
            new GuardCase("block interaction", p -> new PlayerInteractEvent(){@Override public Player getPlayer(){return p;} @Override public Block getClickedBlock(){return BLOCK;}}, (l,e) -> l.onInteract((PlayerInteractEvent)e)),
            new GuardCase("entity interaction", p -> new PlayerInteractEntityEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onInteractEntity((PlayerInteractEntityEvent)e)),
            new GuardCase("armor stand manipulation", p -> new PlayerArmorStandManipulateEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onArmorStand((PlayerArmorStandManipulateEvent)e)),
            new GuardCase("block breaking", p -> new BlockBreakEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onBreak((BlockBreakEvent)e)),
            new GuardCase("block placement", p -> new BlockPlaceEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onPlace((BlockPlaceEvent)e)),
            new GuardCase("inventory opening", p -> new InventoryOpenEvent(){@Override public org.bukkit.entity.HumanEntity getPlayer(){return p;}}, (l,e) -> l.onInventoryOpen((InventoryOpenEvent)e)),
            new GuardCase("inventory clicking", p -> new InventoryClickEvent(){@Override public org.bukkit.entity.HumanEntity getWhoClicked(){return p;}}, (l,e) -> l.onInventoryClick((InventoryClickEvent)e)),
            new GuardCase("inventory dragging", p -> new InventoryDragEvent(){@Override public org.bukkit.entity.HumanEntity getWhoClicked(){return p;}}, (l,e) -> l.onInventoryDrag((InventoryDragEvent)e)),
            new GuardCase("item dropping", p -> new PlayerDropItemEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onDrop((PlayerDropItemEvent)e)),
            new GuardCase("swapping hands", p -> new PlayerSwapHandItemsEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onSwap((PlayerSwapHandItemsEvent)e)),
            new GuardCase("changing held slot", p -> new PlayerItemHeldEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onHeld((PlayerItemHeldEvent)e)),
            new GuardCase("item consumption", p -> new PlayerItemConsumeEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onConsume((PlayerItemConsumeEvent)e)),
            new GuardCase("physical book editing", p -> new PlayerEditBookEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onBookEdit((PlayerEditBookEvent)e)),
            new GuardCase("sign editing", p -> new SignChangeEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onSignChange((SignChangeEvent)e)),
            new GuardCase("sign response packets", p -> new UncheckedSignChangeEvent(p, null, Side.FRONT, List.of()), (l,e) -> l.onUncheckedSign((UncheckedSignChangeEvent)e)),
            new GuardCase("fishing", p -> new PlayerFishEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onFish((PlayerFishEvent)e)),
            new GuardCase("shearing", p -> new PlayerShearEntityEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onShear((PlayerShearEntityEvent)e)),
            new GuardCase("emptying buckets", p -> new PlayerBucketEmptyEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onBucketEmpty((PlayerBucketEmptyEvent)e)),
            new GuardCase("filling buckets", p -> new PlayerBucketFillEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onBucketFill((PlayerBucketFillEvent)e)),
            new GuardCase("entering beds", p -> new PlayerBedEnterEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onBed((PlayerBedEnterEvent)e)),
            new GuardCase("riptide", p -> new PlayerRiptideEvent(p,null,new Vector(0,0,0)), (l,e) -> l.onRiptide((PlayerRiptideEvent)e)),
            new GuardCase("entering vehicles", p -> new VehicleEnterEvent(){@Override public org.bukkit.entity.Entity getEntered(){return p;}}, (l,e) -> l.onVehicleEnter((VehicleEnterEvent)e)),
            new GuardCase("item pickup", p -> new EntityPickupItemEvent(){@Override public org.bukkit.entity.Entity getEntity(){return p;}}, (l,e) -> l.onPickup((EntityPickupItemEvent)e)),
            new GuardCase("experience pickup", p -> new PlayerPickupExperienceEvent(){@Override public Player getPlayer(){return p;}}, (l,e) -> l.onPickupExperience((PlayerPickupExperienceEvent)e)),
            new GuardCase("hunger changes", p -> new FoodLevelChangeEvent(){@Override public org.bukkit.entity.Entity getEntity(){return p;}}, (l,e) -> l.onFood((FoodLevelChangeEvent)e)),
            new GuardCase("exhaustion", p -> new EntityExhaustionEvent(){@Override public org.bukkit.entity.HumanEntity getEntity(){return p;}}, (l,e) -> l.onExhaustion((EntityExhaustionEvent)e))
        );
    }

    private static PlayerMoveEvent move(Player p) {
        return new PlayerMoveEvent() {
            @Override public Player getPlayer() { return p; }
            @Override public Location getFrom() { return new Location(null, 0, 64, 0); }
            @Override public Location getTo() { return new Location(null, 1, 64, 0); }
        };
    }
    private static PlayerCommandPreprocessEvent commandEvent(Player p, String text) {
        return new PlayerCommandPreprocessEvent() {
            @Override public Player getPlayer() { return p; }
            @Override public String getMessage() { return text; }
        };
    }

    private static void staleConnections(Path root) throws Exception {
        TestEnvironment env = new TestEnvironment(root);
        UUID id = UUID.randomUUID();
        PlayerState old = new PlayerState(env.scheduler, id, Locale.ENGLISH, true);
        PlayerState newer = new PlayerState(env.scheduler, id, Locale.GERMANY, true);
        env.rules.promptWhenReady(old.player);
        old.online = false;
        env.rules.forget(old.player);
        env.rules.promptWhenReady(newer.player);
        env.scheduler.drain();
        check("stale queued prompt cannot open an old connection", old.books.isEmpty());
        check("new connection is presented rules", newer.books.size() == 1);
        env.rules.forget(old.player); // players compare equal by UUID in this double
        command(env, newer, "agree");
        check("late quit cannot clear the new connection's presentation", env.store.hasAgreed(id));
        check("no off-owner operations in reconnect race", old.wrongThread == 0 && newer.wrongThread == 0);
    }

    private static void failedPresentationAndSave(Path root) throws Exception {
        TestEnvironment env = new TestEnvironment(root);
        PlayerState player = new PlayerState(env.scheduler, UUID.randomUUID(), Locale.ENGLISH, false);
        player.failOpen = true;
        command(env, player, "agree");
        check("agree without opening is never automatic", !env.store.hasAgreed(player.id));
        check("failed book display is reported", player.lastMessage().contains("could not be opened"));
        command(env, player, "agree");
        check("repeated agree after display failure still cannot unlock", !env.store.hasAgreed(player.id));
        player.failOpen = false;
        command(env, player); // successfully display
        Files.createDirectories(env.path);
        command(env, player, "agree");
        check("save failure leaves player gated", !env.store.hasAgreed(player.id));
        check("save failure is explained", player.lastMessage().contains("could not be saved"));
        Files.delete(env.path);
        command(env, player, "agree");
        check("player can explicitly retry after disk repair", env.store.hasAgreed(player.id));
    }

    private static void cancellationContracts() throws Exception {
        for (Method method : RulesListener.class.getDeclaredMethods()) {
            EventHandler annotation = method.getAnnotation(EventHandler.class);
            if (annotation == null || method.getName().equals("onJoin") || method.getName().equals("onClientLoaded")
                    || method.getName().equals("onQuit")) continue;
            check("gate runs before anti-cheat/GUI: " + method.getName(), annotation.priority() == EventPriority.LOWEST);
        }
        Class<?>[] guardedMenus = {
            dev.superseller.veltryx.sus.SusGui.class, dev.superseller.veltryx.sus.OffendGui.class,
            dev.superseller.veltryx.rtp.RtpGui.class, dev.superseller.veltryx.market.OrderGui.class,
            dev.superseller.veltryx.shards.ShardShopGui.class, dev.superseller.veltryx.home.HomesGui.class,
            dev.superseller.veltryx.bounty.BountyGui.class, dev.superseller.veltryx.shop.SellGui.class,
            dev.superseller.veltryx.market.AuctionGui.class, dev.superseller.veltryx.settings.SettingsGui.class,
            dev.superseller.veltryx.spawner.SpawnerShopGui.class, dev.superseller.veltryx.spawner.SpawnerLootGui.class
        };
        for (Class<?> menu : guardedMenus) {
            EventHandler annotation = menu.getMethod("onClick", InventoryClickEvent.class).getAnnotation(EventHandler.class);
            check(menu.getSimpleName() + " respects cancelled clicks", annotation != null && annotation.ignoreCancelled());
        }
        check("custom potion respects cancellation", dev.superseller.veltryx.shards.ShardPotionListener.class
                .getMethod("onConsume", PlayerItemConsumeEvent.class).getAnnotation(EventHandler.class).ignoreCancelled());
        check("price input respects cancelled chat", dev.superseller.veltryx.market.MarketPricePrompt.class
                .getMethod("onChat", AsyncPlayerChatEvent.class).getAnnotation(EventHandler.class).ignoreCancelled());
    }

    private static void command(TestEnvironment env, PlayerState player, String... args) {
        env.scheduler.owned(() -> env.command.onCommand(player.player, null, "rules", args));
    }
    private static String text(Component value) { return ((StubComponent) value).content; }
    private static void check(String name, boolean value) {
        if (value) passed++; else { failed++; System.out.println("FAIL " + name); }
    }
    private static void eq(String name, Object actual, Object expected) {
        check(name + " expected=" + expected + " actual=" + actual, Objects.equals(actual, expected));
    }
    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == int.class) return 0;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return null;
    }

    private static final class TestEnvironment {
        final Path path;
        final Scheduler scheduler = new Scheduler();
        final RuleAgreementStore store;
        final RulesService rules;
        final RulesCommand command;
        final RulesListener listener;
        TestEnvironment(Path dir) throws Exception {
            Files.createDirectories(dir);
            path = dir.resolve("rules-agreements.properties");
            Bukkit.testScheduler = scheduler;
            FakePlugin plugin = new FakePlugin(dir);
            PlatformScheduler.init(plugin);
            Messages messages = new Messages(plugin);
            messages.reload();
            store = new RuleAgreementStore(path, LOG);
            store.load();
            rules = new RulesService(store, messages, LOG);
            command = new RulesCommand(rules, messages);
            listener = new RulesListener(rules);
        }
    }
    private static final class FakePlugin extends JavaPlugin {
        final Path data;
        FakePlugin(Path data) { this.data = data; }
        @Override public java.io.File getDataFolder() { return data.toFile(); }
        @Override public Logger getLogger() { return LOG; }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(RESOURCES.resolve(name)); } catch (Exception ex) { return null; }
        }
    }
    private static final class Scheduler implements BukkitScheduler {
        final Deque<Runnable> tasks = new ArrayDeque<>();
        boolean inOwner;
        private BukkitTask add(Runnable task) { tasks.addLast(task); return () -> { }; }
        public BukkitTask runTask(Plugin plugin, Runnable task) { return add(task); }
        public BukkitTask runTaskAsynchronously(Plugin plugin, Runnable task) { return add(task); }
        public BukkitTask runTaskLater(Plugin plugin, Runnable task, long delay) { return add(task); }
        public BukkitTask runTaskTimer(Plugin plugin, Runnable task, long delay, long period) { return add(task); }
        void owned(Runnable task) {
            boolean previous = inOwner;
            inOwner = true;
            try { task.run(); } finally { inOwner = previous; }
        }
        void drain() {
            int count = 0;
            while (!tasks.isEmpty()) {
                if (++count > 10_000) throw new IllegalStateException("scheduler loop");
                owned(tasks.removeFirst());
            }
        }
    }
    private static final class TestSender implements CommandSender {
        final List<String> messages = new ArrayList<>();
        public void sendMessage(Component c) { messages.add(text(c)); }
        public boolean hasPermission(String name) { return true; }
        public String getName() { return "console"; }
        String last() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
    }
    private static final class PlayerState implements InvocationHandler {
        final UUID id;
        final Scheduler scheduler;
        final Locale locale;
        final boolean returning;
        final Player player;
        final List<Book> books = new ArrayList<>();
        final List<String> messages = new ArrayList<>();
        boolean online = true, riding, failOpen;
        int closed, leftVehicle, wrongThread, inventoryAccesses;
        PlayerState(Scheduler scheduler, UUID id, Locale locale, boolean returning) {
            this.scheduler = scheduler; this.id = id; this.locale = locale; this.returning = returning;
            this.player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        }
        Book lastBook() { return books.isEmpty() ? null : books.get(books.size() - 1); }
        String lastMessage() { return messages.isEmpty() ? "" : messages.get(messages.size() - 1); }
        void requireOwner() { if (!scheduler.inOwner) { wrongThread++; throw new IllegalStateException("wrong owner"); } }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "getName" -> "Player";
                case "isOnline" -> online;
                case "isOp", "hasPermission" -> true;
                case "hasPlayedBefore" -> returning;
                case "locale" -> { requireOwner(); yield locale; }
                case "openBook" -> {
                    requireOwner();
                    if (failOpen) throw new IllegalStateException("injected book failure");
                    books.add((Book) args[0]); yield null;
                }
                case "closeInventory" -> { requireOwner(); closed++; yield null; }
                case "isInsideVehicle" -> { requireOwner(); yield riding; }
                case "leaveVehicle" -> { requireOwner(); leftVehicle++; riding = false; yield true; }
                case "getInventory" -> { inventoryAccesses++; throw new AssertionError("rules must not access inventory"); }
                case "sendMessage" -> { requireOwner(); messages.add(text((Component) args[0])); yield null; }
                case "equals" -> args[0] instanceof Player p && id.equals(p.getUniqueId());
                case "hashCode" -> id.hashCode();
                default -> defaultValue(method.getReturnType());
            };
        }
    }
}
