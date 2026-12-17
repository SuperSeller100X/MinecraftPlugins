package dev.superseller.veltryx.home;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.Locale;

/** HomesGUI's compound, permanently purchased slot prices, in exact cents. */
public final class HomePricing {
    // HomesGUI caps prices at 10^15 currency units.
    public static final long MAX_PRICE_CENTS = 100_000_000_000_000_000L;
    private HomePricing() { }

    public static long priceCents(int purchased, long firstCents, double multiplier) {
        if (firstCents <= 0) return 0;
        if (!Double.isFinite(multiplier) || multiplier <= 0) multiplier = 1.25;
        int index = Math.max(0, Math.min(10_000, purchased));
        BigDecimal first = BigDecimal.valueOf(firstCents);
        BigDecimal factor = BigDecimal.valueOf(multiplier);
        BigDecimal cap = BigDecimal.valueOf(MAX_PRICE_CENTS);
        BigDecimal value = first.multiply(factor.pow(index, MathContext.DECIMAL128), MathContext.DECIMAL128);
        if (value.compareTo(cap) >= 0) return MAX_PRICE_CENTS;
        return Math.max(0, value.setScale(0, RoundingMode.HALF_UP).longValue());
    }

    public static long totalCents(int purchased, int count, long firstCents, double multiplier) {
        long sum = 0;
        for (int i = 0; i < Math.max(0, Math.min(count, 1000)); i++) {
            long price = priceCents(purchased + i, firstCents, multiplier);
            if (price >= MAX_PRICE_CENTS - sum) return MAX_PRICE_CENTS;
            sum += price;
        }
        return sum;
    }

    /** Kept for old integrations; the slot system uses {@link #priceCents}. */
    @Deprecated public static long costCents(int number, int free, long step) {
        if (number <= free || step <= 0) return 0;
        long count = number - (long) free;
        return step > Long.MAX_VALUE / count ? Long.MAX_VALUE : count * step;
    }

    /** Normalizes a legacy name (also used by numeric slot-backed homes). */
    public static String normalizeName(String raw) {
        if (raw == null) return null;
        String name = raw.trim().toLowerCase(Locale.ROOT);
        if (name.isEmpty() || name.length() > 16) return null;
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if ((c < 'a' || c > 'z') && (c < '0' || c > '9') && c != '_' && c != '-') return null;
        }
        return name;
    }
}
