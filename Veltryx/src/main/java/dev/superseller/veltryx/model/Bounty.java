package dev.superseller.veltryx.model;

import java.math.BigInteger;
import java.util.Objects;
import java.util.UUID;

/** The total escrowed reward on one player, in exact cents. Zero removes it. */
public record Bounty(UUID target, String targetName, BigInteger amount) {
    public Bounty {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(amount, "amount");
        if (amount.signum() < 0) throw new IllegalArgumentException("negative bounty");
        if (targetName == null || targetName.isBlank()) targetName = "?";
    }
}
