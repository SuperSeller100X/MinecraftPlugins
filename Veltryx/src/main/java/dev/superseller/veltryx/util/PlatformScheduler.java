package dev.superseller.veltryx.util;

import java.lang.reflect.Method;
import java.util.function.Consumer;
import java.util.logging.Logger;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Cross-platform task scheduling with zero compile-time dependency on
 * Paper/Folia scheduler classes. Uses Paper's entity/global schedulers when
 * available (through reflection), otherwise falls back to the classic Bukkit
 * scheduler. This lets one jar run correctly on Paper, Purpur and Folia.
 *
 * <p>Conventions:
 * <ul>
 *   <li>Entity tasks run on the player's owning region thread — required on
 *       Folia before touching a player (XP, inventory, GUI).</li>
 *   <li>Global tasks / timers run on the global region thread and must only
 *       touch shared data or files, never live world/player state.</li>
 *   <li>Async tasks run off the main thread for disk / database I/O.</li>
 * </ul>
 */
public final class PlatformScheduler {

    private static JavaPlugin plugin;
    private static Logger logger;

    private static Method entitySchedulerGet;
    private static Method entityRun;
    private static Method entityRunDelayed;
    private static Method globalSchedulerGet;
    private static Method globalRun;
    private static Method globalRunAtFixedRate;
    private static Method globalRunDelayed;
    private static Method regionSchedulerGet;
    private static Method regionRun;
    private static Method asyncSchedulerGet;
    private static Method asyncRunNow;
    private static Method paperTaskCancel;

    // Paper also exposes the region scheduler APIs; API availability is not a
    // reliable way to identify whether the server itself is Folia.
    private static boolean regionScheduling = false;
    private static boolean runningFolia = false;

    private PlatformScheduler() {
    }

