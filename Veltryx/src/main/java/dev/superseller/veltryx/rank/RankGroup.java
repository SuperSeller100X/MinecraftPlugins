package dev.superseller.veltryx.rank;

import java.util.List;
import net.kyori.adventure.text.Component;

/** The ordered labels for one client scoreboard team. */
record RankGroup(List<Rank> ranks) {
    RankGroup {
        ranks = List.copyOf(ranks);
        if (ranks.isEmpty() || ranks.size() > RankStore.MAX_ASSIGNED) throw new IllegalArgumentException("Invalid rank group");
    }
    static RankGroup single(Rank rank) { return new RankGroup(List.of(rank)); }
    static RankGroup fromViews(List<RankStore.View> views) {
        return new RankGroup(views.stream().map(RankStore.View::rank).toList());
    }
    Component prefix() {
        return Component.text(ranks.stream().map(rank -> "[" + rank.displayName() + "] ")
                .collect(java.util.stream.Collectors.joining()));
    }
}
