package dev.superseller.veltryx.rank;

import java.util.Collection;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;

/** Client-only rank display operations; these never alter a server scoreboard. */
interface RankPackets {
    void createTeam(Player viewer, Rank rank, Collection<String> entries);
    void removeTeam(Player viewer, Rank rank);
    void addEntry(Player viewer, Rank rank, String entry);
    void removeEntry(Player viewer, Rank rank, String entry);
    /** A null name restores the client's normal team-formatted tab name. */
    void tabName(Player viewer, UUID target, Component name);
}
