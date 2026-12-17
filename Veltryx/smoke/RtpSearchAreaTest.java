package dev.superseller.veltryx.rtp;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/** Pure geometry and sampling checks, including small and shifted borders. */
public final class RtpSearchAreaTest {
    private static int passed;

    public static void main(String[] args) {
        Random random = new Random(20261107);
        RtpSearchArea normal = RtpSearchArea.create(10_000_000, 500, 0, 0, 10_000);
        check("ordinary border leaves an eligible area", normal != null);
        boolean allInside = true, distant = true;
        for (int i = 0; i < 100_000; i++) {
            var p = normal.choose(random);
            allInside &= p.x() >= -5000 && p.x() < 5000 && p.z() >= -5000 && p.z() < 5000;
            distant &= Math.abs(p.x()) >= 500 || Math.abs(p.z()) >= 500;
        }
        check("large configured radius samples entirely inside a small border", allInside);
        check("minimum distance is enforced without rejection sampling", distant);

        // At the default minimum, this border admits only its west and north
        // one-block strips. Random rejection of the inner square is ineffective.
        RtpSearchArea strip = RtpSearchArea.create(10_000_000, 500, 0, 0, 1000);
        boolean validStrip = true, west = false, north = false;
        for (int i = 0; i < 20_000; i++) {
            var p = strip.choose(random);
            validStrip &= strip.contains(p.x(), p.z()) && (p.x() == -500 || p.z() == -500);
            west |= p.x() == -500 && p.z() > -500;
            north |= p.z() == -500 && p.x() > -500;
        }
        check("thin eligible strips are sampled directly", validStrip && west && north);
        check("minimum distance larger than the border is detected", RtpSearchArea.create(10_000_000, 501, 0, 0, 1000) == null);
        check("Nether radius smaller than its minimum is detected", RtpSearchArea.create(125, 500, 0, 0, 60_000_000) == null);
        check("disjoint radius and border is detected", RtpSearchArea.create(1000, 0, 10_000, 0, 1000) == null);
        check("huge minimum cannot overflow", RtpSearchArea.create(Long.MAX_VALUE, Long.MAX_VALUE, 0, 0, 60_000_000) == null);
        check("non-finite or empty borders are rejected", RtpSearchArea.create(1000, 0, Double.NaN, 0, 1000) == null
                && RtpSearchArea.create(1000, 0, 0, 0, 0) == null);

        RtpSearchArea shifted = RtpSearchArea.create(10_000_000, 500, 4000, -6000, 3000);
        boolean shiftedInside = true;
        for (int i = 0; i < 10_000; i++) {
            var p = shifted.choose(random);
            shiftedInside &= p.x() >= 2500 && p.x() < 5500 && p.z() >= -7500 && p.z() < -4500;
        }
        check("shifted border uses its center and full side length", shiftedInside);
        RtpSearchArea fractional = RtpSearchArea.create(1000, 0, 100.25, -45.75, 3.5);
        check("fractional border includes only whole blocks", fractional != null
                && fractional.contains(99, -47) && fractional.contains(101, -45)
                && !fractional.contains(98, -47) && !fractional.contains(102, -45)
                && !fractional.contains(99, -48) && !fractional.contains(99, -44));
        RtpSearchArea single = RtpSearchArea.create(1000, 0, 0.5, 0.5, 1);
        check("single full-block border remains usable", single != null
                && single.choose(random).equals(new RtpSearchArea.Point(0, 0)));
        RtpSearchArea limit = RtpSearchArea.create(Long.MAX_VALUE, 0, 0, 0, 100_000_000);
        boolean withinLimit = true;
        for (int i = 0; i < 10_000; i++) {
            var p = limit.choose(random);
            withinLimit &= p.x() >= -RtpSearchArea.WORLD_LIMIT && p.x() < RtpSearchArea.WORLD_LIMIT
                    && p.z() >= -RtpSearchArea.WORLD_LIMIT && p.z() < RtpSearchArea.WORLD_LIMIT;
        }
        check("world coordinate limit and long area arithmetic", withinLimit);

        // A tiny exhaustive oracle catches overlap, missing strips and edge
        // rounding; the sample-frequency check catches rectangle weighting bugs.
        for (int test = 0; test < 250; test++) {
            int radius = random.nextInt(13), min = random.nextInt(16), size = 1 + random.nextInt(22);
            double cx = random.nextInt(31) - 15 + random.nextInt(4) * .25;
            double cz = random.nextInt(31) - 15 + random.nextInt(4) * .25;
            var area = RtpSearchArea.create(radius, min, cx, cz, size);
            int expected = 0;
            boolean exact = true;
            for (int x = -radius; x <= radius; x++) for (int z = -radius; z <= radius; z++) {
                boolean wanted = x >= cx - size / 2.0 && x + 1 <= cx + size / 2.0
                        && z >= cz - size / 2.0 && z + 1 <= cz + size / 2.0
                        && (Math.abs(x) >= min || Math.abs(z) >= min);
                if (wanted) expected++;
                exact &= wanted == (area != null && area.contains(x, z));
            }
            if (!exact || ((area == null) != (expected == 0))) throw new AssertionError("area mismatch case " + test);
            if (area != null) for (int i = 0; i < 20; i++) {
                var p = area.choose(random);
                if (!area.contains(p.x(), p.z())) throw new AssertionError("invalid sampled coordinate");
            }
        }
        check("250 border and exclusion shapes match exhaustive integer geometry", true);
        RtpSearchArea small = RtpSearchArea.create(3, 2, .5, .5, 7);
        Map<RtpSearchArea.Point, Integer> counts = new HashMap<>();
        for (int i = 0; i < 120_000; i++) counts.merge(small.choose(random), 1, Integer::sum);
        check("all 40 eligible points are reachable", counts.size() == 40);
        check("area-weighted rectangle sampling is approximately uniform",
                counts.values().stream().allMatch(n -> n > 2600 && n < 3400));
        System.out.println("RTP border geometry and sampling: " + passed + " passed.");
    }

    private static void check(String name, boolean value) {
        if (!value) throw new AssertionError(name);
        passed++;
    }
}
