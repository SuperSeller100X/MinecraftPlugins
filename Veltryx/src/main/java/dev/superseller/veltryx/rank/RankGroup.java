package dev.superseller.veltryx.rank;

import java.util.Objects;
import net.kyori.adventure.text.Component;

/** Exactly one label per client scoreboard team. */
record RankGroup(Rank rank) {
    RankGroup { Objects.requireNonNull(rank, "rank"); }
    static RankGroup single(Rank rank) { return new RankGroup(rank); }
    Component prefix() { return RankBadge.prefix(rank); }
}
