package io.papermc.paper.threadedregions.scheduler;

import java.util.function.Consumer;
import org.bukkit.plugin.Plugin;

public interface EntityScheduler {
    ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task, Runnable retired);
    default ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, Runnable retired, long delayTicks) {
        return run(plugin, task, retired);
    }
}
