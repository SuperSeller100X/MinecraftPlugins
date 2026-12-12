package io.papermc.paper.threadedregions.scheduler;

import java.util.function.Consumer;
import org.bukkit.plugin.Plugin;

public interface GlobalRegionScheduler {
    ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task);
    ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delay);
    ScheduledTask runAtFixedRate(Plugin plugin, Consumer<ScheduledTask> task, long delay, long period);
}
