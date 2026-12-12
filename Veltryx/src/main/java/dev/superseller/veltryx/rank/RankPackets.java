package dev.superseller.veltryx.rank;

import java.util.Collection;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/** Client-only rank display operations; these never alter a server scoreboard. */
interface RankPackets {
    void createTeam(Player viewer, RankGroup group, Collection<String> entries);
    void removeTeam(Player viewer, RankGroup group);
    void addEntry(Player viewer, RankGroup group, String entry);
    void removeEntry(Player viewer, RankGroup group, String entry);
    /** A null name restores the client's normal team-formatted tab name. */
    void tabName(Player viewer, UUID target, Component name);
}
