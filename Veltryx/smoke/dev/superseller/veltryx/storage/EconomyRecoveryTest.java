package dev.superseller.veltryx.storage;

import dev.superseller.veltryx.model.Account;
import dev.superseller.veltryx.model.Bounty;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Corruption, recovery, staging and transaction-failure regressions. */
public final class EconomyRecoveryTest {
    private static final Logger LOG = Logger.getLogger("economy-recovery-test");
    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID TARGET = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final BigInteger HUGE = new BigInteger("123456789012345678901234567890123456789");
    private static int passed;

    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF);
        Path root = Files.createTempDirectory("veltryx-economy-recovery-");
        try {
            freshAndLegacy(root);
            corruptAndRestore(root);
            missingAndPending(root);
            changedWhileRunning(root);
            injectedFailures(root);
        } finally {
            try (var files = Files.walk(root)) {
                files.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (IOException ex) { throw new RuntimeException(ex); }
                });
            }
        }
        System.out.println("Economy safety/recovery: " + passed + " passed, 0 failed. YAML: "
                + org.bukkit.configuration.file.YamlConfiguration.class.getProtectionDomain().getCodeSource().getLocation());
    }

    private static void freshAndLegacy(Path root) throws Exception {
        Path dir = root.resolve("fresh");
        YamlDataStore store = store(dir); store.load();
        store.setBalanceExact(ALICE, "Alice", HUGE);
        byte[] first = bytes(dir, "economy.yml");
        eqBytes("first committed state has a recovery copy", bytes(dir, "economy.yml.vx-backup"), first);
        check("successful initial write consumes pending file", !Files.exists(dir.resolve("economy.yml.tmp")));
        store.setAccountAndBounty(new Account(ALICE, "Alice", HUGE.subtract(BigInteger.TEN)),
                new Bounty(TARGET, "Target", BigInteger.TEN));
        eqBytes("backup contains the complete previous state", bytes(dir, "economy.yml.vx-backup"), first);
        byte[] second = bytes(dir, "economy.yml");
        store.save(); store.save();
        eqBytes("unchanged saves do not roll away the useful backup", bytes(dir, "economy.yml.vx-backup"), first);
        eqBytes("unchanged saves do not rewrite the primary", bytes(dir, "economy.yml"), second);
        try {
            store.setBalancesExact(Arrays.asList(new Account(ALICE, "Alice", 3), null));
            throw new AssertionError("null account must fail before any mutation");
        } catch (NullPointerException expected) { passed++; }
        try {
            store.setAccountAndBounty(new Account(ALICE, "Alice", 3), null);
            throw new AssertionError("null bounty must fail before any mutation");
        } catch (NullPointerException expected) { passed++; }
        eq("invalid batch leaves memory unchanged", store.getBalanceExact(ALICE), HUGE.subtract(BigInteger.TEN));
        eqBytes("invalid batches leave disk unchanged", bytes(dir, "economy.yml"), second);
        YamlDataStore restart = store(dir); restart.load();
        eq("exact balance survives restart", restart.getBalanceExact(ALICE), HUGE.subtract(BigInteger.TEN));
        eq("bounty escrow survives restart", restart.bounty(TARGET).amount(), BigInteger.TEN);
        check("successful saves leave no backup staging file", !Files.exists(dir.resolve("economy.yml.vx-backup.tmp")));

        Path legacy = root.resolve("legacy"); Files.createDirectories(legacy);
        String old = "# old numeric cents and quoted key\r\n'" + ALICE + "':\r\n"
                + "  name: 'Alice'\r\n  balance: 123456789\r\n_bounties:\r\n  \"" + TARGET + "\":\r\n"
                + "    name: Target\r\n    amount: '400'\r\n";
        Files.writeString(legacy.resolve("economy.yml"), old);
        YamlDataStore migrated = store(legacy); migrated.load();
        eqBytes("valid legacy economy is backed up even before its first update",
                bytes(legacy, "economy.yml.vx-backup"), old.getBytes(StandardCharsets.UTF_8));
        eq("legacy numeric balance loads", migrated.getBalanceExact(ALICE), BigInteger.valueOf(123456789));
        eq("legacy bounty loads", migrated.bounty(TARGET).amount(), BigInteger.valueOf(400));
        migrated.setBalanceExact(BOB, "Bob", HUGE);
        eqBytes("migration retains exact original bytes in backup", bytes(legacy, "economy.yml.vx-backup"), old.getBytes(StandardCharsets.UTF_8));
        YamlDataStore migratedAgain = store(legacy); migratedAgain.load();
        eq("migrated large cents remain exact", migratedAgain.getBalanceExact(BOB), HUGE);
        eq("migrated bounty remains exact", migratedAgain.bounty(TARGET).amount(), BigInteger.valueOf(400));

        Path empty = root.resolve("explicit-empty");
        YamlDataStore emptyStore = store(empty); emptyStore.load(); emptyStore.save();
        eq("new empty state is explicit, not a zero-byte file", Files.readString(empty.resolve("economy.yml")).strip(), "{}");
        YamlDataStore emptyRestart = store(empty); emptyRestart.load();
        eq("explicit empty state can restart", emptyRestart.getBalanceExact(ALICE), BigInteger.ZERO);
    }

    private static void corruptAndRestore(Path root) throws Exception {
        String valid = ALICE + ":\n  name: Alice\n  balance: '100'\n";
        byte[] backup = valid.getBytes(StandardCharsets.UTF_8);
        List<byte[]> bad = List.of(
                ("\0" + valid).getBytes(StandardCharsets.UTF_8),
                ("\0" + valid.substring(1)).getBytes(StandardCharsets.UTF_8),
                (ALICE + ":\n  name: Alice\n  balance: '\0'\n").getBytes(StandardCharsets.UTF_8),
                new byte[50], new byte[0], "# no accounts visible\n".getBytes(StandardCharsets.UTF_8),
                new byte[]{(byte)0xc3, (byte)0x28},
                (ALICE + ":\n  balance: '1'\n'" + ALICE + "':\n  balance: '2'\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ":\n  balance: '1'\n  'balance': '2'\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ":\n  name: Alice\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ":\n  balance: '-1'\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ":\n  balance: '1.5'\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ":\n  balance: [1, 2]\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ":\n  balance: '1'\n  extra: 'do not discard'\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ": 'not an account'\n").getBytes(StandardCharsets.UTF_8),
                ("not-a-uuid:\n  balance: '1'\n").getBytes(StandardCharsets.UTF_8),
                ("1-1-1-1-1:\n  balance: '1'\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ": {name: Alice, balance: '1'}\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ": &a\n  balance: '1'\n" + BOB + ": *a\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ":\n  <<: {balance: '1'}\n").getBytes(StandardCharsets.UTF_8),
                (ALICE + ":\n  balance: '1\n").getBytes(StandardCharsets.UTF_8),
                ("_bounties: bad\n").getBytes(StandardCharsets.UTF_8),
                ("_bounties:\n  " + TARGET + ":\n    amount: '0'\n").getBytes(StandardCharsets.UTF_8),
                ("_bounties:\n  " + TARGET + ":\n    name: Target\n").getBytes(StandardCharsets.UTF_8),
                ("_bounties:\n  " + TARGET + ":\n    amount: '1'\n  '" + TARGET + "':\n    amount: '2'\n").getBytes(StandardCharsets.UTF_8),
                ("_bounties:\n  " + TARGET + ":\n    amount: '1'\n_bounties:\n  " + BOB + ":\n    amount: '2'\n").getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < bad.size(); i++) {
            Path dir = root.resolve("bad-" + i); Files.createDirectories(dir);
            Files.write(dir.resolve("economy.yml"), bad.get(i));
            Files.write(dir.resolve("economy.yml.vx-backup"), backup);
            Files.writeString(dir.resolve("economy.yml.tmp"), "uncommitted-evidence");
            YamlDataStore broken = store(dir);
            expect("bad economy " + i + " refuses startup", broken::load);
            broken.save(); broken.close();
            eqBytes("bad primary " + i + " preserved after disable", bytes(dir, "economy.yml"), bad.get(i));
            eqBytes("good candidate " + i + " is not auto-restored or rewritten", bytes(dir, "economy.yml.vx-backup"), backup);
            eq("pending candidate " + i + " preserved", Files.readString(dir.resolve("economy.yml.tmp")), "uncommitted-evidence");
        }
        Path corruptedBackup = root.resolve("bad-backup"); Files.createDirectories(corruptedBackup);
        Files.write(corruptedBackup.resolve("economy.yml"), backup);
        Files.write(corruptedBackup.resolve("economy.yml.vx-backup"), new byte[]{0, 1});
        YamlDataStore brokenBackup = store(corruptedBackup);
        expect("invalid managed backup is not silently overwritten", brokenBackup::load);
        brokenBackup.close();
        eqBytes("good primary remains intact with bad backup", bytes(corruptedBackup, "economy.yml"), backup);
        eqBytes("bad backup remains evidence", bytes(corruptedBackup, "economy.yml.vx-backup"), new byte[]{0, 1});

        Path dir = root.resolve("manual-recovery");
        YamlDataStore current = store(dir); current.load();
        current.setBalanceExact(ALICE, "Alice", BigInteger.valueOf(100));
        current.setAccountAndBounty(new Account(ALICE, "Alice", 75), new Bounty(TARGET, "Target", BigInteger.valueOf(25)));
        byte[] older = bytes(dir, "economy.yml.vx-backup");
        byte[] damaged = new byte[]{0, 0, 0}; Files.write(dir.resolve("economy.yml"), damaged);
        YamlDataStore failed = store(dir); expect("corrupt primary never silently rolls back to backup", failed::load);
        failed.close(); eqBytes("damaged primary preserved", bytes(dir, "economy.yml"), damaged);
        eqBytes("older snapshot preserved for operator review", bytes(dir, "economy.yml.vx-backup"), older);
        // This explicit choice models an administrator restoring a reviewed
        // backup while stopped; it can roll back a bounty and must be reconciled.
        Files.copy(dir.resolve("economy.yml.vx-backup"), dir.resolve("economy.yml"), StandardCopyOption.REPLACE_EXISTING);
        YamlDataStore restored = store(dir); restored.load();
        eq("reviewed backup can be restored manually", restored.getBalanceExact(ALICE), BigInteger.valueOf(100));
        eq("test demonstrates that old backups may lose newer bounties", restored.bounty(TARGET), null);
    }

    private static void missingAndPending(Path root) throws Exception {
        for (String candidate : List.of("economy.yml.bak", "economy.yml.tmp", "economy.yml.vx-backup", "economy.yml.vx-backup.tmp")) {
            Path dir = root.resolve("missing-" + candidate); Files.createDirectories(dir);
            Files.writeString(dir.resolve(candidate), "preserve me");
            YamlDataStore store = store(dir);
            expect("missing primary with " + candidate + " does not create empty economy", store::load);
            store.close();
            check("missing primary remains missing", !Files.exists(dir.resolve("economy.yml")));
            eq("candidate remains untouched", Files.readString(dir.resolve(candidate)), "preserve me");
        }
        for (String pending : List.of("economy.yml.tmp", "economy.yml.vx-backup.tmp")) {
            Path dir = root.resolve("pending-" + pending);
            YamlDataStore store = store(dir); store.load(); store.setBalanceExact(ALICE, "Alice", BigInteger.TEN);
            byte[] old = bytes(dir, "economy.yml"), oldBackup = bytes(dir, "economy.yml.vx-backup");
            Files.writeString(dir.resolve(pending), "interrupted transaction");
            expect("existing " + pending + " refuses a write", () -> store.setBalanceExact(ALICE, "Alice", BigInteger.ONE));
            eq("failed pending-file write rolls back memory", store.getBalanceExact(ALICE), BigInteger.TEN);
            expect("duplicate-owner batch also refuses a write", () -> store.setBalancesExact(List.of(
                    new Account(ALICE, "Alice", 5), new Account(ALICE, "Alice", 1))));
            eq("duplicate-owner batch restores the original account", store.getBalanceExact(ALICE), BigInteger.TEN);
            eqBytes("pending-file write leaves primary", bytes(dir, "economy.yml"), old);
            eqBytes("pending-file write leaves backup", bytes(dir, "economy.yml.vx-backup"), oldBackup);
            eq("pending evidence not truncated", Files.readString(dir.resolve(pending)), "interrupted transaction");
            YamlDataStore restarted = store(dir); restarted.load();
            eq("primary can still be inspected with a pending candidate", restarted.getBalanceExact(ALICE), BigInteger.TEN);
            expect("restarted store still blocks writes until review", () -> restarted.setBalanceExact(BOB, "Bob", BigInteger.ONE));
            // An operator has independently archived and reviewed it while stopped.
            Files.move(dir.resolve(pending), dir.resolve("reviewed-evidence"));
            YamlDataStore reviewed = store(dir); reviewed.load(); reviewed.setBalanceExact(BOB, "Bob", BigInteger.ONE);
            eq("writes resume after explicit review", reviewed.getBalanceExact(BOB), BigInteger.ONE);
            eq("reviewed evidence still exists", Files.readString(dir.resolve("reviewed-evidence")), "interrupted transaction");
        }
    }

    private static void changedWhileRunning(Path root) throws Exception {
        Path dir = root.resolve("external-primary");
        YamlDataStore store = store(dir); store.load(); store.setBalanceExact(ALICE, "Alice", BigInteger.TEN);
        byte[] oldBackup = bytes(dir, "economy.yml.vx-backup");
        byte[] damage = new byte[]{0, 0, 0}; Files.write(dir.resolve("economy.yml"), damage);
        expect("external primary damage blocks update", () -> store.setBalanceExact(ALICE, "Alice", BigInteger.ONE));
        eqBytes("external damage is not overwritten", bytes(dir, "economy.yml"), damage);
        eqBytes("last known backup is not replaced with damage", bytes(dir, "economy.yml.vx-backup"), oldBackup);
        expect("reads are blocked after the primary changes", () -> store.getBalanceExact(ALICE));
        expect("bounty reads are blocked after the primary changes", () -> store.bounty(TARGET));
        expect("save cannot erase damaged data", store::save);
        expect("close cannot erase damaged data", store::close);
        eqBytes("damage survives save and close", bytes(dir, "economy.yml"), damage);

        Path backupDir = root.resolve("external-backup");
        YamlDataStore backupStore = store(backupDir); backupStore.load(); backupStore.setBalanceExact(ALICE, "Alice", BigInteger.TEN);
        byte[] primary = bytes(backupDir, "economy.yml");
        Files.write(backupDir.resolve("economy.yml.vx-backup"), damage);
        expect("externally damaged backup blocks rotation", () -> backupStore.setBalanceExact(ALICE, "Alice", BigInteger.ONE));
        eq("failed backup rotation restores memory", backupStore.getBalanceExact(ALICE), BigInteger.TEN);
        eqBytes("external backup damage is preserved", bytes(backupDir, "economy.yml.vx-backup"), damage);
        eqBytes("backup failure leaves primary untouched", bytes(backupDir, "economy.yml"), primary);
        check("backup preflight fails before staging", !Files.exists(backupDir.resolve("economy.yml.tmp")));

        Path shared = root.resolve("two-stores");
        YamlDataStore one = store(shared); one.load(); one.setBalanceExact(ALICE, "Alice", BigInteger.TEN);
        YamlDataStore two = store(shared); two.load(); two.setBalanceExact(ALICE, "Alice", BigInteger.valueOf(20));
        expect("another writer is detected rather than overwritten", () -> one.setBalanceExact(ALICE, "Alice", BigInteger.ONE));
        expect("stale instance stops serving balances", () -> one.getBalanceExact(ALICE));
        eq("other writer's state survives", two.getBalanceExact(ALICE), BigInteger.valueOf(20));

        Path names = root.resolve("unsupported-name");
        YamlDataStore guarded = store(names); guarded.load(); guarded.setBalanceExact(ALICE, "Alice", BigInteger.TEN);
        byte[] old = bytes(names, "economy.yml");
        expect("unsupported multi-line output is rejected before writing", () -> guarded.setBalanceExact(ALICE, "line\nbreak", BigInteger.ONE));
        eq("unserializable account update rolls back memory", guarded.getBalanceExact(ALICE), BigInteger.TEN);
        eqBytes("unserializable account cannot damage disk", bytes(names, "economy.yml"), old);
    }

    private static void injectedFailures(Path root) throws Exception {
        for (String mode : List.of("before", "unsupported", "after", "unknown", "unreadable", "backup")) {
            Path dir = root.resolve("rename-" + mode); Files.createDirectories(dir);
            String old = ALICE + ":\n  name: Alice\n  balance: '10'\n";
            Files.writeString(dir.resolve("economy.yml"), old);
            java.util.concurrent.atomic.AtomicBoolean armed = new java.util.concurrent.atomic.AtomicBoolean();
            EconomyFile file = new EconomyFile(dir, LOG, (from, to) -> {
                String target = to.getFileName().toString();
                if (armed.get() && mode.equals("backup") && target.equals("economy.yml.vx-backup")) throw new IOException("backup failure");
                if (target.equals("economy.yml")) {
                    if (mode.equals("before")) throw new IOException("before move");
                    if (mode.equals("unsupported")) throw new AtomicMoveNotSupportedException(from.toString(), to.toString(), "test");
                    if (mode.equals("unknown")) {
                        Files.writeString(to, ALICE + ":\n  balance: '999'\n");
                        throw new IOException("indeterminate move");
                    }
                    if (mode.equals("unreadable")) {
                        Files.delete(to); Files.createDirectory(to);
                        throw new IOException("cannot inspect outcome");
                    }
                    if (mode.equals("after")) { move(from, to); throw new IOException("reported after move"); }
                }
                move(from, to);
            });
            YamlDataStore store = new YamlDataStore(dir.toFile(), LOG, file); store.load();
            armed.set(true);
            if (mode.equals("after")) {
                store.setBalanceExact(ALICE, "Alice", BigInteger.valueOf(20));
                eq("reported failure after actual rename is treated as committed", store.getBalanceExact(ALICE), BigInteger.valueOf(20));
                YamlDataStore restarted = store(dir); restarted.load();
                eq("committed value agrees with disk after reported move error", restarted.getBalanceExact(ALICE), BigInteger.valueOf(20));
                eq("previous snapshot retained after reported move error", Files.readString(dir.resolve("economy.yml.vx-backup")), old);
            } else if (mode.equals("unknown") || mode.equals("unreadable")) {
                expect(mode + " move outcome reports failure", () -> store.setBalanceExact(ALICE, "Alice", BigInteger.valueOf(20)));
                expect(mode + " move outcome blocks later reads", () -> store.getBalanceExact(ALICE));
                check(mode + " outcome retains staged transaction", Files.exists(dir.resolve("economy.yml.tmp")));
                check(mode + " outcome retains unexpected primary", mode.equals("unreadable")
                        ? Files.isDirectory(dir.resolve("economy.yml")) : Files.readString(dir.resolve("economy.yml")).contains("999"));
                eq(mode + " outcome retains known previous backup", Files.readString(dir.resolve("economy.yml.vx-backup")), old);
            } else {
                expect(mode + " move failure is reported", () -> store.setBalanceExact(ALICE, "Alice", BigInteger.valueOf(20)));
                eq(mode + " move failure rolls back cache", store.getBalanceExact(ALICE), BigInteger.TEN);
                eq(mode + " move failure preserves primary", Files.readString(dir.resolve("economy.yml")), old);
                check(mode + " move failure preserves staged transaction", Files.exists(dir.resolve("economy.yml.tmp")));
                if (mode.equals("backup")) check("backup failure preserves backup staging", Files.exists(dir.resolve("economy.yml.vx-backup.tmp")));
            }
        }
        Path first = root.resolve("first-backup-failure");
        EconomyFile file = new EconomyFile(first, LOG, (from, to) -> {
            if (to.getFileName().toString().equals("economy.yml.vx-backup")) throw new IOException("injected backup failure");
            move(from, to);
        });
        YamlDataStore store = new YamlDataStore(first.toFile(), LOG, file); store.load();
        store.setBalanceExact(ALICE, "Alice", BigInteger.TEN);
        eq("post-commit first backup failure does not roll back committed memory", store.getBalanceExact(ALICE), BigInteger.TEN);
        check("failed initial backup preserves staging", Files.exists(first.resolve("economy.yml.vx-backup.tmp")));
        YamlDataStore restart = store(first); restart.load();
        eq("post-commit backup failure leaves primary committed", restart.getBalanceExact(ALICE), BigInteger.TEN);
        expect("failed initial backup blocks subsequent writes pending review", () -> store.setBalanceExact(ALICE, "Alice", BigInteger.ONE));
    }

    private static void move(Path from, Path to) throws IOException {
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    private static YamlDataStore store(Path dir) { return new YamlDataStore(dir.toFile(), LOG); }
    private static byte[] bytes(Path dir, String name) throws IOException { return Files.readAllBytes(dir.resolve(name)); }
    private static void expect(String label, Runnable action) {
        try { action.run(); throw new AssertionError(label + ": did not fail"); }
        catch (IllegalStateException expected) { passed++; }
    }
    private static void check(String label, boolean condition) {
        if (!condition) throw new AssertionError(label);
        passed++;
    }
    private static void eq(String label, Object actual, Object expected) {
        check(label + ": expected " + expected + ", got " + actual, java.util.Objects.equals(actual, expected));
    }
    private static void eqBytes(String label, byte[] actual, byte[] expected) {
        check(label, Arrays.equals(actual, expected));
    }
}
