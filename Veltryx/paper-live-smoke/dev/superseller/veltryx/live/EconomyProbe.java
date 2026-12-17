package dev.superseller.veltryx.live;

import dev.superseller.veltryx.model.Account;
import dev.superseller.veltryx.model.Bounty;
import dev.superseller.veltryx.storage.DataStore;
import java.lang.reflect.Field;
import java.math.BigInteger;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Destructive test-only probe. Use only with the documented disposable fixture. */
public final class EconomyProbe extends JavaPlugin {
    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-000000000003");

    @Override public void onEnable() {
        if (!Boolean.getBoolean("veltryx.economy-live-smoke")) return;
        Bukkit.getScheduler().runTask(this, () -> {
            try {
                Plugin plugin = Bukkit.getPluginManager().getPlugin("Veltryx");
                if (plugin == null || !plugin.isEnabled()) throw new AssertionError("Veltryx did not enable");
                Field field = plugin.getClass().getDeclaredField("store");
                field.setAccessible(true);
                DataStore store = (DataStore) field.get(plugin);
                boolean update = Boolean.getBoolean("veltryx.economy-live-update");
                BigInteger expectedBalance = BigInteger.valueOf(update ? 100 : 75);
                BigInteger expectedBounty = BigInteger.valueOf(update ? 25 : 50);
                if (!store.getBalanceExact(ALICE).equals(expectedBalance)) throw new AssertionError("wrong balance");
                Bounty bounty = store.bounty(TARGET);
                if (bounty == null || !bounty.amount().equals(expectedBounty)) throw new AssertionError("wrong bounty");
                if (update) {
                    store.setAccountAndBounty(new Account(ALICE, "Alice", 75),
                            new Bounty(TARGET, "Target", BigInteger.valueOf(50)));
                    if (!store.getBalanceExact(ALICE).equals(BigInteger.valueOf(75))
                            || !store.bounty(TARGET).amount().equals(BigInteger.valueOf(50))) {
                        throw new AssertionError("updated balance/bounty mismatch");
                    }
                }
                getLogger().info("LIVE_ECONOMY_ALL_PASS update=" + update);
            } catch (Throwable ex) {
                getLogger().log(java.util.logging.Level.SEVERE, "LIVE_ECONOMY_FAILURE", ex);
            } finally {
                Bukkit.shutdown();
            }
        });
    }
}
