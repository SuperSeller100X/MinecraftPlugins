package io.papermc.paper.threadedregions.scheduler;

import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.plugin.Plugin;

/** Isolated location scheduler double; never bundled with the plugin. */
public interface RegionScheduler {
    ScheduledTask run(Plugin plugin, Location location, Consumer<ScheduledTask> task);
}
