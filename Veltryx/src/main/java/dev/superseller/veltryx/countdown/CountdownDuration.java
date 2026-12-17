package dev.superseller.veltryx.countdown;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Finite, bounded durations for countdowns, independent of punishment durations. */
public final class CountdownDuration {
    public static final long INVALID = -1L;
    public static final long MAX_SECONDS = 30L * 24L * 60L * 60L;
    private static final Pattern NUMBER = Pattern.compile("[0-9]+");
    private static final Pattern PART = Pattern.compile("([0-9]+)(seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h)");

    private CountdownDuration() { }

    /** Accepts seconds, s/m/h units, combined units, or mm:ss / hh:mm:ss. */
    public static long parseSeconds(String input) {
        if (input == null || input.length() > 64) return INVALID;
        String value = input.trim().toLowerCase(Locale.ROOT);
        if (value.isEmpty()) return INVALID;
        if (value.indexOf(':') >= 0) return parseClock(value);
        if (NUMBER.matcher(value).matches()) {
            long seconds = add(0, value, 1);
            return seconds > 0 ? seconds : INVALID;
        }
        Matcher matcher = PART.matcher(value);
        int offset = 0;
        long total = 0;
        while (offset < value.length()) {
            matcher.region(offset, value.length());
            if (!matcher.lookingAt()) return INVALID;
            total = add(total, matcher.group(1), multiplier(matcher.group(2)));
            if (total < 0) return INVALID;
            offset = matcher.end();
        }
        return total > 0 ? total : INVALID;
    }

    /** Whether a separate second command argument is a supported time unit. */
    public static boolean isUnit(String input) {
        return input != null && multiplier(input.toLowerCase(Locale.ROOT)) > 0;
    }

    private static long multiplier(String unit) {
        return switch (unit) {
            case "s", "sec", "secs", "second", "seconds" -> 1L;
            case "m", "min", "mins", "minute", "minutes" -> 60L;
            case "h", "hr", "hrs", "hour", "hours" -> 3_600L;
            default -> 0L;
        };
    }

    private static long parseClock(String value) {
        String[] parts = value.split(":", -1);
        if (parts.length != 2 && parts.length != 3) return INVALID;
        for (String part : parts) if (!NUMBER.matcher(part).matches()) return INVALID;
        try {
            long last = Long.parseLong(parts[parts.length - 1]);
            if (last >= 60) return INVALID;
            long middle = Long.parseLong(parts[parts.length - 2]);
            if (parts.length == 3 && middle >= 60) return INVALID;
            long total = add(0, parts[parts.length - 2], 60);
            if (total < 0) return INVALID;
            if (parts.length == 3) total = add(total, parts[0], 3_600);
            if (total < 0 || total > MAX_SECONDS - last) return INVALID;
            total += last;
            return total > 0 ? total : INVALID;
        } catch (NumberFormatException ex) {
            return INVALID;
        }
    }

    private static long add(long total, String digits, long multiplier) {
        try {
            long number = Long.parseLong(digits);
            if (multiplier <= 0 || number > (MAX_SECONDS - total) / multiplier) return INVALID;
            return total + number * multiplier;
        } catch (NumberFormatException ex) {
            return INVALID;
        }
    }
}