    public static void init(JavaPlugin pl) {
        plugin = pl;
        logger = pl.getLogger();
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer", false, PlatformScheduler.class.getClassLoader());
            runningFolia = true;
        } catch (ClassNotFoundException | LinkageError ignored) {
            runningFolia = false;
        }
        try {
            entitySchedulerGet = Player.class.getMethod("getScheduler");
            Class<?> entityScheduler =
                    Class.forName("io.papermc.paper.threadedregions.scheduler.EntityScheduler");
            entityRun = entityScheduler.getMethod("run",
                    org.bukkit.plugin.Plugin.class, Consumer.class, Runnable.class);
            try {
                entityRunDelayed = entityScheduler.getMethod("runDelayed",
                        org.bukkit.plugin.Plugin.class, Consumer.class, Runnable.class, long.class);
            } catch (ReflectiveOperationException absent) { entityRunDelayed = null; }
        } catch (Throwable ignored) {
            entityRun = null; entityRunDelayed = null;
        }
        try {
            globalSchedulerGet = Bukkit.class.getMethod("getGlobalRegionScheduler");
            Class<?> globalScheduler =
                    Class.forName("io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler");
            globalRun = globalScheduler.getMethod("run", org.bukkit.plugin.Plugin.class, Consumer.class);
            globalRunAtFixedRate = globalScheduler.getMethod("runAtFixedRate",
                    org.bukkit.plugin.Plugin.class, Consumer.class, long.class, long.class);
            globalRunDelayed = globalScheduler.getMethod("runDelayed",
                    org.bukkit.plugin.Plugin.class, Consumer.class, long.class);
            regionScheduling = true;
        } catch (Throwable ignored) {
            globalRun = null;
            regionScheduling = false;
        }
        try {
            regionSchedulerGet = Bukkit.class.getMethod("getRegionScheduler");
            Class<?> region = Class.forName("io.papermc.paper.threadedregions.scheduler.RegionScheduler");
            regionRun = region.getMethod("run", org.bukkit.plugin.Plugin.class, Location.class, Consumer.class);
        } catch (Throwable ignored) {
            regionSchedulerGet = null;
            regionRun = null;
        }
        try {
            paperTaskCancel = Class.forName("io.papermc.paper.threadedregions.scheduler.ScheduledTask").getMethod("cancel");
        } catch (ReflectiveOperationException | LinkageError ignored) {
            paperTaskCancel = null;
        }
        try {
            asyncSchedulerGet = Bukkit.class.getMethod("getAsyncScheduler");
            Class<?> asyncScheduler =
                    Class.forName("io.papermc.paper.threadedregions.scheduler.AsyncScheduler");
            asyncRunNow = asyncScheduler.getMethod("runNow", org.bukkit.plugin.Plugin.class, Consumer.class);
        } catch (Throwable ignored) {
            asyncRunNow = null;
        }
    }

    /** True on Folia, not merely on Paper exposing Folia-compatible schedulers. */
    public static boolean isFolia() {
        return runningFolia;
    }

    /** Runs next tick on the region owning a fixed block location (not an entity). */
    public static void runForLocation(Location location, Runnable task) {
        if (regionScheduling) {
            if (regionSchedulerGet == null || regionRun == null) {
                throw new IllegalStateException("Region scheduler is unavailable");
            }
            try {
                Object scheduler = regionSchedulerGet.invoke(null);
                regionRun.invoke(scheduler, plugin, location, (Consumer<Object>) ignored -> task.run());
                return;
            } catch (ReflectiveOperationException ex) {
                // Never silently run block access on Folia's global thread.
                throw new IllegalStateException("Could not schedule region task", ex);
            }
        }
        Bukkit.getScheduler().runTask(plugin, task);
    }

    /**
     * Schedule cancellable work for a fixed region. A null result means the
     * task was not accepted. Unlike a global fallback, this never runs world
     * access on the wrong thread when a region scheduler fails.
     */
    public static Cancellable tryRunForLocationCancellable(Location location, Runnable task) {
        if (regionScheduling) {
            if (regionSchedulerGet == null || regionRun == null || paperTaskCancel == null) return null;
            try {
                Object scheduled = regionRun.invoke(regionSchedulerGet.invoke(null), plugin, location,
                        (Consumer<Object>) ignored -> task.run());
                return paperCancellable(scheduled);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                logger.warning("Region scheduler unavailable: " + ex.getMessage());
                return null;
            }
        }
        try {
            org.bukkit.scheduler.BukkitTask scheduled = Bukkit.getScheduler().runTask(plugin, task);
            return scheduled == null ? null : scheduled::cancel;
        } catch (RuntimeException | LinkageError ex) {
            logger.warning("Bukkit scheduler unavailable: " + ex.getMessage());
            return null;
        }
    }

    /**
     * Schedule cancellable player-region work. The retirement callback has the
     * same restrictions as {@link #tryRunForPlayer(Player, Runnable, Runnable)}.
     * A failed Folia entity scheduler never falls back to the global thread.
     */
    public static Cancellable tryRunForPlayerCancellable(Player player, Runnable task, Runnable retired) {
        if (player == null || !player.isOnline()) return null;
        return scheduleForPlayerCancellable(player, task, retired);
    }

    /**
     * Schedule from a worker without reading player state off-thread. The
     * online check happens on the entity's region (or the Bukkit main thread).
     */
    public static Cancellable tryRunForPlayerCancellableFromAsync(Player player, Runnable task, Runnable retired) {
        if (player == null) return null;
        return scheduleForPlayerCancellable(player, () -> {
            if (player.isOnline()) task.run();
        }, retired);
    }

    private static Cancellable scheduleForPlayerCancellable(Player player, Runnable task, Runnable retired) {
        if (entityRun != null && paperTaskCancel != null) {
            try {
                Object scheduler = entitySchedulerGet.invoke(player);
                Object scheduled = entityRun.invoke(scheduler, plugin, (Consumer<Object>) ignored -> task.run(), retired);
                return paperCancellable(scheduled);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                logger.warning("Entity scheduler unavailable: " + ex.getMessage());
                if (regionScheduling) return null;
            }
        } else if (regionScheduling) return null;
        try {
            org.bukkit.scheduler.BukkitTask scheduled = Bukkit.getScheduler().runTask(plugin, task);
            return scheduled == null ? null : scheduled::cancel;
        } catch (RuntimeException | LinkageError ex) {
            logger.warning("Bukkit scheduler unavailable: " + ex.getMessage());
            return null;
        }
    }

    private static Cancellable paperCancellable(Object scheduled) {
        if (scheduled == null) return null;
        Method cancel = paperTaskCancel;
        return () -> {
            try { cancel.invoke(scheduled); }
            catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                logger.warning("Could not cancel scheduled task: " + ex.getMessage());
            }
        };
    }

    /** Runs a task on the given player's owning region thread on the next tick. */
    public static void runForPlayer(Player player, Runnable task) {
        tryRunForPlayer(player, task);
    }

    /** Schedule player work, reporting failure to callers that coalesce tasks. */
    public static boolean tryRunForPlayer(Player player, Runnable task) {
        return tryRunForPlayer(player, task, null);
    }

    /**
     * The optional callback runs if an accepted entity task is retired before
     * execution. It must only perform lightweight thread-safe cleanup: Paper
     * invokes it in critical scheduler code, not on the player's region.
     */
    public static boolean tryRunForPlayer(Player player, Runnable task, Runnable retired) {
        if (player == null || !player.isOnline()) return false;
        if (entityRun != null) {
            try {
                Object scheduler = entitySchedulerGet.invoke(player);
                // A null result means the entity was already retired; in that
                // case Paper does not invoke either callback.
                return entityRun.invoke(scheduler, plugin, (Consumer<Object>) t -> task.run(), retired) != null;
            } catch (Throwable e) {
                logger.warning("Entity scheduler failed, using Bukkit scheduler: " + e.getMessage());
            }
        }
        try {
            return Bukkit.getScheduler().runTask(plugin, task) != null;
        } catch (Throwable e) {
            logger.warning("Bukkit scheduler unavailable: " + e.getMessage());
            return false;
        }
    }

    /** Schedule delayed entity work; never fall back to a global thread on Folia. */
    public static boolean tryRunForPlayerLater(Player player, Runnable task, long delayTicks) {
        return tryRunForPlayerLater(player, task, null, delayTicks);
    }

    /** The optional retirement callback must only perform thread-safe cleanup. */
    public static boolean tryRunForPlayerLater(Player player, Runnable task, Runnable retired, long delayTicks) {
        if (player == null || !player.isOnline()) return false;
        long delay = Math.max(1L, delayTicks);
        if (entityRunDelayed != null) {
            try {
                return entityRunDelayed.invoke(entitySchedulerGet.invoke(player), plugin,
                        (Consumer<Object>) ignored -> task.run(), retired, delay) != null;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                logger.warning("Delayed entity scheduler unavailable: " + ex.getMessage());
                if (regionScheduling) return false;
            }
        } else if (regionScheduling) return false;
        try { return Bukkit.getScheduler().runTaskLater(plugin, task, delay) != null; }
        catch (RuntimeException | LinkageError ex) {
            logger.warning("Delayed Bukkit scheduler unavailable: " + ex.getMessage());
            return false;
        }
    }

    /**
     * Schedule cancellable work that only reads global data, or return null if
     * it could not be scheduled. Never silently fall back on Folia when its
     * global scheduler is unavailable.
     */
    public static Cancellable tryRunGlobalCancellable(Runnable task) {
        if (globalRun != null && paperTaskCancel != null) {
            try {
                Object scheduled = globalRun.invoke(globalSchedulerGet.invoke(null), plugin,
                        (Consumer<Object>) ignored -> task.run());
                return paperCancellable(scheduled);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                logger.warning("Global scheduler unavailable: " + ex.getMessage());
                if (regionScheduling || runningFolia) return null;
            }
        } else if (regionScheduling || runningFolia) return null;
        try {
            org.bukkit.scheduler.BukkitTask scheduled = Bukkit.getScheduler().runTask(plugin, task);
            return scheduled == null ? null : scheduled::cancel;
        } catch (RuntimeException | LinkageError ex) {
            logger.warning("Bukkit scheduler unavailable: " + ex.getMessage());
            return null;
        }
    }

    /** Runs a task on the main/global thread on the next tick. */
    public static void runGlobal(Runnable task) {
        if (globalRun != null) {
            try {
                Object scheduler = globalSchedulerGet.invoke(null);
                globalRun.invoke(scheduler, plugin, (Consumer<Object>) t -> task.run());
                return;
            } catch (Throwable e) {
                logger.warning("Global scheduler failed, using Bukkit scheduler: " + e.getMessage());
            }
        }
        try {
            Bukkit.getScheduler().runTask(plugin, task);
        } catch (Throwable e) {
            logger.warning("Bukkit scheduler unavailable: " + e.getMessage());
        }
    }

    /** Runs a task once after a delay, safe from the global thread. */
    public static void runLater(Runnable task, long delayTicks) {
        long delay = Math.max(1L, delayTicks);
        if (globalRunDelayed != null) {
            try {
                Object scheduler = globalSchedulerGet.invoke(null);
                globalRunDelayed.invoke(scheduler, plugin, (Consumer<Object>) t -> task.run(), delay);
                return;
            } catch (Throwable e) {
                logger.warning("Delayed task failed, using Bukkit scheduler: " + e.getMessage());
            }
        }
        try {
            Bukkit.getScheduler().runTaskLater(plugin, task, delay);
        } catch (Throwable e) {
            logger.warning("Bukkit scheduler unavailable: " + e.getMessage());
        }
    }

    /** Starts a repeating task safe to run from the global thread. */
    public static void runTimer(Runnable task, long periodTicks) {
        if (globalRunAtFixedRate != null) {
            try {
                Object scheduler = globalSchedulerGet.invoke(null);
                globalRunAtFixedRate.invoke(scheduler, plugin,
                        (Consumer<Object>) t -> task.run(), Math.max(1L, periodTicks), Math.max(1L, periodTicks));
                return;
            } catch (Throwable e) {
                logger.warning("Global timer failed, using Bukkit scheduler: " + e.getMessage());
            }
        }
        try {
            Bukkit.getScheduler().runTaskTimer(plugin, task, Math.max(1L, periodTicks), Math.max(1L, periodTicks));
        } catch (Throwable e) {
            logger.warning("Bukkit scheduler unavailable: " + e.getMessage());
        }
    }

    /** A handle to a running repeating task that can be cancelled. */
    @FunctionalInterface
    public interface Cancellable {
        void cancel();
    }

    /**
     * Starts a repeating task safe to run from the global thread and returns a
     * handle that cancels it. Works on Paper, Purpur and Folia. For callers
     * that need to reject operations if scheduling fails, use the nullable
     * {@link #tryRunTimerCancellable(Runnable, long)} instead.
     */
    public static Cancellable runTimerCancellable(Runnable task, long periodTicks) {
        Cancellable scheduled = tryRunTimerCancellable(task, periodTicks);
        return scheduled != null ? scheduled : () -> { };
    }

    /** Starts a cancellable timer, or returns null if neither scheduler accepts it. */
    public static Cancellable tryRunTimerCancellable(Runnable task, long periodTicks) {
        long period = Math.max(1L, periodTicks);
        if (globalRunAtFixedRate != null) {
            try {
                // Resolve the public interface method before scheduling. Looking it up
                // on the implementation can fail after a task has already started.
                Method cancel = Class.forName("io.papermc.paper.threadedregions.scheduler.ScheduledTask")
                        .getMethod("cancel");
                Object scheduler = globalSchedulerGet.invoke(null);
                Object scheduledTask = globalRunAtFixedRate.invoke(scheduler, plugin,
                        (Consumer<Object>) t -> task.run(), period, period);
                if (scheduledTask != null) {
                    return () -> {
                        try {
                            cancel.invoke(scheduledTask);
                        } catch (Throwable e) {
                            logger.warning("Failed to cancel global task: " + e.getMessage());
                        }
                    };
                }
            } catch (Throwable e) {
                logger.warning("Global timer failed, using Bukkit scheduler: " + e.getMessage());
            }
        }
        try {
            org.bukkit.scheduler.BukkitTask bukkitTask =
                    Bukkit.getScheduler().runTaskTimer(plugin, task, period, period);
            return bukkitTask == null ? null : bukkitTask::cancel;
        } catch (Throwable e) {
            logger.warning("Bukkit scheduler unavailable: " + e.getMessage());
            return null;
        }
    }

    /** Runs a task off the main thread (disk / database I/O). */
    public static void runAsync(Runnable task) {
        if (asyncRunNow != null) {
            try {
                Object scheduler = asyncSchedulerGet.invoke(null);
                asyncRunNow.invoke(scheduler, plugin, (Consumer<Object>) t -> task.run());
                return;
            } catch (Throwable e) {
                logger.warning("Async scheduler failed, using Bukkit scheduler: " + e.getMessage());
            }
        }
        try {
            Bukkit.getScheduler().runTaskAsynchronously(plugin, task);
        } catch (Throwable e) {
            // Last resort: run inline so data is never silently lost.
            task.run();
        }
    }
}
