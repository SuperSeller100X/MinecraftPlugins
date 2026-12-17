package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.Proxy;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/** The Paper scheduler API alone does not imply that the server is Folia. */
public final class SchedulerDetectionTest {
    private static int passed;
    public static void main(String[] args) {
        boolean folia = Boolean.parseBoolean(args[0]);
        PlatformScheduler.init(new JavaPlugin() {
            @Override public Logger getLogger() { return Logger.getLogger("scheduler-detection"); }
        });
        check("server kind detected independently of its scheduler API", PlatformScheduler.isFolia() == folia);
        Bukkit.testFallback = null; // Both platforms must still use region-aware APIs.
        Task region = new Task(), entity = new Task();
        @SuppressWarnings("unchecked") Consumer<ScheduledTask>[] callbacks = new Consumer[2];
        Bukkit.testRegion = (plugin, location, callback) -> { callbacks[0] = callback; return region; };
        EntityScheduler entityScheduler = (plugin, callback, retired) -> { callbacks[1] = callback; return entity; };
        Player player = (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[] {Player.class},
                (proxy, method, values) -> switch (method.getName()) {
                    case "isOnline" -> true;
                    case "getScheduler" -> entityScheduler;
                    case "toString" -> "scheduler-detection-player";
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        int[] calls = {0};
        PlatformScheduler.Cancellable location = PlatformScheduler.tryRunForLocationCancellable(
                new Location(null, 1, 64, 2), () -> calls[0]++);
        PlatformScheduler.Cancellable owner = PlatformScheduler.tryRunForPlayerCancellable(player, () -> calls[0]++, null);
        check("region and player work accepted", location != null && owner != null);
        check("work is deferred to the scheduler", calls[0] == 0 && callbacks[0] != null && callbacks[1] != null);
        callbacks[0].accept(region); callbacks[1].accept(entity);
        check("both scheduled callbacks run", calls[0] == 2);
        location.cancel(); owner.cancel();
        check("both scheduled tasks are cancellable", region.cancelled && entity.cancelled);
        System.out.println("Scheduler detection " + (folia ? "Folia" : "Paper") + ": " + passed + " checks passed");
    }
    private static final class Task implements ScheduledTask {
        boolean cancelled;
        @Override public CancelledState cancel() { cancelled = true; return CancelledState.CANCELLED_BY_CALLER; }
    }
    private static void check(String message, boolean ok) {
        if (!ok) throw new AssertionError(message);
        passed++;
    }
}
