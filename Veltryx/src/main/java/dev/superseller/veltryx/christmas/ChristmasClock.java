package dev.superseller.veltryx.christmas;

import java.time.Clock;
import java.time.LocalDate;
import java.time.Month;
import java.time.ZoneId;
import java.util.Objects;

/** Real calendar dates in Germany, independent of Minecraft ticks or world time. */
public final class ChristmasClock {
    public static final ZoneId ZONE = ZoneId.of("Europe/Berlin");
    private final Clock clock;

    public ChristmasClock() { this(Clock.systemUTC()); }
    public ChristmasClock(Clock clock) { this.clock = Objects.requireNonNull(clock, "clock"); }
    public LocalDate today() { return LocalDate.now(clock.withZone(ZONE)); }
    /** December 25 remains open only to catch up the December 24 door. */
    public boolean adventOpen() { LocalDate date = today(); return date.getMonth() == Month.DECEMBER && date.getDayOfMonth() <= 25; }
    public boolean eventActive() { return today().getMonth() == Month.DECEMBER; }
    public java.time.Instant instant() { return clock.instant(); }
}
