package dev.superseller.veltryx.rtp;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.rules.RuleAgreementStore;
import dev.superseller.veltryx.rules.RulesListener;
import dev.superseller.veltryx.rules.RulesService;
import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler;
import io.papermc.paper.threadedregions.scheduler.RegionScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.persistence.StubPersistentDataContainer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Separate global, player and target queues; scheduling doubles, not a live Folia server. */
public final class FoliaRtpTest {
    private static final ThreadLocal<String> OWNER = new ThreadLocal<>();
    private static int passed;

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("folia-rtp-");
        try {
            PluginDouble plugin = new PluginDouble(dir);
            Global global = new Global();
            Regions regions = new Regions();
            Bukkit.testGlobal = global;
            Bukkit.testRegion = regions;
            Bukkit.testChunkOwnership = (x, z) -> "region".equals(OWNER.get());
            Bukkit.testFallback = null;
            PlatformScheduler.init(plugin);
            Messages messages = new Messages(plugin); messages.reload();
            check("Folia marker is detected", PlatformScheduler.isFolia());
            successfulCave(messages, global, regions);
            allDestinations(messages, global, regions);
            constrainedBorders(messages, global, regions);
            changedCave(messages, global, regions);
            exhaustedAttempts(messages, global, regions);
            failedChunkRetries(messages, global, regions);
            unloadedChunkRace(messages, global, regions);
            movingBorders(messages, global, regions);
            borderAndSchedulerFailure(messages, global, regions);
            failedTeleport(messages, global, regions);
            retiredAndQuit(messages, global, regions);
            firstJoin(messages, global, regions, dir);
            interruptedFirstJoin(messages, global, regions);
            lateFirstCompletion(messages, global, regions);
            failedFirstJoin(messages, global, regions);
            check("global border tasks actually ran", global.calls > 0);
            check("no global or target-region tasks remain", global.queue.isEmpty() && regions.queue.isEmpty());
        } finally {
            Bukkit.testGlobal = null; Bukkit.testRegion = null; Bukkit.testChunkOwnership = null; Bukkit.testWorlds = List.of();
            try (var paths = Files.walk(dir)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) { }
                });
            }
        }
        System.out.println("Folia RTP scheduling and search doubles: " + passed + " passed.");
    }

    private static void successfulCave(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.cave(); Viewer player = new Viewer();
        RtpService service = service(messages, world, 2, 60);
        on("player", () -> service.start(player.player, "caves"));
        check("border planning is deferred to global owner before loading", global.queue.size() == 1 && world.loads.isEmpty());
        check("no block access from the player thread", world.blockReads == 0);
        on("player", () -> service.start(player.player, "caves"));
        check("concurrent RTP is refused", player.hasMessage("already in progress") && world.loads.isEmpty());
        global.runNext();
        check("planning does not load chunks from global", world.loads.isEmpty() && player.tasks.queue.size() == 1);
        player.tasks.runNext();
        eq("one asynchronous chunk requested on the player owner", world.loads.size(), 1);
        world.complete(0);
        check("chunk completion only queues target region", regions.queue.size() == 1 && world.blockReads == 0);
        regions.runNext();
        check("scan happened on the destination owner", world.blockReads > 0 && world.wrongOwner == 0);
        check("scan asks global to recheck the border", global.queue.size() == 1 && player.tasks.queue.isEmpty());
        global.runNext(); player.tasks.runNext();
        check("one second action bar is on the player owner", player.actions == 1 && player.teleports == 0);
        player.tasks.runDelayed();
        check("countdown checks the border before another chunk request", global.queue.size() == 1 && world.loads.size() == 1);
        global.runNext(); player.tasks.runNext();
        eq("after countdown the destination chunk is asynchronously requested again", world.loads.size(), 2);
        world.complete(1); regions.runNext();
        check("revalidation does not teleport from the region thread", player.teleports == 0 && global.queue.size() == 1);
        global.runNext(); player.tasks.runNext();
        check("teleport begins on the player owner", player.teleports == 1 && player.destination.getBlockY() == 21);
        check("success is not announced before teleport completion", !player.hasMessage("Teleported to"));
        player.teleportResult.complete(true);
        check("completion callback does not message the player directly", !player.hasMessage("Teleported to"));
        player.tasks.runNext();
        check("successful result is announced on the player owner", player.hasMessage("Teleported to"));
        check("cooldown remains after success", service.cooldownLeft(player.player) > 0);
        check("all player, border and block operations were on their owners", player.wrongOwner == 0 && world.wrongOwner == 0);
        service.shutdown();
    }

    private static void unloadedChunkRace(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.solid(); Viewer player = new Viewer();
        RtpService service = service(messages, world, 1, 60);
        startLoad(service, player, "overworld", global);
        world.chunkLoaded = false; world.complete(0); regions.runNext();
        check("unloaded queued scan reloads on the destination owner", world.loads.size() == 2 && world.blockReads == 0);
        world.chunkLoaded = true;
        on("region", () -> world.complete(1));
        check("owner-thread completion inspects without another tick of chunk lifetime", regions.queue.isEmpty()
                && world.blockReads > 0 && global.queue.size() == 1);
        global.runNext(); player.tasks.runNext(); player.tasks.runDelayed(); global.runNext(); player.tasks.runNext();
        world.chunkLoaded = false; world.complete(2); regions.runNext();
        check("unloaded queued recheck also reloads instead of failing", world.loads.size() == 4 && player.teleports == 0);
        world.chunkLoaded = true;
        on("region", () -> world.complete(3));
        check("owner-thread reload revalidates directly", regions.queue.isEmpty() && global.queue.size() == 1);
        global.runNext(); player.tasks.runNext();
        check("reloaded destination reaches teleport on its player owner", player.teleports == 1 && world.wrongOwner == 0);
        player.teleportResult.complete(true); player.tasks.runNext(); service.shutdown();

        WorldDouble alwaysUnloaded = WorldDouble.solid(); Viewer other = new Viewer();
        RtpService failed = service(messages, alwaysUnloaded, 1, 60);
        startLoad(failed, other, "overworld", global);
        alwaysUnloaded.chunkLoaded = false;
        for (int i = 0; i < 4; i++) { alwaysUnloaded.complete(i); regions.runNext(); }
        other.tasks.runNext(); other.tasks.runNext();
        check("repeated unload races are bounded and fail safely", alwaysUnloaded.loads.size() == 4
                && alwaysUnloaded.blockReads == 0 && other.teleports == 0 && other.hasMessage("Could not find")
                && failed.cooldownLeft(other.player) == 0);
        failed.shutdown();
    }

    private static void allDestinations(Messages messages, Global global, Regions regions) {
        for (String destination : List.of("overworld", "caves", "nether", "end")) {
            WorldDouble world = destination.equals("caves") ? WorldDouble.cave() : WorldDouble.solid();
            world.environment = destination.equals("nether") ? World.Environment.NETHER
                    : destination.equals("end") ? World.Environment.THE_END : World.Environment.NORMAL;
            Viewer player = new Viewer(); RtpService service = service(messages, world, 1, 0);
            startLoad(service, player, destination, global);
            world.complete(0); regions.runNext(); global.runNext(); player.tasks.runNext();
            player.tasks.runDelayed(); global.runNext(); player.tasks.runNext();
            world.complete(1); regions.runNext(); global.runNext(); player.tasks.runNext();
            check(destination + " reaches a validated asynchronous teleport", player.teleports == 1 && player.destination != null);
            check(destination + " stays on player, global and destination owners", player.wrongOwner == 0 && world.wrongOwner == 0);
            player.teleportResult.complete(true); player.tasks.runNext(); service.shutdown();
        }
    }

    private static void constrainedBorders(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.solid(); world.centerX = 4000; world.centerZ = -6000; world.size = 3000;
        boolean allInside = true;
        for (int i = 0; i < 80; i++) {
            Viewer player = new Viewer(); RtpService service = service(messages, world, 1, 0, 10_000_000, 500);
            startLoad(service, player, "overworld", global);
            Location planned = world.checked.get(world.checked.size() - 1);
            allInside &= planned.getBlockX() >= 2500 && planned.getBlockX() < 5500
                    && planned.getBlockZ() >= -7500 && planned.getBlockZ() < -4500;
            service.shutdown(); world.complete(world.loads.size() - 1);
        }
        check("large-radius searches plan 80 shifted-border chunks inside the border", allInside && regions.queue.isEmpty());
        check("every loaded chunk was preceded by a matching global border check", world.uncheckedLoads == 0 && world.wrongOwner == 0);

        WorldDouble strip = WorldDouble.solid(); strip.size = 1000;
        boolean onStrip = true;
        for (int i = 0; i < 40; i++) {
            Viewer player = new Viewer(); RtpService service = service(messages, strip, 1, 0, 10_000_000, 500);
            startLoad(service, player, "overworld", global);
            Location p = strip.checked.get(strip.checked.size() - 1);
            onStrip &= p.getBlockX() == -500 || p.getBlockZ() == -500;
            service.shutdown(); strip.complete(strip.loads.size() - 1);
        }
        check("narrow minimum-distance strip does not waste attempts", onStrip && strip.loads.size() == 40);

        WorldDouble impossible = WorldDouble.solid(); impossible.size = 500;
        Viewer player = new Viewer(); RtpService service = service(messages, impossible, 25, 60, 10_000_000, 500);
        on("player", () -> service.start(player.player, "overworld")); global.runNext(); player.tasks.runNext();
        check("impossible border/minimum fails without loading a chunk", impossible.loads.isEmpty() && player.hasMessage("Could not find"));
        check("impossible configuration refunds cooldown", service.cooldownLeft(player.player) == 0);
        service.shutdown();
    }

    private static void changedCave(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.cave(); Viewer player = new Viewer(); RtpService service = service(messages, world, 1, 60);
        startLoad(service, player, "caves", global);
        toReload(world, player, global, regions);
        world.set(21, Material.WATER); world.complete(1); regions.runNext();
        check("changed cave terrain is never teleported to", player.teleports == 0);
        player.tasks.runNext();
        check("invalidated destination reports failure", player.hasMessage("Could not find"));
        eq("failed teleport refunds cooldown", service.cooldownLeft(player.player), 0L);
        startLoad(service, player, "caves", global);
        eq("a new search can start after failure", world.loads.size(), 3);
        service.shutdown(); world.complete(2);
        check("shutdown ignores late chunk completions", regions.queue.isEmpty());
    }

    private static void exhaustedAttempts(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.solid(); Viewer player = new Viewer(); RtpService service = service(messages, world, 2, 60);
        startLoad(service, player, "caves", global);
        world.complete(0); regions.runNext(); player.tasks.runNext(); global.runNext(); player.tasks.runNext();
        eq("unsafe chunk causes exactly one retry", world.loads.size(), 2);
        world.complete(1); regions.runNext(); player.tasks.runNext(); player.tasks.runNext();
        check("bounded search reports no valid caves", player.hasMessage("Could not find") && player.teleports == 0);
        check("failed search refunds cooldown and keeps region ownership", service.cooldownLeft(player.player) == 0
                && world.wrongOwner == 0 && player.wrongOwner == 0);
        service.shutdown();
    }

    private static void failedChunkRetries(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.cave(); Viewer player = new Viewer(); RtpService service = service(messages, world, 2, 0);
        startLoad(service, player, "caves", global);
        world.loads.get(0).completeExceptionally(new IllegalStateException("simulated load failure"));
        check("failed chunk callback touches no blocks or players", world.blockReads == 0 && regions.queue.isEmpty() && player.tasks.queue.size() == 1);
        player.tasks.runNext(); global.runNext(); player.tasks.runNext();
        eq("failed chunk is retried from the player owner", world.loads.size(), 2);
        world.complete(1); regions.runNext(); global.runNext(); player.tasks.runNext();
        check("a later safe chunk starts countdown", player.actions == 1 && player.wrongOwner == 0);
        service.shutdown(); player.tasks.runDelayed();
        check("shutdown cancels a pending countdown", world.loads.size() == 2 && player.teleports == 0);
    }

    private static void movingBorders(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.cave(); Viewer player = new Viewer(); RtpService service = service(messages, world, 1, 60);
        startLoad(service, player, "caves", global);
        world.complete(0); regions.runNext(); global.runNext(); player.tasks.runNext();
        world.centerX = 2_000_000; world.size = 500; player.tasks.runDelayed(); global.runNext(); player.tasks.runNext();
        check("border moved during countdown prevents chunk reload and teleport", world.loads.size() == 1 && player.teleports == 0
                && player.hasMessage("Could not find") && service.cooldownLeft(player.player) == 0);
        service.shutdown();

        WorldDouble late = WorldDouble.cave(); Viewer other = new Viewer(); RtpService second = service(messages, late, 1, 0);
        startLoad(second, other, "caves", global); toReload(late, other, global, regions);
        late.complete(1); regions.runNext(); late.centerX = 2_000_000; late.size = 500; global.runNext(); other.tasks.runNext();
        check("border moved after terrain recheck prevents teleport", other.teleports == 0 && other.hasMessage("Could not find"));
        second.shutdown();

        WorldDouble changed = WorldDouble.cave(); Viewer third = new Viewer(); RtpService thirdService = service(messages, changed, 2, 0);
        startLoad(thirdService, third, "caves", global); changed.centerX = 2_000_000; changed.size = 500;
        changed.complete(0); regions.runNext(); global.runNext(); third.tasks.runNext(); global.runNext(); third.tasks.runNext();
        check("border moved while loading is refreshed before retry", changed.loads.size() == 1 && third.teleports == 0
                && third.hasMessage("Could not find"));
        thirdService.shutdown();
    }

    private static void borderAndSchedulerFailure(Messages messages, Global global, Regions regions) {
        WorldDouble border = WorldDouble.cave(); border.inside = false;
        Viewer player = new Viewer(); RtpService service = service(messages, border, 1, 0);
        on("player", () -> service.start(player.player, "overworld")); global.runNext(); player.tasks.runNext(); player.tasks.runNext();
        check("world-border rejection never loads or scans a chunk", border.loads.isEmpty() && border.blockReads == 0 && player.hasMessage("Could not find"));
        service.shutdown();

        WorldDouble noGlobal = WorldDouble.cave(); Viewer globalPlayer = new Viewer(); RtpService globalService = service(messages, noGlobal, 1, 60);
        global.rejectNext = true; on("player", () -> globalService.start(globalPlayer.player, "caves")); globalPlayer.tasks.runNext();
        check("rejected global scheduler fails safely without a fallback", noGlobal.loads.isEmpty() && globalPlayer.hasMessage("Could not find")
                && globalService.cooldownLeft(globalPlayer.player) == 0);
        globalService.shutdown();

        WorldDouble target = WorldDouble.cave(); Viewer other = new Viewer(); RtpService second = service(messages, target, 1, 0);
        startLoad(second, other, "caves", global); regions.rejectNext = true; target.complete(0);
        check("rejected region task never reads blocks", target.blockReads == 0);
        other.tasks.runNext();
        check("rejected region task reports failure on player", other.hasMessage("Could not find") && other.wrongOwner == 0);
        second.shutdown();

        WorldDouble delay = WorldDouble.cave(); Viewer third = new Viewer(); third.tasks.rejectDelayed = true;
        RtpService thirdService = service(messages, delay, 1, 0); startLoad(thirdService, third, "caves", global);
        delay.complete(0); regions.runNext(); global.runNext(); third.tasks.runNext(); third.tasks.runNext();
        check("rejected delayed task fails safely", third.teleports == 0 && third.hasMessage("Could not find"));
        thirdService.shutdown();
    }

    private static void failedTeleport(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.cave(); Viewer player = new Viewer(); RtpService service = service(messages, world, 1, 60);
        startLoad(service, player, "caves", global); toReload(world, player, global, regions);
        world.complete(1); regions.runNext(); global.runNext(); player.tasks.runNext();
        player.teleportResult.complete(false); player.tasks.runNext();
        check("failed async teleport has no false success message", player.hasMessage("Could not find") && !player.hasMessage("Teleported to"));
        eq("failed async teleport refunds cooldown", service.cooldownLeft(player.player), 0L);
        service.shutdown();
    }

    private static void retiredAndQuit(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.cave(); Viewer player = new Viewer(); RtpService service = service(messages, world, 1, 60);
        startLoad(service, player, "caves", global); world.complete(0); regions.runNext(); global.runNext();
        player.tasks.retireNext();
        startLoad(service, player, "caves", global);
        eq("retired player task releases the search", world.loads.size(), 2);
        on("player", () -> service.onQuit(new PlayerQuitEvent() { @Override public Player getPlayer() { return player.player; } }));
        world.complete(1);
        check("quit ignores an in-flight chunk result", regions.queue.isEmpty() && player.tasks.queue.isEmpty());
        startLoad(service, player, "caves", global);
        eq("quit search does not leave an active guard or cooldown", world.loads.size(), 3);
        service.shutdown(); world.complete(2);

        WorldDouble delayed = WorldDouble.cave(); Viewer other = new Viewer(); RtpService delayedService = service(messages, delayed, 1, 60);
        startLoad(delayedService, other, "caves", global);
        delayed.complete(0); regions.runNext(); global.runNext(); other.tasks.runNext();
        other.tasks.retireDelayed();
        check("retired countdown refunds its cooldown without a quit event", delayedService.cooldownLeft(other.player) == 0);
        startLoad(delayedService, other, "caves", global);
        eq("retired countdown cannot leave RTP stuck in progress", delayed.loads.size(), 2);
        delayedService.shutdown(); delayed.complete(1);
    }

    private static void firstJoin(Messages messages, Global global, Regions regions, Path dir) {
        RuleAgreementStore store = new RuleAgreementStore(dir.resolve("rtp-rules.properties"), Logger.getLogger("folia-rtp-test"));
        store.load();
        RulesService rules = new RulesService(store, messages, Logger.getLogger("folia-rtp-test"), RtpService::pendingFirstRtp);
        WorldDouble world = WorldDouble.solid(); RtpService service = service(messages, world, 1, 60, rules::promptWhenReady);
        Viewer returning = new Viewer();
        on("player", () -> service.onJoin(join(returning.player)));
        check("returning player without pending marker is not moved", returning.tasks.queue.isEmpty() && world.loads.isEmpty());

        Viewer newcomer = new Viewer(UUID.randomUUID(), false, new StubPersistentDataContainer());
        on("player", () -> service.onJoin(join(newcomer.player)));
        check("first login records a persistent pending teleport", pending(newcomer) && newcomer.tasks.queue.size() == 1);
        on("player", () -> { rules.open(newcomer.player, null); rules.agree(newcomer.player); });
        check("newcomer cannot open or accept rules while the first RTP is pending", newcomer.books == 0
                && rules.needsAgreement(newcomer.player) && newcomer.hasMessage("still pending"));
        newcomer.tasks.runNext();
        check("first-login search starts before the client or rules are ready", global.queue.size() == 1);
        global.runNext(); newcomer.tasks.runNext();
        world.complete(0); regions.runNext(); global.runNext(); newcomer.tasks.runNext();
        check("first-login RTP has no countdown", newcomer.actions == 0 && global.queue.size() == 1);
        global.runNext(); newcomer.tasks.runNext(); world.complete(1); regions.runNext(); global.runNext(); newcomer.tasks.runNext();
        check("safe destination waits for client readiness", newcomer.teleports == 0 && pending(newcomer));
        on("player", () -> service.onClientLoaded(loaded(newcomer.player)));
        global.runNext(); newcomer.tasks.runNext();
        eq("client readiness triggers a fresh chunk and border recheck", world.loads.size(), 3);
        world.complete(2); regions.runNext(); global.runNext(); newcomer.tasks.runNext();
        check("first-login teleport runs on player owner without cooldown", newcomer.teleports == 1
                && newcomer.destination != null && service.cooldownLeft(newcomer.player) == 0);

        RulesListener gate = new RulesListener(rules, service::permitFirstJoinTeleport);
        PlayerTeleportEvent wrongCause = teleport(newcomer.player, newcomer.destination, PlayerTeleportEvent.TeleportCause.COMMAND);
        PlayerTeleportEvent wrongPlace = teleport(newcomer.player, newcomer.destination.clone().add(1, 0, 0), PlayerTeleportEvent.TeleportCause.PLUGIN);
        Viewer stranger = new Viewer();
        PlayerTeleportEvent wrongPlayer = teleport(stranger.player, newcomer.destination, PlayerTeleportEvent.TeleportCause.PLUGIN);
        on("player", () -> { gate.onTeleport(wrongCause); gate.onTeleport(wrongPlace); gate.onTeleport(wrongPlayer); });
        check("rules gate rejects other causes, destinations and players", wrongCause.isCancelled() && wrongPlace.isCancelled() && wrongPlayer.isCancelled());
        PlayerCommandPreprocessEvent command = new PlayerCommandPreprocessEvent() {
            @Override public Player getPlayer() { return newcomer.player; }
            @Override public String getMessage() { return "/kill"; }
        };
        on("player", () -> gate.onCommand(command));
        check("first RTP does not unlock other gameplay", command.isCancelled() && rules.needsAgreement(newcomer.player));
        newcomer.tasks.runNext(); // deliver the rules reminder on the player owner
        PlayerTeleportEvent correct = teleport(newcomer.player, newcomer.destination.clone(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        on("player", () -> gate.onTeleport(correct));
        check("exact automatic teleport is allowed before agreement", !correct.isCancelled());
        PlayerTeleportEvent replay = teleport(newcomer.player, newcomer.destination.clone(), PlayerTeleportEvent.TeleportCause.PLUGIN);
        on("player", () -> gate.onTeleport(replay));
        check("rules exception is one-shot", replay.isCancelled());
        newcomer.teleportResult.complete(true); newcomer.tasks.runNext();
        check("successful first teleport clears its persistent marker on the player owner", !pending(newcomer) && newcomer.hasMessage("Teleported to"));
        check("rules are still required afterwards", rules.needsAgreement(newcomer.player));
        check("rules prompt is scheduled only after successful first teleport", newcomer.books == 0 && newcomer.tasks.queue.size() == 1);
        newcomer.tasks.runNext();
        check("rules book opens on the player owner after first teleport", newcomer.books == 1 && rules.needsAgreement(newcomer.player));
        Viewer nextLogin = new Viewer(newcomer.id, true, newcomer.data);
        on("player", () -> service.onJoin(join(nextLogin.player)));
        check("success is not repeated on a later login", nextLogin.tasks.queue.isEmpty());
        check("first-login search respected all owners", newcomer.wrongOwner == 0 && world.wrongOwner == 0);
        service.shutdown(); store.close();
    }

    private static void interruptedFirstJoin(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.solid(); RtpService service = service(messages, world, 1, 60);
        Viewer old = new Viewer(UUID.randomUUID(), false, new StubPersistentDataContainer());
        on("player", () -> service.onJoin(join(old.player))); old.tasks.runNext(); global.runNext(); old.tasks.runNext();
        on("player", () -> service.onQuit(quit(old.player))); old.online = false; world.complete(0);
        check("disconnect abandons work but keeps the pending marker", pending(old) && regions.queue.isEmpty());
        Viewer again = new Viewer(old.id, true, old.data);
        on("player", () -> { service.onJoin(join(again.player)); service.onClientLoaded(loaded(again.player)); });
        again.tasks.runNext(); global.runNext(); again.tasks.runNext();
        on("player", () -> service.onQuit(quit(old.player)));
        world.complete(1); regions.runNext(); global.runNext(); again.tasks.runNext();
        global.runNext(); again.tasks.runNext(); world.complete(2); regions.runNext(); global.runNext(); again.tasks.runNext();
        check("returning pending player is retried and a late old quit cannot cancel it", again.teleports == 1 && pending(again));
        again.teleportResult.complete(true); again.tasks.runNext();
        check("retry success clears the original persistent marker", !pending(again) && again.wrongOwner == 0);
        service.shutdown();
    }

    private static void lateFirstCompletion(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.solid();
        var completed = new java.util.concurrent.atomic.AtomicInteger();
        RtpService service = service(messages, world, 1, 60, player -> completed.incrementAndGet());
        Viewer old = new Viewer(UUID.randomUUID(), false, new StubPersistentDataContainer());
        on("player", () -> { service.onJoin(join(old.player)); service.onClientLoaded(loaded(old.player)); });
        old.tasks.runNext(); global.runNext(); old.tasks.runNext();
        world.complete(0); regions.runNext(); global.runNext(); old.tasks.runNext();
        global.runNext(); old.tasks.runNext(); world.complete(1); regions.runNext(); global.runNext(); old.tasks.runNext();
        check("old connection starts its first teleport", old.teleports == 1);
        old.teleportResult.complete(true); // completion is queued, but has not reached its player owner
        Viewer newer = new Viewer(old.id, true, old.data);
        on("player", () -> { service.onJoin(join(newer.player)); service.onClientLoaded(loaded(newer.player)); });
        // Paper's isOnline() is UUID-based, so an old player object may still
        // report online after the replacement connection has joined.
        old.tasks.runNext();
        check("late old completion cannot clear a newer connection's pending marker or prompt", pending(newer)
                && newer.tasks.queue.size() == 1 && completed.get() == 0 && !old.hasMessage("Teleported to"));
        newer.tasks.runNext(); global.runNext(); newer.tasks.runNext();
        world.complete(2); regions.runNext(); global.runNext(); newer.tasks.runNext();
        global.runNext(); newer.tasks.runNext(); world.complete(3); regions.runNext(); global.runNext(); newer.tasks.runNext();
        newer.teleportResult.complete(true); newer.tasks.runNext();
        check("replacement connection alone completes and clears its pending teleport", !pending(newer)
                && completed.get() == 1 && newer.hasMessage("Teleported to") && newer.wrongOwner == 0);
        service.shutdown();
    }

    private static void failedFirstJoin(Messages messages, Global global, Regions regions) {
        WorldDouble world = WorldDouble.solid();
        RtpService rejected = service(messages, world, 1, 60);
        Viewer refused = new Viewer(UUID.randomUUID(), false, new StubPersistentDataContainer());
        refused.tasks.rejectNext = true;
        on("player", () -> rejected.onJoin(join(refused.player)));
        check("rejected first-login scheduling reports failure and retains the marker", pending(refused)
                && refused.hasMessage("retry automatically") && refused.tasks.queue.isEmpty());
        Viewer retry = new Viewer(refused.id, true, refused.data);
        on("player", () -> rejected.onJoin(join(retry.player)));
        check("a later login can retry rejected first-login scheduling", retry.tasks.queue.size() == 1);
        rejected.shutdown(); retry.tasks.runNext();

        RtpService failed = service(messages, world, 1, 60);
        Bukkit.testWorlds = List.of();
        Viewer player = new Viewer(UUID.randomUUID(), false, new StubPersistentDataContainer());
        on("player", () -> failed.onJoin(join(player.player))); player.tasks.runNext();
        check("missing Overworld reports failure and keeps the marker", pending(player) && player.hasMessage("retry automatically") && player.teleports == 0);
        failed.shutdown();
        RtpService reloaded = service(messages, world, 1, 60);
        Bukkit.testPlayers = List.of(player.player);
        reloaded.resumePendingForOnlinePlayers(); player.tasks.runNext(); player.tasks.runNext();
        global.runNext(); player.tasks.runNext(); world.complete(0); regions.runNext(); global.runNext(); player.tasks.runNext();
        global.runNext(); player.tasks.runNext(); world.complete(1); regions.runNext(); global.runNext(); player.tasks.runNext();
        check("plugin re-enable retries an online pending player without waiting for another load event", player.teleports == 1);
        player.teleportResult.complete(false); player.tasks.runNext();
        check("cancelled teleport remains pending for a later retry", pending(player) && player.hasMessage("retry automatically"));
        Bukkit.testPlayers = List.of(); reloaded.shutdown();
    }

    private static final org.bukkit.NamespacedKey PENDING = org.bukkit.NamespacedKey.fromString("veltryx:first_rtp_pending");
    private static boolean pending(Viewer viewer) { return viewer.data.has(PENDING); }
    private static PlayerJoinEvent join(Player player) { return new PlayerJoinEvent() { @Override public Player getPlayer() { return player; } }; }
    private static PlayerQuitEvent quit(Player player) { return new PlayerQuitEvent() { @Override public Player getPlayer() { return player; } }; }
    private static PlayerClientLoadedWorldEvent loaded(Player player) {
        return new PlayerClientLoadedWorldEvent() { @Override public Player getPlayer() { return player; } };
    }
    private static PlayerTeleportEvent teleport(Player player, Location destination, PlayerTeleportEvent.TeleportCause cause) {
        return new PlayerTeleportEvent() {
            @Override public Player getPlayer() { return player; }
            @Override public Location getTo() { return destination; }
            @Override public TeleportCause getCause() { return cause; }
        };
    }

    private static void startLoad(RtpService service, Viewer player, String destination, Global global) {
        on("player", () -> service.start(player.player, destination)); global.runNext(); player.tasks.runNext();
    }
    /** Finish first scan/countdown and start the reload, leaving that future pending. */
    private static void toReload(WorldDouble world, Viewer player, Global global, Regions regions) {
        world.complete(0); regions.runNext(); global.runNext(); player.tasks.runNext(); player.tasks.runDelayed();
        global.runNext(); player.tasks.runNext();
    }
    private static RtpService service(Messages messages, WorldDouble world, int attempts, int cooldown) {
        return service(messages, world, attempts, cooldown, 1000, 0);
    }
    private static RtpService service(Messages messages, WorldDouble world, int attempts, int cooldown, Consumer<Player> firstCompleted) {
        return service(messages, world, attempts, cooldown, 1000, 0, firstCompleted);
    }
    private static RtpService service(Messages messages, WorldDouble world, int attempts, int cooldown, long radius, long minDistance) {
        return service(messages, world, attempts, cooldown, radius, minDistance, player -> { });
    }
    private static RtpService service(Messages messages, WorldDouble world, int attempts, int cooldown,
                                      long radius, long minDistance, Consumer<Player> firstCompleted) {
        Bukkit.testWorlds = List.of(world.world);
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("rtp.radius", radius); yaml.set("rtp.min-distance", minDistance);
        yaml.set("rtp.max-attempts", attempts); yaml.set("rtp.countdown-seconds", 1); yaml.set("rtp.cooldown-seconds", cooldown);
        return new RtpService(new VeltryxConfig(yaml), messages, firstCompleted);
    }
    private static void on(String owner, Runnable task) {
        String old = OWNER.get(); OWNER.set(owner);
        try { task.run(); } finally { if (old == null) OWNER.remove(); else OWNER.set(old); }
    }
    private static void check(String name, boolean value) { if (!value) throw new AssertionError(name); passed++; }
    private static void eq(String name, Object value, Object expected) { check(name + " expected=" + expected + " actual=" + value, Objects.equals(value, expected)); }
    private static Object empty(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == long.class) return 0L;
        if (type == double.class) return 0d;
        if (type == float.class) return 0f;
        if (type == short.class) return (short) 0;
        if (type == byte.class) return (byte) 0;
        if (type == char.class) return '\0';
        return 0;
    }
    private static final class PluginDouble extends JavaPlugin {
        final Path dir; final Logger logger = Logger.getLogger("folia-rtp-test");
        PluginDouble(Path dir) { this.dir = dir; logger.setLevel(Level.OFF); }
        @Override public Logger getLogger() { return logger; }
        @Override public java.io.File getDataFolder() { return dir.toFile(); }
        @Override public java.io.InputStream getResource(String name) {
            try { return Files.newInputStream(Path.of("src/main/resources").resolve(name)); } catch (Exception ignored) { return null; }
        }
    }
    private static final class Task implements ScheduledTask {
        final Consumer<ScheduledTask> action; final Runnable retired; boolean cancelled;
        Task(Consumer<ScheduledTask> action, Runnable retired) { this.action = action; this.retired = retired; }
        public CancelledState cancel() { cancelled = true; return CancelledState.CANCELLED_BY_CALLER; }
        void fire() { if (!cancelled) action.accept(this); }
        void retire() { if (retired != null) retired.run(); }
    }
    private static final class Global implements GlobalRegionScheduler {
        final Deque<Task> queue = new ArrayDeque<>(); int calls; boolean rejectNext;
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> action) {
            calls++; if (rejectNext) { rejectNext = false; return null; }
            Task task = new Task(action, null); queue.add(task); return task;
        }
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> action, long delay) { return run(plugin, action); }
        public ScheduledTask runAtFixedRate(Plugin plugin, Consumer<ScheduledTask> action, long delay, long period) { return run(plugin, action); }
        void runNext() { Task task = queue.removeFirst(); on("global", task::fire); }
    }
    private static final class Regions implements RegionScheduler {
        final Deque<Task> queue = new ArrayDeque<>(); boolean rejectNext;
        public ScheduledTask run(Plugin plugin, Location location, Consumer<ScheduledTask> action) {
            if (rejectNext) { rejectNext = false; return null; }
            Task task = new Task(action, null); queue.add(task); return task;
        }
        void runNext() { Task task = queue.removeFirst(); on("region", task::fire); }
    }
    private static final class EntityTasks implements EntityScheduler {
        final Deque<Task> queue = new ArrayDeque<>(), delayed = new ArrayDeque<>(); boolean rejectNext, rejectDelayed;
        public ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> action, Runnable retired) {
            if (rejectNext) { rejectNext = false; return null; }
            Task task = new Task(action, retired); queue.add(task); return task;
        }
        public ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> action, Runnable retired, long delayTicks) {
            if (rejectDelayed) return null;
            if (delayTicks != 20) throw new AssertionError("countdown must advance once per second");
            Task task = new Task(action, retired); delayed.add(task); return task;
        }
        void runNext() { Task task = queue.removeFirst(); on("player", task::fire); }
        void runDelayed() { Task task = delayed.removeFirst(); on("player", task::fire); }
        void retireNext() { queue.removeFirst().retire(); }
        void retireDelayed() { delayed.removeFirst().retire(); }
    }
    private static final class Viewer implements InvocationHandler {
        final UUID id; final boolean returning; final StubPersistentDataContainer data;
        final EntityTasks tasks = new EntityTasks(); final List<String> messages = new ArrayList<>();
        final Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class}, this);
        CompletableFuture<Boolean> teleportResult; Location destination; int actions, teleports, books, wrongOwner;
        boolean online = true;
        Viewer() { this(UUID.randomUUID(), true, new StubPersistentDataContainer()); }
        Viewer(UUID id, boolean returning, StubPersistentDataContainer data) { this.id = id; this.returning = returning; this.data = data; }
        boolean hasMessage(String text) { return messages.stream().anyMatch(message -> message.contains(text)); }
        void requireOwner() { if (!"player".equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong player owner"); } }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getUniqueId" -> id;
                case "isOnline" -> online;
                case "hasPlayedBefore" -> { requireOwner(); yield returning; }
                case "getPersistentDataContainer" -> { requireOwner(); yield data; }
                case "getScheduler" -> tasks;
                case "sendMessage" -> { requireOwner(); for (Object value : args) if (value instanceof StubComponent c) messages.add(c.content); yield null; }
                case "sendActionBar" -> { requireOwner(); actions++; yield null; }
                case "locale" -> { requireOwner(); yield java.util.Locale.ENGLISH; }
                case "openBook" -> { requireOwner(); books++; yield null; }
                case "closeInventory" -> { requireOwner(); yield null; }
                case "isInsideVehicle" -> { requireOwner(); yield false; }
                case "teleportAsync" -> { requireOwner(); teleports++; destination = (Location) args[0]; teleportResult = new CompletableFuture<>(); yield teleportResult; }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
    private static final class WorldDouble implements InvocationHandler {
        final Map<Integer, Material> blocks = new HashMap<>(); final List<CompletableFuture<Chunk>> loads = new ArrayList<>();
        final List<Location> checked = new ArrayList<>();
        final World world = (World) Proxy.newProxyInstance(World.class.getClassLoader(), new Class<?>[]{World.class}, this);
        World.Environment environment = World.Environment.NORMAL;
        double centerX, centerZ, size = 60_000_000; boolean inside = true, chunkLoaded = true;
        int blockReads, wrongOwner, uncheckedLoads;
        final WorldBorder border = (WorldBorder) Proxy.newProxyInstance(WorldBorder.class.getClassLoader(), new Class<?>[]{WorldBorder.class},
                (proxy, method, args) -> {
                    require("global");
                    return switch (method.getName()) {
                        case "getCenter" -> new Location(world, centerX, 0, centerZ);
                        case "getSize" -> size;
                        case "isInside" -> {
                            Location p = (Location) args[0]; checked.add(p);
                            yield inside && p.getX() >= centerX - size / 2 && p.getX() < centerX + size / 2
                                    && p.getZ() >= centerZ - size / 2 && p.getZ() < centerZ + size / 2;
                        }
                        default -> empty(method.getReturnType());
                    };
                });
        static WorldDouble solid() {
            WorldDouble result = new WorldDouble(); for (int y = -64; y <= 64; y++) result.set(y, Material.STONE); return result;
        }
        static WorldDouble cave() {
            WorldDouble result = solid(); for (int y = 21; y <= 29; y++) result.set(y, Material.CAVE_AIR); return result;
        }
        void set(int y, Material type) { blocks.put(y, type); }
        void require(String owner) { if (!owner.equals(OWNER.get())) { wrongOwner++; throw new IllegalStateException("wrong owner: expected " + owner); } }
        void complete(int index) {
            Chunk chunk = (Chunk) Proxy.newProxyInstance(Chunk.class.getClassLoader(), new Class<?>[]{Chunk.class},
                    (proxy, method, args) -> empty(method.getReturnType()));
            loads.get(index).complete(chunk);
        }
        public Object invoke(Object proxy, Method method, Object[] args) {
            return switch (method.getName()) {
                case "getEnvironment" -> environment;
                case "getName" -> "world";
                case "getChunkAtAsync" -> {
                    if (!"player".equals(OWNER.get()) && !"region".equals(OWNER.get())) require("player");
                    Location p = checked.isEmpty() ? null : checked.get(checked.size() - 1);
                    if (p == null || (p.getBlockX() >> 4) != (int) args[0] || (p.getBlockZ() >> 4) != (int) args[1]) uncheckedLoads++;
                    CompletableFuture<Chunk> future = new CompletableFuture<>(); loads.add(future); yield future;
                }
                case "isChunkLoaded" -> { require("region"); yield chunkLoaded; }
                case "getWorldBorder" -> { require("global"); yield border; }
                case "getMinHeight" -> { require("region"); yield -64; }
                case "getMaxHeight" -> { require("region"); yield 320; }
                case "getHighestBlockYAt" -> {
                    require("region");
                    if (args.length != 3 || args[2] != HeightMap.WORLD_SURFACE) throw new AssertionError("wrong heightmap");
                    yield blocks.entrySet().stream().filter(e -> !e.getValue().isAir()).mapToInt(Map.Entry::getKey).max().orElse(-65);
                }
                case "getBlockAt" -> {
                    require("region"); blockReads++; int y = (int) args[1];
                    yield (Block) Proxy.newProxyInstance(Block.class.getClassLoader(), new Class<?>[]{Block.class},
                            (p, m, a) -> m.getName().equals("getType") ? blocks.getOrDefault(y, Material.AIR) : empty(m.getReturnType()));
                }
                case "equals" -> proxy == args[0];
                case "hashCode" -> System.identityHashCode(proxy);
                default -> empty(method.getReturnType());
            };
        }
    }
}
