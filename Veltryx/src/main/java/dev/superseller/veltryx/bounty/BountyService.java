package dev.superseller.veltryx.bounty;

import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.model.Bounty;
import dev.superseller.veltryx.storage.DataStore;
import java.math.BigInteger;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Escrow-backed player bounties. */
public final class BountyService {
    private final DataStore store;
    private final EconomyService economy;
    public BountyService(DataStore store, EconomyService economy) { this.store = store; this.economy = economy; }
    public Bounty get(UUID target) { return store.bounty(target); }
    public List<Bounty> all() {
        return store.allBounties().stream().sorted(Comparator.comparing(Bounty::amount).reversed()
                .thenComparing(Bounty::targetName, String.CASE_INSENSITIVE_ORDER).thenComparing(Bounty::target)).toList();
    }
    public boolean add(UUID payer, String payerName, UUID target, String targetName, BigInteger amount) {
        return economy.addBounty(payer, payerName, target, targetName, amount);
    }
    public BigInteger claim(UUID target, UUID killer, String killerName) { return economy.claimBounty(target, killer, killerName); }
}
