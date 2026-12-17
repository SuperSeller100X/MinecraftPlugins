package dev.superseller.veltryx.rank;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * One player's ordered display carousel. Assignment/expiry remains in RankStore;
 * this class only selects a cosmetic label and uses a monotonic clock.
 */
final class RankRotation {
    static final long DISPLAY_NANOS = TimeUnit.SECONDS.toNanos(3);

    private List<String> order = List.of();
    private String current;
    private long since;

    /** Called from player-region and async chat threads. Views must be nonempty. */
    synchronized Rank select(List<RankStore.View> views, long now) {
        if (views.isEmpty()) throw new IllegalArgumentException("No rank to display");
        List<Rank> ranks = views.stream().map(RankStore.View::rank).toList();
        List<String> nextOrder = ranks.stream().map(Rank::name).toList();
        int index = current == null ? -1 : nextOrder.indexOf(current);
        if (index < 0) {
            // If the displayed rank was removed or expired, continue with the
            // next surviving rank in the old order rather than skipping back.
            String next = null;
            int oldIndex = current == null ? -1 : order.indexOf(current);
            if (oldIndex >= 0) {
                for (int offset = 1; offset <= order.size(); offset++) {
                    String candidate = order.get((oldIndex + offset) % order.size());
                    if (nextOrder.contains(candidate)) { next = candidate; break; }
                }
            }
            current = next == null ? nextOrder.get(0) : next;
            since = now;
        } else if (nextOrder.size() == 1 || order.size() <= 1) {
            // A newly added second rank starts a fresh three-second interval.
            since = now;
        } else {
            long elapsed = now - since; // nanoTime differences also tolerate wraparound
            if (elapsed < 0) {
                // Defensive recovery from a non-monotonic injected/test clock.
                since = now;
            } else if (elapsed >= DISPLAY_NANOS) {
                long steps = elapsed / DISPLAY_NANOS;
                index = (index + (int) (steps % nextOrder.size())) % nextOrder.size();
                current = nextOrder.get(index);
                since = now - elapsed % DISPLAY_NANOS;
            }
        }
        order = nextOrder;
        return ranks.get(nextOrder.indexOf(current));
    }
}
