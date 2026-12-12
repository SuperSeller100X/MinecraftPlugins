package dev.superseller.veltryx.rtp;

import java.util.ArrayList;
import java.util.List;
import java.util.random.RandomGenerator;

/**
 * Integer columns inside both the configured origin-centred square and a
 * world-border snapshot, excluding the configured origin-centred inner square.
 * Sampling disjoint rectangles by area avoids wasting attempts on the border
 * or on the minimum-distance exclusion, even when only a narrow strip remains.
 */
final class RtpSearchArea {
    static final long WORLD_LIMIT = 29_999_984L;

    record Point(int x, int z) { }
    private record Rectangle(long minX, long maxX, long minZ, long maxZ, long widthZ, long count) { }

    private final long minX, maxX, minZ, maxZ, minDistance, count;
    private final List<Rectangle> rectangles;

    private RtpSearchArea(long minX, long maxX, long minZ, long maxZ, long minDistance,
                          List<Rectangle> rectangles, long count) {
        this.minX = minX; this.maxX = maxX; this.minZ = minZ; this.maxZ = maxZ;
        this.minDistance = minDistance; this.rectangles = List.copyOf(rectangles); this.count = count;
    }

    /**
     * Return null when no full block column fits. Border size is its side
     * length, not a radius. Requiring the whole block within the border gives
     * a centred player's hitbox room instead of placing it on the edge.
     */
    static RtpSearchArea create(long requestedRadius, long requestedMinDistance,
                                double centerX, double centerZ, double borderSize) {
        if (requestedRadius < 0 || requestedMinDistance < 0 || !Double.isFinite(centerX)
                || !Double.isFinite(centerZ) || !Double.isFinite(borderSize) || borderSize <= 0) return null;
        long radius = Math.min(WORLD_LIMIT, requestedRadius);
        long minDistance = Math.min(WORLD_LIMIT + 1, requestedMinDistance);
        double half = borderSize / 2.0;
        // The server itself also clamps borders at +/- WORLD_LIMIT. Each
        // accepted integer x represents the entire block [x, x+1].
        double left = Math.max(-radius, Math.max(-WORLD_LIMIT, centerX - half));
        double right = Math.min(radius, Math.min(WORLD_LIMIT, centerX + half) - 1.0);
        double front = Math.max(-radius, Math.max(-WORLD_LIMIT, centerZ - half));
        double back = Math.min(radius, Math.min(WORLD_LIMIT, centerZ + half) - 1.0);
        if (left > right || front > back) return null;
        long minX = (long) Math.ceil(left), maxX = (long) Math.floor(right);
        long minZ = (long) Math.ceil(front), maxZ = (long) Math.floor(back);
        if (minX > maxX || minZ > maxZ) return null;

        List<Rectangle> pieces = new ArrayList<>(4);
        if (minDistance == 0) {
            add(pieces, minX, maxX, minZ, maxZ);
        } else {
            // Left/right span all z. Top/bottom span only the middle x strip;
            // the four rectangles therefore do not overlap or bias sampling.
            add(pieces, minX, Math.min(maxX, -minDistance), minZ, maxZ);
            add(pieces, Math.max(minX, minDistance), maxX, minZ, maxZ);
            long middleMinX = Math.max(minX, 1 - minDistance);
            long middleMaxX = Math.min(maxX, minDistance - 1);
            add(pieces, middleMinX, middleMaxX, minZ, Math.min(maxZ, -minDistance));
            add(pieces, middleMinX, middleMaxX, Math.max(minZ, minDistance), maxZ);
        }
        long count = 0;
        for (Rectangle piece : pieces) count += piece.count();
        return count == 0 ? null : new RtpSearchArea(minX, maxX, minZ, maxZ, minDistance, pieces, count);
    }

    private static void add(List<Rectangle> pieces, long minX, long maxX, long minZ, long maxZ) {
        if (minX > maxX || minZ > maxZ) return;
        long widthZ = maxZ - minZ + 1;
        // Both dimensions are at most 59,999,968, so the product fits in a long.
        pieces.add(new Rectangle(minX, maxX, minZ, maxZ, widthZ, (maxX - minX + 1) * widthZ));
    }

    boolean contains(int x, int z) {
        return x >= minX && x <= maxX && z >= minZ && z <= maxZ
                && (Math.abs((long) x) >= minDistance || Math.abs((long) z) >= minDistance);
    }

    Point choose(RandomGenerator random) {
        long index = random.nextLong(count);
        for (Rectangle piece : rectangles) {
            if (index < piece.count()) {
                return new Point((int) (piece.minX() + index / piece.widthZ()),
                        (int) (piece.minZ() + index % piece.widthZ()));
            }
            index -= piece.count();
        }
        throw new AssertionError("RTP search area count mismatch");
    }
}
