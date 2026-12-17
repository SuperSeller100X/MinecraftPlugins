package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.market.AhService;
import dev.superseller.veltryx.market.OrderService;
import dev.superseller.veltryx.model.BuyOrder;
import dev.superseller.veltryx.shards.ShardService;
import dev.superseller.veltryx.spawner.*;
import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.util.PlatformScheduler;
import dev.superseller.veltryx.util.Txt;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import net.kyori.adventure.text.StubComponent;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.spawner.*;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.*;
import org.bukkit.loot.LootContext;
import org.bukkit.persistence.*;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.*;

/** Stateful offline tests; these doubles do not prove real Paper compatibility. */
public final class SpawnerTest {
    private static int passed, failed;
    private static final Logger LOG = Logger.getLogger("spawner-test");
    private static final Path RES = Path.of("src/main/resources");

    public static void main(String[] args) throws Exception {
        Path dir = Files.createTempDirectory("veltryx-spawners-");
        try { run(dir); }
        finally {
            try (var files = Files.walk(dir)) {
                files.sorted(Comparator.reverseOrder()).forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) { } });
            }
        }
        System.out.println("Spawner: " + passed + " passed, " + failed + " failed.");
        if (failed > 0) System.exit(1);
    }

    private static void run(Path dir) throws Exception {
        FakePlugin plugin = new FakePlugin(dir);
        FakeScheduler scheduler = new FakeScheduler();
        Bukkit.testScheduler = scheduler;
        Bukkit.testInventoryFactory = (holder, size) -> new TestInventory(holder, size);
        PlatformScheduler.init(plugin);
        Messages messages = new Messages(plugin); messages.reload();
        BalanceData data = new BalanceData();
        ShardService shards = new ShardService(data.proxy);
        SpawnerItems items = new SpawnerItems(plugin);
        SpawnerStore store = new SpawnerStore(dir.resolve("spawners"), LOG);
        SpawnerLootGui gui = new SpawnerLootGui(store, messages);
        SpawnerListener listener = new SpawnerListener(items, store, gui, messages, LOG);
        SpawnerShopGui shop = new SpawnerShopGui(shards, items, store, messages, LOG, p -> {});
        TestWorld world = new TestWorld();
        PlayerState state = new PlayerState(world.proxy);
        Player player = state.proxy;
        shards.give(state.id, 10_000);

        shop.open(player); scheduler.drain();
        eq("shop has seven types", SpawnerType.values().length, 7);
        eq("price per spawner", SpawnerType.PRICE_SHARDS, 1000L);
        eq("shop inventory size", state.open.getSize(), 27);
        Set<UUID> ids = new HashSet<>();
        for (int i = 0; i < SpawnerType.values().length; i++) {
            SpawnerType type = SpawnerType.values()[i];
            ItemStack icon = state.open.getItem(10 + i);
            check("shop icon " + type, icon != null && icon.getType() == Material.SPAWNER && items.identity(icon) == null);
            check("shop shows exact price " + type, icon.getItemMeta().lore().stream().map(c -> ((StubComponent)c).content).anyMatch(s -> s.contains("1,000 shards")));
            Click click = new Click(state.open, state.open, player, 10 + i, false, false);
            shop.onClick(click); scheduler.drain();
            check("shop click cancelled " + type, click.cancelled);
            ItemStack bought = state.inventory.getItem(i);
            SpawnerItems.Identity identity = items.identity(bought);
            check("purchased correct unique spawner " + type, identity != null && identity.type() == type && ids.add(identity.id()));
            eq("charges exactly 1000 for " + type, shards.balance(state.id), 10_000L - 1000L * (i + 1));
        }
        eq("seven unique spawners", ids.size(), 7);
        state.allowShards = false;
        long before = shards.balance(state.id);
        Click denied = new Click(state.open, state.open, player, 10, false, false);
        shop.onClick(denied); scheduler.drain();
        check("permission denied without purchase", denied.cancelled && shards.balance(state.id) == before);
        state.allowShards = true;
        shards.take(state.id, before - 999);
        Click poor = new Click(state.open, state.open, player, 10, false, false);
        shop.onClick(poor); scheduler.drain();
        eq("insufficient shards are not charged", shards.balance(state.id), 999L);

        ItemStack purchased = state.inventory.getItem(0);
        SpawnerItems.Identity pig = items.identity(purchased);
        TestBlock block = new TestBlock(world.proxy, 4, 70, 8);
        Place placed = new Place(player, purchased, block);
        listener.onPlace(placed); listener.onPlaceFinished(placed);
        check("custom item places", !placed.cancelled);
        SpawnerStore.Position position = SpawnerStore.Position.of(block);
        eq("new spawner is bound for automatic loot", store.stackSizeAt(pig, position), 1);
        check("configuration waits for captured tile entity to commit", block.spawner.entry == null);
        // Simulate Paper replacing the event-time tile with its captured tile.
        block.spawner = new TestSpawner(block);
        scheduler.drain();
        eq("configured pig type after placement commits", block.spawner.type, EntityType.PIG);
        SpawnRule current = block.spawner.entry.getSpawnRule();
        check("current spawn ignores block and sky light", current.getMinBlockLight()==0 && current.getMaxBlockLight()==15
                && current.getMinSkyLight()==0 && current.getMaxSkyLight()==15);
        check("potential spawn retains light override", block.spawner.potentials.size()==1
                && block.spawner.potentials.get(0).getSpawnRule().getMaxBlockLight()==15);
        eq("block and item identity match", items.identity(block), pig);
        state.inventory.setItem(0, null); // vanilla consumed the placed item

        Place duplicate = new Place(player, purchased, new TestBlock(world.proxy, 5, 70, 8));
        listener.onPlace(duplicate); listener.onPlaceFinished(duplicate);
        check("copied identity cannot be placed twice", duplicate.cancelled);
        eq("duplicate rejection leaves original bound", store.stackSizeAt(pig, position), 1);
        Inventory previouslyOpen = state.open;
        Interact deniedInteract = new Interact(player, block, EquipmentSlot.HAND); deniedInteract.cancelled = true;
        listener.onInteract(deniedInteract); scheduler.drain();
        check("cancelled interaction cannot open spawner storage", state.open == previouslyOpen);
        Interact open = new Interact(player, block, EquipmentSlot.HAND);
        listener.onInteract(open); scheduler.drain();
        check("right click opens spawner storage", open.cancelled && state.open.getHolder() instanceof SpawnerLootGui.Holder);
        eq("storage page is 54 slots", state.open.getSize(), 54);
        check("page one has next but no previous", state.open.getItem(53).getType()==Material.ARROW && state.open.getItem(45).getType()!=Material.ARROW);
        Interact offhand = new Interact(player, block, EquipmentSlot.OFF_HAND);
        listener.onInteract(offhand); check("offhand use cannot alter spawner", offhand.cancelled);

        Entity pigEntity = entity(world.proxy, EntityType.PIG);
        TestBlock vanillaBlock = new TestBlock(world.proxy, 21, 70, 8);
        Spawn vanilla = new Spawn(vanillaBlock.spawner, pigEntity);
        listener.onSpawn(vanilla);
        check("untagged vanilla spawners remain untouched", !vanilla.cancelled);
        boolean hasLever = false;
        for (int i = 0; i < state.open.getSize(); i++) {
            ItemStack item = state.open.getItem(i);
            hasLever |= item != null && item.getType() == Material.LEVER;
        }
        check("storage GUI has no lever", !hasLever);
        Click formerToggle = new Click(state.open, state.open, player, 49, false, false);
        int tasksBefore = scheduler.tasks.size();
        gui.onClick(formerToggle);
        check("former lever slot is cancelled and inert", formerToggle.cancelled && scheduler.tasks.size() == tasksBefore);
        eq("former lever slot leaves the spawner bound", store.stackSizeAt(pig, position), 1);
        final LootContext[] seenContext = {null}; final String[] seenKey = {null};
        Bukkit.testLootFactory = key -> {
            seenKey[0] = key.toString();
            return (random, context) -> {
                seenContext[0] = context;
                ItemStack meat = new ItemStack(Material.PORKCHOP, 3);
                ItemMeta meta = meat.getItemMeta();
                meta.getPersistentDataContainer().set(new NamespacedKey(plugin, "loot_marker"), PersistentDataType.STRING, "kept");
                meat.setItemMeta(meta);
                return List.of(meat, new ItemStack(Material.BONE, 2));
            };
        };
        Spawn deniedSpawn = new Spawn(block.spawner, pigEntity); deniedSpawn.cancelled = true;
        listener.onSpawn(deniedSpawn); scheduler.drain();
        check("cancelled spawn cannot generate virtual loot", store.page(pig, position, 0).items()[0] == null);
        Spawn virtual = new Spawn(block.spawner, pigEntity);
        listener.onSpawn(virtual); scheduler.drain();
        check("automatic collection cancels the physical mob", virtual.cancelled);
        eq("uses the mob's actual loot-table key", seenKey[0], "minecraft:entities/pig");
        check("loot context contains the real spawnee", seenContext[0] != null && seenContext[0].looted == pigEntity);
        eq("first loot stored", store.page(pig, position, 0).items()[0].getAmount(), 3);
        check("open view refreshes when loot arrives", state.open.getItem(0) != null && state.open.getItem(0).getAmount()==3);
        eq("different loot stacks stored", store.page(pig, position, 0).items()[1].getType(), Material.BONE);
        Spawn wrongMob = new Spawn(block.spawner, entity(world.proxy, EntityType.COW));
        listener.onSpawn(wrongMob);
        check("changed spawner mob is rejected", wrongMob.cancelled);
        eq("changed mob did not generate loot", store.page(pig, position, 0).items()[0].getAmount(), 3);

        Click takeOne = new Click(state.open, state.open, player, 0, true, false);
        gui.onClick(takeOne); scheduler.drain();
        check("loot click cancelled", takeOne.cancelled);
        eq("right-click withdraws one", store.page(pig, position, 0).items()[0].getAmount(), 2);
        check("withdrawal keeps loot metadata", state.inventory.last(Material.PORKCHOP).getItemMeta()
                .getPersistentDataContainer().get(new NamespacedKey(plugin, "loot_marker"), PersistentDataType.STRING).equals("kept"));
        Click next = new Click(state.open, state.open, player, 53, false, false);
        for (int page = 1; page < SpawnerStore.PAGES; page++) {
            gui.onClick(next); scheduler.drain();
            check("page " + (page+1) + " reachable", state.open.getHolder() instanceof SpawnerLootGui.Holder);
            next = new Click(state.open, state.open, player, 53, false, false);
        }
        check("page 20 has previous and no next", state.open.getItem(45).getType()==Material.ARROW && state.open.getItem(53).getType()!=Material.ARROW);
        Drag drag = new Drag(state.open, state.inventory); gui.onDrag(drag);
        check("dragging into storage is blocked", drag.cancelled);
        Click bottom = new Click(state.open, state.inventory, player, 0, false, true); gui.onClick(bottom);
        check("shift-clicking player inventory into storage is blocked", bottom.cancelled);

        // Reload preserves type, position, all slots and item metadata.
        SpawnerStore restarted = new SpawnerStore(dir.resolve("spawners"), LOG);
        eq("binding survives restart", restarted.stackSizeAt(pig, position), 1);
        ItemStack reloaded = restarted.page(pig, position, 0).items()[0];
        eq("loot survives restart", reloaded.getAmount(), 2);
        eq("loot metadata survives restart", reloaded.getItemMeta().getPersistentDataContainer()
                .get(new NamespacedKey(plugin, "loot_marker"), PersistentDataType.STRING), "kept");
        reloaded.setAmount(60);
        eq("page snapshot cannot mutate stored items", restarted.page(pig, position, 0).items()[0].getAmount(), 2);

        // Protect against other plugins cancelling placement or breaking.
        SpawnerItems.Identity cow = items.identity(state.inventory.getItem(2));
        TestBlock cancelledBlock = new TestBlock(world.proxy, 50, 70, 8);
        Place cancelledPlace = new Place(player, state.inventory.getItem(2), cancelledBlock);
        listener.onPlace(cancelledPlace); cancelledPlace.cancelled = true; listener.onPlaceFinished(cancelledPlace);
        check("cancelled placement rolls back binding", store.bind(cow, SpawnerStore.Position.of(cancelledBlock)));
        check("test rollback can be unbound", store.unbind(cow, SpawnerStore.Position.of(cancelledBlock)));
        SpawnerItems.Identity sheep = items.identity(state.inventory.getItem(1));
        TestBlock lateBlock = new TestBlock(world.proxy, 51, 70, 8);
        Place late = new Place(player, state.inventory.getItem(1), lateBlock);
        listener.onPlace(late); listener.onPlaceFinished(late); late.cancelled = true; scheduler.drain();
        check("late placement cancellation releases binding", store.bind(sheep, SpawnerStore.Position.of(lateBlock)));
        check("late cancellation does not create a duplicate refund", world.lastDrop == null);
        check("test late binding can be released", store.unbind(sheep, SpawnerStore.Position.of(lateBlock)));
        TestBlock removedBlock = new TestBlock(world.proxy, 52, 70, 8);
        Place removed = new Place(player, state.inventory.getItem(1), removedBlock);
        listener.onPlace(removed); listener.onPlaceFinished(removed);
        removedBlock.type = Material.AIR; scheduler.drain();
        check("removed-before-commit spawner is refunded with identity", world.lastDrop != null
                && sheep.equals(items.identity(world.lastDrop.stack)));
        check("placement refund is owner-only and does not expire", state.id.equals(world.lastDrop.owner)
                && world.lastDrop.unlimited && world.lastDrop.invulnerable);
        check("refunded spawner can be placed again", store.bind(sheep, SpawnerStore.Position.of(removedBlock)));
        check("test refund binding can be released", store.unbind(sheep, SpawnerStore.Position.of(removedBlock)));

        testMarketGuards(data, player, messages, items);
        state.inventory.setItem(0, new ItemStack(Material.STONE));
        Break noSilk = new Break(player, block); listener.onBreak(noSilk); listener.onBreakFinished(noSilk);
        check("non-Silk break is cancelled", noSilk.cancelled);
        eq("non-Silk break retains binding and storage", store.stackSizeAt(pig, position), 1);
        ItemStack silk = new ItemStack(Material.DIAMOND_PICKAXE);
        ItemMeta silkMeta = silk.getItemMeta(); silkMeta.addEnchant(Enchantment.SILK_TOUCH, 1, true); silk.setItemMeta(silkMeta);
        state.inventory.setItem(0, silk);
        Break protectedBreak = new Break(player, block); listener.onBreak(protectedBreak); protectedBreak.cancelled=true;
        listener.onBreakFinished(protectedBreak);
        eq("another plugin cancelling break retains binding", store.stackSizeAt(pig, position), 1);
        Break readFailure=new Break(player,block); listener.onBreak(readFailure); state.inventory.failNextRead=true;
        var oldLevel=LOG.getLevel();
        try { LOG.setLevel(java.util.logging.Level.OFF); listener.onBreakFinished(readFailure); }
        finally { LOG.setLevel(oldLevel); }
        check("inventory inspection failure cancels pickup",readFailure.cancelled);
        eq("inspection failure retains the original binding",store.stackSizeAt(pig,position),1);
        int priorSpawners=state.inventory.count(Material.SPAWNER);
        Break lateBreak=new Break(player,block); listener.onBreak(lateBreak); listener.onBreakFinished(lateBreak);
        eq("pickup is reserved until all listeners finish",store.unplacedSize(pig),0);
        lateBreak.cancelled=true; scheduler.drain();
        eq("late cancellation restores the block binding",store.stackSizeAt(pig,position),1);
        eq("late cancellation removes the undisturbed delivered item",state.inventory.count(Material.SPAWNER),priorSpawners);
        TestInventory full = state.inventory;
        ItemStack[] snapshot = cloneItems(full.items);
        for (int i = 1; i < full.items.length; i++) full.setItem(i, new ItemStack(Material.STONE, 64));
        Break fullBreak = new Break(player, block); listener.onBreak(fullBreak); listener.onBreakFinished(fullBreak);
        check("full inventory prevents break", fullBreak.cancelled);
        full.setStorageContents(snapshot);
        Break pickup = new Break(player, block); listener.onBreak(pickup);
        pickup.dropItems = true; pickup.xp = 10; // another listener changed the flags
        listener.onBreakFinished(pickup); scheduler.drain();
        check("Silk Touch pickup succeeds without vanilla drops", !pickup.cancelled && !pickup.dropItems && pickup.xp==0);
        ItemStack returned = state.inventory.findSpawner(pig, items);
        check("spawner goes directly into inventory", returned != null);
        check("open spawner view closes after pickup", state.open == null);
        TestBlock moved = new TestBlock(world.proxy, 10, 72, 12);
        Place replace = new Place(player, returned, moved); listener.onPlace(replace); listener.onPlaceFinished(replace); scheduler.drain();
        SpawnerStore.Position movedPosition = SpawnerStore.Position.of(moved);
        check("replacing picked-up spawner succeeds", !replace.cancelled);
        eq("binding follows moved spawner", store.stackSizeAt(pig, movedPosition), 1);
        eq("loot follows moved spawner", store.page(pig, movedPosition, 0).items()[0].getAmount(), 2);
        Explode explosion = new Explode(new ArrayList<>(List.of(moved, new TestBlock(world.proxy, 11, 72, 12))));
        listener.onEntityExplosion(explosion);
        eq("explosion keeps custom spawner but not vanilla spawner", explosion.blocks.size(), 1);
        check("remaining block is vanilla", items.identity(explosion.blocks.get(0)) == null);

        testFullAndConcurrent(dir, plugin, world.proxy, store, items);
        testAllMobTables(dir, plugin, world.proxy, store, items, listener, gui, scheduler);
        testDiskFailure(dir, plugin, shards, messages, player, state, scheduler, items);
        testRegionScheduler(world.proxy);
        testLatePickupRecovery(dir, scheduler, items, messages);
        testStacks(dir, plugin, scheduler, items, messages);
        testTokenItems(dir, plugin, scheduler, items, messages);
        testSpawnerPurchases(dir, scheduler, items, messages);
        testLegacyModesAndRepair(dir, plugin, scheduler, items, messages);
        testAutomaticSpawnFailures(dir, scheduler, items, messages);
        testRepairRegionScheduler(dir, scheduler, items, messages);
        testRepairBatch(dir, scheduler, items, messages);
        testLegacyItemLore(dir, plugin, scheduler, items, messages);
    }

    private static void testLegacyModesAndRepair(Path dir, FakePlugin plugin, FakeScheduler scheduler,
                                                  SpawnerItems items, Messages messages) throws Exception {
        Path path = dir.resolve("legacy-spawner-modes");
        Logger quiet = Logger.getLogger("expected-legacy-spawner-errors"); quiet.setLevel(java.util.logging.Level.OFF);
        TestWorld world = new TestWorld();
        TestBlock oldMobBlock = new TestBlock(world.proxy, 17, 70, 17);
        TestBlock oldInventoryBlock = new TestBlock(world.proxy, -17, 70, -1);
        TestBlock unrelatedBlock = new TestBlock(world.proxy, 18, 70, 17);
        SpawnerStore.Position oldMobPos = SpawnerStore.Position.of(oldMobBlock);
        SpawnerStore.Position oldInventoryPos = SpawnerStore.Position.of(oldInventoryBlock);
        SpawnerStore.Position unrelatedPos = SpawnerStore.Position.of(unrelatedBlock);
        SpawnerStore.Position childPos = new SpawnerStore.Position(world.id, 33, 70, 17);
        SpawnerItems.Identity oldMob = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        SpawnerItems.Identity child = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        SpawnerItems.Identity oldInventory = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.COW);
        SpawnerItems.Identity missingTile = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.SHEEP);
        SpawnerStore original = new SpawnerStore(path, quiet);
        check("legacy records created and bound", original.create(oldMob) && original.bind(oldMob, oldMobPos)
                && original.create(child) && original.bind(child, childPos)
                && original.create(oldInventory) && original.bind(oldInventory, oldInventoryPos)
                && original.create(missingTile) && original.bind(missingTile, unrelatedPos));
        ItemStack tagged = new ItemStack(Material.DIAMOND, 5);
        ItemMeta taggedMeta = tagged.getItemMeta();
        NamespacedKey marker = new NamespacedKey(plugin, "legacy_loot_marker");
        taggedMeta.getPersistentDataContainer().set(marker, PersistentDataType.STRING, "preserved");
        tagged.setItemMeta(taggedMeta);
        eq("legacy mob-mode root already has loot", original.deposit(oldMob, oldMobPos, List.of(tagged)), SpawnerStore.Deposit.STORED);
        eq("legacy child has independent loot", original.deposit(child, childPos, List.of(new ItemStack(Material.BONE, 7))), SpawnerStore.Deposit.STORED);
        check("legacy child can be picked up", original.unbind(child, childPos));
        eq("legacy child attaches to root", original.merge(oldMob, oldMobPos, child), SpawnerStore.Merge.OK);
        eq("legacy inventory-mode root has loot", original.deposit(oldInventory, oldInventoryPos,
                List.of(new ItemStack(Material.DIAMOND, 4))), SpawnerStore.Deposit.STORED);
        check("old tiles configured", items.configure(oldMobBlock, oldMob, 2) && items.configure(oldInventoryBlock, oldInventory));
        oldMobBlock.spawner.spawnCount = 8; oldMobBlock.spawner.nearby = 12;
        // Simulate an interrupted old toggle as well as an ordinary old mob-mode tile.
        oldInventoryBlock.spawner.spawnCount = 8; oldInventoryBlock.spawner.nearby = 12;
        unrelatedBlock.spawner.spawnCount = 40; unrelatedBlock.spawner.nearby = 60;
        setLegacyMode(path, oldMob, "SPAWNER");
        setLegacyMode(path, child, "SPAWNER");
        setLegacyMode(path, oldInventory, "INVENTORY");
        setLegacyMode(path, missingTile, "SPAWNER");

        SpawnerStore store = new SpawnerStore(path, quiet);
        eq("former mob-mode stack loads with both members", store.stackSizeAt(oldMob, oldMobPos), 2);
        eq("former inventory-mode root loads", store.stackSizeAt(oldInventory, oldInventoryPos), 1);
        eq("old root loot preserved", store.page(oldMob, oldMobPos, 0).items()[0].getAmount(), 5);
        eq("old root loot metadata preserved", store.page(oldMob, oldMobPos, 0).items()[0].getItemMeta()
                .getPersistentDataContainer().get(marker, PersistentDataType.STRING), "preserved");
        eq("old child's loot and parent link preserved", store.page(oldMob, oldMobPos, 20).items()[0].getAmount(), 7);
        eq("old inventory-mode loot preserved", store.page(oldInventory, oldInventoryPos, 0).items()[0].getAmount(), 4);
        eq("loading alone does not rewrite the old mode field", legacyMode(path, oldMob), "SPAWNER");
        eq("placed-root snapshot includes only roots", store.placedSpawners().size(), 3);

        SpawnerLootGui gui = new SpawnerLootGui(store, messages);
        SpawnerListener listener = new SpawnerListener(items, store, gui, messages, quiet);
        var oldLookup = Bukkit.testWorldUuidLookup;
        var oldLootFactory = Bukkit.testLootFactory;
        scheduler.drain();
        try {
            Bukkit.testWorldUuidLookup = id -> world.id.equals(id) ? world.proxy : null;
            world.unloaded.add("-2:-1");
            listener.repairLoadedSpawners();
            check("startup checks are deferred to the owning region", world.chunkChecks == 0 && world.blockReads == 0);
            eq("startup schedules one check per stored chunk", scheduler.tasks.size(), 2);
            listener.onChunkLoad(new ChunkLoadEvent(new TestChunk(world.proxy, 1, 1), false));
            eq("duplicate chunk-load repair is coalesced", scheduler.tasks.size(), 2);
            scheduler.drain();
            check("already-loaded old spawner counts repaired", oldMobBlock.spawner.spawnCount == 4 && oldMobBlock.spawner.nearby == 6);
            check("unloaded chunk is not read or modified", oldInventoryBlock.spawner.spawnCount == 8
                    && oldInventoryBlock.spawner.nearby == 12 && world.blockReads == 2);
            check("mismatched or vanilla tile is not rewritten", unrelatedBlock.spawner.spawnCount == 40 && unrelatedBlock.spawner.nearby == 60);
            world.unloaded.remove("-2:-1");
            listener.onChunkLoad(new ChunkLoadEvent(new TestChunk(world.proxy, -2, -1), false));
            eq("chunk-load repair is deferred", oldInventoryBlock.spawner.spawnCount, 8);
            scheduler.drain();
            check("loaded negative-coordinate chunk repaired", oldInventoryBlock.spawner.spawnCount == 4 && oldInventoryBlock.spawner.nearby == 6);

            int[] rolls = {0};
            Bukkit.testLootFactory = key -> (random, context) -> { rolls[0]++; return List.of(new ItemStack(Material.PORKCHOP, 1)); };
            Spawn convertedMob = new Spawn(oldMobBlock.spawner, entity(world.proxy, EntityType.PIG));
            Spawn convertedInventory = new Spawn(oldInventoryBlock.spawner, entity(world.proxy, EntityType.COW));
            listener.onSpawn(convertedMob); listener.onSpawn(convertedInventory);
            check("both legacy mode values cancel physical mobs", convertedMob.cancelled && convertedInventory.cancelled);
            eq("old modes both roll once per represented spawner", rolls[0], 3);
            eq("former mob-mode root collects loot automatically", store.page(oldMob, oldMobPos, 0).items()[1].getAmount(), 2);
            eq("former inventory-mode root continues collecting loot", store.page(oldInventory, oldInventoryPos, 0).items()[1].getAmount(), 1);
            eq("former mob-mode record normalizes on write", legacyMode(path, oldMob), "INVENTORY");
            eq("untouched child retains old marker without data loss", legacyMode(path, child), "SPAWNER");
            SpawnerStore restarted = new SpawnerStore(path, quiet);
            check("legacy stack, loot and metadata survive another restart", restarted.stackSizeAt(oldMob, oldMobPos) == 2
                    && restarted.page(oldMob, oldMobPos, 0).items()[0].getAmount() == 5
                    && "preserved".equals(restarted.page(oldMob, oldMobPos, 0).items()[0].getItemMeta()
                            .getPersistentDataContainer().get(marker, PersistentDataType.STRING))
                    && restarted.page(oldMob, oldMobPos, 20).items()[0].getAmount() == 7);

            oldMobBlock.spawner.spawnCount = 8; oldMobBlock.spawner.nearby = 12;
            Spawn staleA = new Spawn(oldMobBlock.spawner, entity(world.proxy, EntityType.PIG));
            Spawn staleB = new Spawn(oldMobBlock.spawner, entity(world.proxy, EntityType.PIG));
            listener.onSpawn(staleA); listener.onSpawn(staleB);
            check("stale attempts are cancelled without rolling loot", staleA.cancelled && staleB.cancelled && rolls[0] == 3);
            eq("multiple stale attempts schedule one repair", scheduler.tasks.size(), 1);
            int priorReads = world.blockReads;
            world.unloaded.add("1:1"); scheduler.drain();
            check("a chunk unloading before repair is not accessed", world.blockReads == priorReads && oldMobBlock.spawner.spawnCount == 8);
            world.unloaded.remove("1:1");
            listener.onChunkLoad(new ChunkLoadEvent(new TestChunk(world.proxy, 1, 1), false)); scheduler.drain();
            check("repair resumes on next chunk load", oldMobBlock.spawner.spawnCount == 4 && oldMobBlock.spawner.nearby == 6);
            oldMobBlock.spawner.spawnCount = 8; oldMobBlock.spawner.nearby = 12;
            int priorChecks = world.chunkChecks; priorReads = world.blockReads;
            listener.onChunkLoad(new ChunkLoadEvent(new TestChunk(world.proxy, 1, 1), false));
            try { Bukkit.testRegionOwnership = (x, z) -> false; scheduler.drain(); }
            finally { Bukkit.testRegionOwnership = null; }
            check("repair refuses a wrong-region scheduler fallback", world.chunkChecks == priorChecks
                    && world.blockReads == priorReads && oldMobBlock.spawner.spawnCount == 8);
            listener.onChunkLoad(new ChunkLoadEvent(new TestChunk(world.proxy, 1, 1), false)); scheduler.drain();
            check("repair can retry after wrong-region refusal", oldMobBlock.spawner.spawnCount == 4);

            setLegacyMode(path, oldInventory, "UNKNOWN");
            SpawnerStore corrupt = new SpawnerStore(path, quiet);
            eq("unknown stored mode fails closed instead of discarding records", corrupt.stackSizeAt(oldInventory, oldInventoryPos), 0);
            SpawnerListener disabled = new SpawnerListener(items, corrupt, new SpawnerLootGui(corrupt, messages), messages, quiet);
            Spawn disabledSpawn = new Spawn(oldInventoryBlock.spawner, entity(world.proxy, EntityType.COW));
            disabled.onSpawn(disabledSpawn);
            check("unreadable custom data still cannot spawn a physical mob", disabledSpawn.cancelled && rolls[0] == 3);
        } finally {
            Bukkit.testWorldUuidLookup = oldLookup;
            Bukkit.testLootFactory = oldLootFactory;
        }
    }

    private static void testAutomaticSpawnFailures(Path dir, FakeScheduler scheduler, SpawnerItems items,
                                                   Messages messages) throws Exception {
        Logger quiet = Logger.getLogger("expected-automatic-spawn-failures"); quiet.setLevel(java.util.logging.Level.OFF);
        Path path = dir.resolve("automatic-spawn-failures");
        SpawnerStore store = new SpawnerStore(path, quiet);
        TestWorld world = new TestWorld();
        TestBlock fullBlock = new TestBlock(world.proxy, 120, 70, 120);
        TestBlock errorBlock = new TestBlock(world.proxy, 121, 70, 120);
        var fullId = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        var errorId = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        var fullPos = SpawnerStore.Position.of(fullBlock); var errorPos = SpawnerStore.Position.of(errorBlock);
        check("automatic failure fixtures created", store.create(fullId) && store.bind(fullId, fullPos)
                && store.create(errorId) && store.bind(errorId, errorPos)
                && items.configure(fullBlock, fullId) && items.configure(errorBlock, errorId));
        List<ItemStack> fill = new ArrayList<>();
        for (int i = 0; i < SpawnerStore.CAPACITY; i++) fill.add(new ItemStack(Material.STONE, 64));
        eq("automatic failure fixture has full storage", store.deposit(fullId, fullPos, fill), SpawnerStore.Deposit.STORED);
        eq("automatic failure fixture has prior loot", store.deposit(errorId, errorPos,
                List.of(new ItemStack(Material.PORKCHOP, 9))), SpawnerStore.Deposit.STORED);
        SpawnerListener listener = new SpawnerListener(items, store, new SpawnerLootGui(store, messages), messages, quiet);
        var oldLootFactory = Bukkit.testLootFactory;
        try {
            Bukkit.testLootFactory = key -> (random, context) -> List.of(new ItemStack(Material.DIAMOND, 1));
            Spawn full = new Spawn(fullBlock.spawner, entity(world.proxy, EntityType.PIG)); listener.onSpawn(full);
            check("full storage never falls back to spawning mobs", full.cancelled && store.page(fullId, fullPos, 0).items()[0].getAmount() == 64);
            Files.createDirectory(path.resolve(errorId.id() + ".tmp"));
            Spawn disk = new Spawn(errorBlock.spawner, entity(world.proxy, EntityType.PIG)); listener.onSpawn(disk);
            check("failed loot write never falls back to spawning mobs", disk.cancelled
                    && store.page(errorId, errorPos, 0).items()[0].getAmount() == 9
                    && store.page(errorId, errorPos, 0).items()[1] == null);
            Files.delete(path.resolve(errorId.id() + ".tmp"));
            Bukkit.testLootFactory = key -> null;
            Spawn missing = new Spawn(errorBlock.spawner, entity(world.proxy, EntityType.PIG)); listener.onSpawn(missing);
            check("missing loot table never permits a physical mob", missing.cancelled);
            Bukkit.testLootFactory = key -> (random, context) -> { throw new IllegalStateException("injected loot failure"); };
            Spawn badRoll = new Spawn(errorBlock.spawner, entity(world.proxy, EntityType.PIG)); listener.onSpawn(badRoll);
            check("loot-table exception never permits a physical mob", badRoll.cancelled && store.page(errorId, errorPos, 0).items()[1] == null);
            scheduler.drain();
        } finally { Bukkit.testLootFactory = oldLootFactory; }
    }

    private static void testRepairRegionScheduler(Path dir, FakeScheduler scheduler, SpawnerItems items,
                                                  Messages messages) throws Exception {
        Logger quiet = Logger.getLogger("expected-region-repair-errors"); quiet.setLevel(java.util.logging.Level.OFF);
        TestWorld world = new TestWorld();
        TestBlock block = new TestBlock(world.proxy, -33, 70, 48);
        var identity = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        var position = SpawnerStore.Position.of(block);
        SpawnerStore store = new SpawnerStore(dir.resolve("region-repair"), quiet);
        check("region repair fixture created", store.create(identity) && store.bind(identity, position) && items.configure(block, identity));
        block.spawner.spawnCount = 8; block.spawner.nearby = 12;
        SpawnerListener listener = new SpawnerListener(items, store, new SpawnerLootGui(store, messages), messages, quiet);
        Field folia = PlatformScheduler.class.getDeclaredField("regionScheduling");
        Field getter = PlatformScheduler.class.getDeclaredField("regionSchedulerGet");
        Field run = PlatformScheduler.class.getDeclaredField("regionRun");
        folia.setAccessible(true); getter.setAccessible(true); run.setAccessible(true);
        Object oldFolia = folia.get(null), oldGetter = getter.get(null), oldRun = run.get(null);
        var oldLookup = Bukkit.testWorldUuidLookup;
        scheduler.drain();
        try {
            Bukkit.testWorldUuidLookup = id -> world.id.equals(id) ? world.proxy : null;
            folia.set(null, true);
            getter.set(null, SpawnerTest.class.getMethod("testRegion"));
            run.set(null, TestRegion.class.getMethod("run", Plugin.class, Location.class, java.util.function.Consumer.class));
            TEST_REGION.location = null; TEST_REGION.task = null;
            listener.repairLoadedSpawners();
            check("legacy repair uses the region scheduler at the spawner location", TEST_REGION.location != null
                    && TEST_REGION.location.getBlockX() == -33 && TEST_REGION.location.getBlockZ() == 48
                    && world.chunkChecks == 0 && world.blockReads == 0);
            TEST_REGION.task.accept(null);
            check("region task repairs the correct spawner", block.spawner.spawnCount == 4 && block.spawner.nearby == 6);
            block.spawner.spawnCount = 8; block.spawner.nearby = 12;
            int checks = world.chunkChecks, reads = world.blockReads;
            getter.set(null, null);
            listener.onChunkLoad(new ChunkLoadEvent(new TestChunk(world.proxy, -3, 3), false));
            check("missing region scheduler never falls back to global block access", scheduler.tasks.isEmpty()
                    && world.chunkChecks == checks && world.blockReads == reads && block.spawner.spawnCount == 8);
        } finally {
            folia.set(null, oldFolia); getter.set(null, oldGetter); run.set(null, oldRun);
            Bukkit.testWorldUuidLookup = oldLookup;
        }
    }

    private static void testRepairBatch(Path dir, FakeScheduler scheduler, SpawnerItems items, Messages messages) {
        Logger quiet = Logger.getLogger("expected-repair-batch-errors"); quiet.setLevel(java.util.logging.Level.OFF);
        TestWorld world = new TestWorld();
        SpawnerStore store = new SpawnerStore(dir.resolve("repair-batch"), quiet);
        boolean created = true;
        for (int i = 0; i < 70; i++) {
            var id = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
            var pos = new SpawnerStore.Position(world.id, i * 16, 70, 0);
            created &= store.create(id) && store.bind(id, pos);
            world.unloaded.add(i + ":0");
        }
        check("many placed spawner records created", created);
        SpawnerListener listener = new SpawnerListener(items, store, new SpawnerLootGui(store, messages), messages, quiet);
        var oldLookup = Bukkit.testWorldUuidLookup;
        scheduler.drain();
        try {
            Bukkit.testWorldUuidLookup = id -> world.id.equals(id) ? world.proxy : null;
            listener.repairLoadedSpawners();
            eq("startup initially schedules at most 64 chunk checks plus a continuation", scheduler.tasks.size(), 65);
            scheduler.drain();
            check("startup continuation inspects every saved chunk without reading unloaded blocks",
                    world.chunkChecks == 70 && world.blockReads == 0);
        } finally { Bukkit.testWorldUuidLookup = oldLookup; }
    }

    private static void setLegacyMode(Path path, SpawnerItems.Identity identity, String value) throws Exception {
        Path file = path.resolve(identity.id() + ".properties");
        Properties data = new Properties();
        try (var input = Files.newInputStream(file)) { data.load(input); }
        data.setProperty("mode", value);
        try (var output = Files.newOutputStream(file)) { data.store(output, "legacy fixture"); }
    }

    private static String legacyMode(Path path, SpawnerItems.Identity identity) throws Exception {
        Properties data = new Properties();
        try (var input = Files.newInputStream(path.resolve(identity.id() + ".properties"))) { data.load(input); }
        return data.getProperty("mode");
    }

    private static void testLegacyItemLore(Path dir, FakePlugin plugin, FakeScheduler scheduler,
                                           SpawnerItems items, Messages messages) {
        Logger quiet = Logger.getLogger("expected-legacy-item-errors"); quiet.setLevel(java.util.logging.Level.OFF);
        SpawnerStore store = new SpawnerStore(dir.resolve("legacy-spawner-items"), quiet);
        SpawnerLootGui gui = new SpawnerLootGui(store, messages);
        SpawnerListener listener = new SpawnerListener(items, store, gui, messages, quiet);
        TestWorld world = new TestWorld();
        SpawnerItems.Identity identity = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        check("legacy item identity created", store.create(identity));
        ItemStack old = oldTokenItem(items, identity, 2);
        ItemStack upgraded = items.upgradeLegacyLore(old);
        check("canonical old token receives the current lore without changing the original",
                upgraded != old && upgraded.getAmount() == 2 && upgraded.isSimilar(items.create(identity)) && hasLore(old, "change mode"));
        check("updated token gives no obsolete mode instruction", !hasLore(upgraded, "mode") && hasLore(upgraded, "stored loot"));
        check("upgrading a token preserves identity and version", identity.equals(items.identity(upgraded)) && items.tokenized(upgraded));

        ItemStack customized = old.clone(); ItemMeta customMeta = customized.getItemMeta();
        NamespacedKey extra = new NamespacedKey(plugin, "custom_lore_test");
        customMeta.getPersistentDataContainer().set(extra, PersistentDataType.STRING, "keep");
        customized.setItemMeta(customMeta);
        check("extra custom metadata prevents canonical rewrite", items.upgradeLegacyLore(customized) == customized
                && "keep".equals(customized.getItemMeta().getPersistentDataContainer().get(extra, PersistentDataType.STRING)));
        ItemStack renamed = old.clone(); ItemMeta renamedMeta = renamed.getItemMeta();
        renamedMeta.displayName(Txt.legacy("§dPlayer's spawner")); renamed.setItemMeta(renamedMeta);
        check("custom display name prevents canonical rewrite", items.upgradeLegacyLore(renamed) == renamed && hasLore(renamed, "change mode"));
        ItemStack future = old.clone(); ItemMeta futureMeta = future.getItemMeta();
        futureMeta.getPersistentDataContainer().set(new NamespacedKey(plugin, "custom_spawner_item_version"), PersistentDataType.INTEGER, 99);
        future.setItemMeta(futureMeta);
        check("unknown item versions are not rewritten", items.upgradeLegacyLore(future) == future);

        ItemStack single = oldTokenItem(items, identity, 1); ItemMeta singleMeta = single.getItemMeta();
        singleMeta.getPersistentDataContainer().remove(new NamespacedKey(plugin, "custom_spawner_item_version"));
        singleMeta.lore(Txt.legacy(List.of("§7Permanent custom spawner", "§7Right-click after placing to view loot and change mode.",
                "§7Mine with Silk Touch to pick it up with its storage."))); single.setItemMeta(singleMeta);
        ItemStack newSingle = items.upgradeLegacyLore(single);
        check("original unversioned item is recognized", newSingle != single && items.format(newSingle) == SpawnerItems.ItemFormat.LEGACY
                && hasLore(newSingle, "spawner group") && !hasLore(newSingle, "change mode"));
        ItemStack oldGroup = oldGroupItem(items, plugin, identity, 1024);
        ItemStack newGroup = items.upgradeLegacyLore(oldGroup);
        check("older size-bearing group lore is upgraded without changing representation", newGroup != oldGroup
                && items.format(newGroup) == SpawnerItems.ItemFormat.LEGACY && newGroup.getAmount() == 1 && hasLore(newGroup, "spawner group"));
        ItemStack customGroup = oldGroup.clone(); ItemMeta customGroupMeta = customGroup.getItemMeta();
        customGroupMeta.getPersistentDataContainer().set(extra, PersistentDataType.STRING, "group metadata"); customGroup.setItemMeta(customGroupMeta);
        check("customized legacy group is not rewritten", items.upgradeLegacyLore(customGroup) == customGroup);

        PlayerState joining = new PlayerState(world.proxy);
        joining.inventory.setItem(0, oldTokenItem(items, identity, 1)); joining.inventory.setItem(1, customGroup);
        listener.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return joining.proxy; } });
        check("join inventory migration waits for player scheduler", hasLore(joining.inventory.getItem(0), "change mode"));
        scheduler.drain();
        check("join updates old canonical player items", joining.inventory.getItem(0).isSimilar(items.create(identity)));
        check("join leaves customized items intact", joining.inventory.getItem(1) == customGroup);
        PlayerState remoteJoin = new PlayerState(world.proxy);
        remoteJoin.inventory.setItem(0, oldTokenItem(items, identity, 1));
        listener.onJoin(new PlayerJoinEvent() { @Override public Player getPlayer() { return remoteJoin.proxy; } });
        int inventoryReads = remoteJoin.inventoryAccesses;
        try { Bukkit.testEntityOwnership = entity -> false; scheduler.drain(); }
        finally { Bukkit.testEntityOwnership = null; }
        check("join migration never touches a player on another region", remoteJoin.inventoryAccesses == inventoryReads
                && hasLore(remoteJoin.inventory.getItem(0), "change mode"));

        BalanceData data = new BalanceData(); ShardService shards = new ShardService(data.proxy);
        SpawnerShopGui shop = new SpawnerShopGui(shards, items, store, messages, quiet, p -> {});
        PlayerState buyer = new PlayerState(world.proxy); shards.give(buyer.id, 2000);
        buyer.inventory.setItem(0, oldTokenItem(items, identity, 1));
        for (int i = 1; i < buyer.inventory.items.length; i++) buyer.inventory.setItem(i, new ItemStack(Material.STONE, 64));
        shop.open(buyer.proxy); scheduler.drain();
        check("shop describes automatic loot, not a mode toggle", !hasLore(buyer.open.getItem(10), "mode")
                && hasLore(buyer.open.getItem(10), "Automatically"));
        shop.onClick(new Click(buyer.open, buyer.open, buyer.proxy, 10, false, false)); scheduler.drain();
        check("purchase stacks with an old canonical item in a full inventory", buyer.inventory.getItem(0).getAmount() == 2
                && buyer.inventory.getItem(0).isSimilar(items.create(identity)) && store.unplacedSize(identity) == 2);
        eq("old-stack purchase charges once", shards.balance(buyer.id), 1000L);

        SpawnerItems.Identity customId = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        check("custom purchase fixture created", store.create(customId));
        ItemStack customForShop = oldTokenItem(items, customId, 1); ItemMeta shopMeta = customForShop.getItemMeta();
        shopMeta.getPersistentDataContainer().set(extra, PersistentDataType.STRING, "do not discard"); customForShop.setItemMeta(shopMeta);
        PlayerState customBuyer = new PlayerState(world.proxy); shards.give(customBuyer.id, 1000);
        customBuyer.inventory.setItem(0, customForShop);
        for (int i = 1; i < customBuyer.inventory.items.length; i++) customBuyer.inventory.setItem(i, new ItemStack(Material.STONE, 64));
        shop.open(customBuyer.proxy); scheduler.drain();
        shop.onClick(new Click(customBuyer.open, customBuyer.open, customBuyer.proxy, 10, false, false)); scheduler.drain();
        check("purchase does not treat custom metadata as a canonical stack", shards.balance(customBuyer.id) == 1000
                && store.unplacedSize(customId) == 1 && customBuyer.inventory.getItem(0) == customForShop
                && "do not discard".equals(customForShop.getItemMeta().getPersistentDataContainer().get(extra, PersistentDataType.STRING)));

        SpawnerItems.Identity source = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        SpawnerItems.Identity target = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        check("old item-merge fixtures created", store.create(source) && store.create(target));
        PlayerState merger = new PlayerState(world.proxy);
        merger.inventory.setItem(5, oldTokenItem(items, target, 1)); merger.cursor = oldTokenItem(items, source, 1);
        StackClick normalize = new StackClick(merger, 5, ClickType.LEFT); listener.onItemStack(normalize);
        check("old item click safely normalizes both stacks", normalize.cancelled
                && merger.inventory.getItem(5).isSimilar(items.create(target)) && merger.cursor.isSimilar(items.create(source))
                && store.unplacedSize(target) == 1 && store.unplacedSize(source) == 1);
        StackClick combine = new StackClick(merger, 5, ClickType.LEFT); listener.onItemStack(combine);
        check("normalized legacy items still combine with backed identities", combine.cancelled && merger.cursor == null
                && merger.inventory.getItem(5).getAmount() == 2 && store.unplacedSize(target) == 2 && store.unplacedSize(source) == 0);
        merger.inventory.setItem(5, oldTokenItem(items, target, 1)); merger.cursor = oldTokenItem(items, target, 1);
        StackClick sameNormalize = new StackClick(merger, 5, ClickType.LEFT); listener.onItemStack(sameNormalize);
        StackClick sameNative = new StackClick(merger, 5, ClickType.LEFT); listener.onItemStack(sameNative);
        check("split pieces normalize then use ordinary same-identity stacking", sameNormalize.cancelled && !sameNative.cancelled);
        SpawnerItems.Identity customizedSource = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        SpawnerItems.Identity cleanTarget = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.PIG);
        check("custom item-merge fixtures created", store.create(customizedSource) && store.create(cleanTarget));
        ItemStack customCursor = oldTokenItem(items, customizedSource, 1); ItemMeta cursorMeta = customCursor.getItemMeta();
        cursorMeta.getPersistentDataContainer().set(extra, PersistentDataType.STRING, "retain cursor metadata"); customCursor.setItemMeta(cursorMeta);
        merger.cursor = customCursor; merger.inventory.setItem(5, oldTokenItem(items, cleanTarget, 1));
        StackClick cleanFirst = new StackClick(merger, 5, ClickType.LEFT); listener.onItemStack(cleanFirst);
        StackClick customMerge = new StackClick(merger, 5, ClickType.LEFT); listener.onItemStack(customMerge);
        check("inventory merge never consumes a customized old item", cleanFirst.cancelled && !customMerge.cancelled
                && merger.cursor == customCursor && store.unplacedSize(customizedSource) == 1 && store.unplacedSize(cleanTarget) == 1
                && "retain cursor metadata".equals(customCursor.getItemMeta().getPersistentDataContainer().get(extra, PersistentDataType.STRING)));

        SpawnerItems.Identity group = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.SHEEP);
        SpawnerItems.Identity member = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.SHEEP);
        SpawnerStore.Position oldPos = new SpawnerStore.Position(world.id, 70, 70, 70);
        check("historical group fixtures created", store.create(group) && store.create(member) && store.bind(group, oldPos));
        eq("historical group member attaches", store.merge(group, oldPos, member), SpawnerStore.Merge.OK);
        check("historical group returns to item form", store.unbind(group, oldPos));
        ItemStack historical = items.upgradeLegacyLore(oldGroupItem(items, plugin, group, 2));
        TestBlock block = new TestBlock(world.proxy, 71, 70, 70);
        Place place = new Place(merger.proxy, historical, block); listener.onPlace(place); listener.onPlaceFinished(place); scheduler.drain();
        check("upgraded unversioned item still places its whole group", !place.cancelled
                && store.stackSizeAt(group, SpawnerStore.Position.of(block)) == 2 && block.spawner.spawnCount == 4);
    }

    private static ItemStack oldTokenItem(SpawnerItems items, SpawnerItems.Identity identity, int count) {
        ItemStack old = items.create(identity, count); ItemMeta meta = old.getItemMeta();
        meta.lore(Txt.legacy(List.of("§7Each item represents one permanent spawner.",
                "§7Place or add to a matching placed spawner.", "§7Right-click after placing to view loot and change mode.",
                "§7Mine with Silk Touch to recover its stack and storage.")));
        old.setItemMeta(meta); return old;
    }

    private static ItemStack oldGroupItem(SpawnerItems items, FakePlugin plugin, SpawnerItems.Identity identity, int count) {
        ItemStack old = items.create(identity); ItemMeta meta = old.getItemMeta();
        meta.getPersistentDataContainer().remove(new NamespacedKey(plugin, "custom_spawner_item_version"));
        meta.lore(Txt.legacy(List.of("§7Permanent custom spawner stack: §f" + count + "/" + SpawnerStore.MAX_STACK,
                "§7Place onto a matching spawner to stack.", "§7Right-click after placing to view loot and change mode.",
                "§7Mine with Silk Touch to pick it up with its storage.")));
        old.setItemMeta(meta); return old;
    }

    private static boolean hasLore(ItemStack item, String text) {
        return item != null && item.getItemMeta().lore() != null && item.getItemMeta().lore().stream()
                .anyMatch(line -> line instanceof StubComponent component && component.content.contains(text));
    }

    private static void testLatePickupRecovery(Path dir, FakeScheduler scheduler, SpawnerItems items, Messages messages) throws Exception {
        Path path=dir.resolve("late-pickup");
        Logger quiet=Logger.getLogger("expected-late-pickup"); quiet.setLevel(java.util.logging.Level.OFF);
        SpawnerStore store=new SpawnerStore(path,quiet);
        SpawnerLootGui gui=new SpawnerLootGui(store,messages);
        SpawnerListener listener=new SpawnerListener(items,store,gui,messages,quiet);
        TestWorld world=new TestWorld();
        ItemStack silk=new ItemStack(Material.DIAMOND_PICKAXE); ItemMeta meta=silk.getItemMeta();
        meta.addEnchant(Enchantment.SILK_TOUCH,1,true); silk.setItemMeta(meta);

        // Never replace an inventory that another listener already changed.
        PlayerState changed=new PlayerState(world.proxy); changed.inventory.setItemInMainHand(silk.clone());
        var changedId=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        TestBlock changedBlock=new TestBlock(world.proxy,71,70,1); var changedPos=SpawnerStore.Position.of(changedBlock);
        check("changed-inventory recovery setup",store.create(changedId) && store.bind(changedId,changedPos) && items.configure(changedBlock,changedId));
        Break changedEvent=new Break(changed.proxy,changedBlock); listener.onBreak(changedEvent); listener.onBreakFinished(changedEvent);
        changedEvent.cancelled=true; changed.inventory.setItem(5,new ItemStack(Material.DIAMOND,2)); scheduler.drain();
        check("late cancellation preserves intervening inventory changes",changed.inventory.getItem(5).getAmount()==2);
        check("unrecoverable late cancellation leaves delivered claim valid",changed.inventory.findSpawner(changedId,items)!=null && store.unplacedSize(changedId)==1);
        check("changed inventory is not rebound to an extra block",store.stackSizeAt(changedId,changedPos)==0);

        // The block region must not touch a player that moved to another Folia region.
        PlayerState remote=new PlayerState(world.proxy); remote.inventory.setItemInMainHand(silk.clone());
        var remoteId=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        TestBlock remoteBlock=new TestBlock(world.proxy,72,70,1); var remotePos=SpawnerStore.Position.of(remoteBlock);
        check("remote recovery setup",store.create(remoteId) && store.bind(remoteId,remotePos) && items.configure(remoteBlock,remoteId));
        Break remoteEvent=new Break(remote.proxy,remoteBlock); listener.onBreak(remoteEvent); listener.onBreakFinished(remoteEvent);
        remoteEvent.cancelled=true; int accesses=remote.inventoryAccesses;
        try { Bukkit.testEntityOwnership=entity -> false; scheduler.drain(); }
        finally { Bukkit.testEntityOwnership=null; }
        eq("late rollback never reads another region's inventory",remote.inventoryAccesses,accesses);
        check("remote late cancellation leaves delivered claim valid",remote.inventory.findSpawner(remoteId,items)!=null && store.unplacedSize(remoteId)==1);

        // If the block binding cannot be saved, restore the delivered items.
        PlayerState disk=new PlayerState(world.proxy); disk.inventory.setItemInMainHand(silk.clone());
        var diskId=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        TestBlock diskBlock=new TestBlock(world.proxy,73,70,1); var diskPos=SpawnerStore.Position.of(diskBlock);
        check("late rollback disk-failure setup",store.create(diskId) && store.bind(diskId,diskPos) && items.configure(diskBlock,diskId));
        Break diskEvent=new Break(disk.proxy,diskBlock); listener.onBreak(diskEvent); listener.onBreakFinished(diskEvent);
        Files.createDirectory(path.resolve(diskId.id()+".tmp")); diskEvent.cancelled=true; scheduler.drain();
        check("failed rebind restores delivered inventory",disk.inventory.findSpawner(diskId,items)!=null && store.unplacedSize(diskId)==1);
        check("failed rebind does not expose a second claim",store.stackSizeAt(diskId,diskPos)==0);
        Files.delete(path.resolve(diskId.id()+".tmp"));

        // If restoring inventory itself partially fails, keep the claim locked.
        PlayerState failed=new PlayerState(world.proxy); failed.inventory.setItemInMainHand(silk.clone());
        var failedId=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        TestBlock failedBlock=new TestBlock(world.proxy,74,70,1); var failedPos=SpawnerStore.Position.of(failedBlock);
        check("late inventory-failure setup",store.create(failedId) && store.bind(failedId,failedPos) && items.configure(failedBlock,failedId));
        Break failedEvent=new Break(failed.proxy,failedBlock); listener.onBreak(failedEvent); listener.onBreakFinished(failedEvent);
        failed.inventory.failNextSet=true; failedEvent.cancelled=true; scheduler.drain();
        check("partial late inventory restore leaves group reserved",store.unplacedSize(failedId)==0 && store.stackSizeAt(failedId,failedPos)==0);
    }

    private static void testStacks(Path dir, FakePlugin plugin, FakeScheduler scheduler,
                                   SpawnerItems items, Messages messages) throws Exception {
        Path path=dir.resolve("stack-tests");
        SpawnerStore store=new SpawnerStore(path,LOG);
        SpawnerLootGui gui=new SpawnerLootGui(store,messages);
        SpawnerListener listener=new SpawnerListener(items,store,gui,messages,LOG);
        TestWorld world=new TestWorld(); PlayerState player=new PlayerState(world.proxy);
        TestBlock target=new TestBlock(world.proxy,3,70,3);
        SpawnerStore.Position pos=SpawnerStore.Position.of(target);
        SpawnerItems.Identity root=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity child=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity wrong=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.COW);
        check("stack identities created",store.create(root)&&store.create(child)&&store.create(wrong));
        check("stack root placed",store.bind(root,pos)&&items.configure(target,root));
        SpawnerStore.Position childPos=new SpawnerStore.Position(world.id,4,70,3);
        check("child bound before acquiring loot",store.bind(child,childPos));
        eq("child saves pre-existing loot",store.deposit(child,childPos,List.of(new ItemStack(Material.PORKCHOP,7))),SpawnerStore.Deposit.STORED);
        check("child picked up before stacking",store.unbind(child,childPos));
        // A viewer or spawn in another Folia region must not see or mutate
        // a member while its item transfer is still provisional.
        SpawnerStore.Transfer provisional=store.reserveTransfer(root,pos,child,1);
        eq("one member provisionally reserved",provisional.moved(),1);
        ExecutorService observer=Executors.newSingleThreadExecutor();
        try {
            check("reserved group cannot expose provisional storage",observer.submit(() -> store.page(root,pos,0)==null).get(5,TimeUnit.SECONDS));
            check("reserved group cannot be picked up",observer.submit(() -> !store.reservePickup(root,pos)).get(5,TimeUnit.SECONDS));
            eq("reserved group cannot receive loot",observer.submit(() -> store.deposit(root,pos,List.of(new ItemStack(Material.DIAMOND)))).get(5,TimeUnit.SECONDS),SpawnerStore.Deposit.INVALID);
            eq("reserved group cannot withdraw loot",observer.submit(() -> store.withdraw(root,pos,0,new ItemStack(Material.PORKCHOP),false,new TestInventory(null,36)).status()).get(5,TimeUnit.SECONDS),SpawnerStore.WithdrawStatus.INVALID);
        } finally { observer.shutdownNow(); }
        check("provisional transfer rolls back",store.cancelTransfer(provisional));
        check("storage reopens after transfer rollback",store.page(root,pos,0)!=null && store.unplacedSize(child)==1);
        eq("legacy whole merge can be reserved",store.reserveWholeMerge(root,pos,child),SpawnerStore.Merge.OK);
        check("legacy provisional group also hides storage",store.page(root,pos,0)==null && store.deposit(root,pos,List.of(new ItemStack(Material.DIAMOND)))==SpawnerStore.Deposit.INVALID);
        check("legacy merge rollback restores storage",store.cancelWholeMerge(root,child) && store.page(root,pos,0)!=null);
        ItemStack source=items.create(child);
        player.inventory.setItemInMainHand(source);
        Interact protectedUse=new Interact(player.proxy,target,EquipmentSlot.HAND); protectedUse.cancelled=true;
        listener.onInteract(protectedUse);
        eq("cancelled use cannot stack",store.stackSizeAt(root,pos),1);
        check("cancelled use doesn't consume item",player.inventory.getItemInMainHand()!=null);
        Interact itemDenied=new Interact(player.proxy,target,EquipmentSlot.HAND);
        itemDenied.itemUse=org.bukkit.event.Event.Result.DENY;
        listener.onInteract(itemDenied);
        eq("independently denied item use cannot stack",store.stackSizeAt(root,pos),1);
        check("independently denied item use keeps held item",items.identity(player.inventory.getItemInMainHand()).equals(child));
        player.inventory.setItemInMainHand(items.create(wrong));
        Interact wrongUse=new Interact(player.proxy,target,EquipmentSlot.HAND); listener.onInteract(wrongUse);
        check("different types are not consumed",wrongUse.cancelled && items.identity(player.inventory.getItemInMainHand()).equals(wrong));
        eq("different types never merge",store.stackSizeAt(root,pos),1);
        player.inventory.setItemInMainHand(source);
        Interact stack=new Interact(player.proxy,target,EquipmentSlot.HAND); listener.onInteract(stack); scheduler.drain();
        check("right clicking with same type consumes source",stack.cancelled && player.inventory.getItemInMainHand()==null);
        eq("two spawners now stacked",store.stackSizeAt(root,pos),2);
        eq("stack keeps baseline native attempts",target.spawner.spawnCount,4);
        eq("stack keeps baseline nearby limit",target.spawner.nearby,6);
        check("consumed identity cannot be placed twice",!store.bind(child,childPos));
        eq("each component contributes 20 pages",store.page(root,pos,0).totalPages(),40);
        eq("child's stored loot is preserved",store.page(root,pos,20).items()[0].getAmount(),7);

        Interact open=new Interact(player.proxy,target,EquipmentSlot.HAND); listener.onInteract(open); scheduler.drain();
        check("empty hand opens stacked storage",player.open!=null && player.open.getHolder() instanceof SpawnerLootGui.Holder);
        Click formerToggle=new Click(player.open,player.open,player.proxy,49,false,false); gui.onClick(formerToggle);
        scheduler.drain();
        check("former lever cannot change stacked spawner",formerToggle.cancelled && target.spawner.spawnCount==4 && target.spawner.nearby==6);
        int[] rolls={0};
        Bukkit.testLootFactory=key -> (random,context) -> {rolls[0]++;return List.of(new ItemStack(Material.PORKCHOP,3),new ItemStack(Material.BONE,2));};
        Spawn generated=new Spawn(target.spawner,entity(world.proxy,EntityType.PIG)); listener.onSpawn(generated); scheduler.drain();
        check("stacked virtual spawn cancels mob",generated.cancelled);
        eq("automatic storage generates one independent roll per spawner",rolls[0],2);
        eq("root stores proportional pork",store.page(root,pos,0).items()[0].getAmount(),6);
        eq("root stores proportional bone",store.page(root,pos,0).items()[1].getAmount(),4);
        eq("previous child loot remains separate",store.page(root,pos,20).items()[0].getAmount(),7);
        target.spawner.spawnCount=8; target.spawner.nearby=12; // former mob-mode parameters
        Spawn stale=new Spawn(target.spawner,entity(world.proxy,EntityType.PIG)); listener.onSpawn(stale);
        check("stale counts fail closed without generating loot",stale.cancelled && rolls[0]==2);
        scheduler.drain();
        check("stale counts repaired on region",target.spawner.spawnCount==4 && target.spawner.nearby==6);
        formerToggle=new Click(player.open,player.open,player.proxy,49,false,false); gui.onClick(formerToggle); scheduler.drain();
        Bukkit.testLootFactory=key -> (random,context) -> {rolls[0]++; return List.of();};
        Spawn afterClick=new Spawn(target.spawner,entity(world.proxy,EntityType.PIG));listener.onSpawn(afterClick);
        check("clicking former lever never permits physical spawning",formerToggle.cancelled && afterClick.cancelled && rolls[0]==4);
        List<ItemStack> fill=new ArrayList<>();
        for(int i=0;i<SpawnerStore.CAPACITY-2;i++) fill.add(new ItemStack(Material.STONE,64));
        eq("root component can fill completely",store.deposit(root,pos,fill),SpawnerStore.Deposit.STORED);
        eq("overflow proceeds to next component",store.deposit(root,pos,List.of(new ItemStack(Material.DIAMOND,2))),SpawnerStore.Deposit.STORED);
        eq("child existing loot preserved beside new loot",store.page(root,pos,20).items()[0].getAmount(),7);
        eq("child accepts loot when root full",store.page(root,pos,20).items()[1].getType(),Material.DIAMOND);
        TestInventory receiver=new TestInventory(null,36);
        ItemStack displayed=store.page(root,pos,20).items()[0];
        eq("can withdraw from attached storage",store.withdraw(root,pos,SpawnerStore.CAPACITY,displayed,true,receiver).amount(),1);
        eq("attached withdrawal changes correct record",store.page(root,pos,20).items()[0].getAmount(),6);
        eq("can store the withdrawn loot again",store.deposit(root,pos,List.of(new ItemStack(Material.PORKCHOP,1))),SpawnerStore.Deposit.STORED);

        SpawnerStore restarted=new SpawnerStore(path,LOG);
        eq("stack count survives restart",restarted.stackSizeAt(root,pos),2);
        eq("stacked child loot survives restart",restarted.page(root,pos,20).items()[0].getAmount(),6);
        check("child copy remains unusable after restart",!restarted.bind(child,childPos));
        ItemStack silk=new ItemStack(Material.DIAMOND_PICKAXE); ItemMeta meta=silk.getItemMeta();
        meta.addEnchant(Enchantment.SILK_TOUCH,1,true);silk.setItemMeta(meta);player.inventory.setItemInMainHand(silk);
        Break pickup=new Break(player.proxy,target);listener.onBreak(pickup);listener.onBreakFinished(pickup);scheduler.drain();
        ItemStack returned=player.inventory.findSpawner(root,items);
        check("whole group can be silk picked up",!pickup.cancelled && returned!=null && store.stackSize(root)==2);
        eq("pickup contains a real quantity", returned.getAmount(), 2);
        check("pickup uses versioned per-member claims",items.tokenized(returned));
        TestBlock moved=new TestBlock(world.proxy,15,72,15); Place placed=new Place(player.proxy,returned,moved);
        listener.onPlace(placed);listener.onPlaceFinished(placed);
        returned.setAmount(returned.getAmount()-1); // vanilla consumes one after BlockPlaceEvent
        scheduler.drain();
        SpawnerStore.Position movedPos=SpawnerStore.Position.of(moved);
        SpawnerItems.Identity placedRoot=items.identity(moved);
        check("placing one item claims one member",!placed.cancelled && child.equals(placedRoot) && store.stackSizeAt(placedRoot,movedPos)==1);
        eq("remaining item still has one backed claim",store.unplacedSize(root),1);
        eq("single placed member has one spawn count",moved.spawner.spawnCount,4);
        eq("placed member keeps its own storage",store.page(placedRoot,movedPos,0).items()[0].getAmount(),6);
        // Move the remaining item to the hand, and add it back to the placed one.
        for(int i=0;i<player.inventory.items.length;i++)if(player.inventory.items[i]==returned)player.inventory.items[i]=null;
        player.inventory.setItemInMainHand(returned);
        Interact rejoin=new Interact(player.proxy,moved,EquipmentSlot.HAND); listener.onInteract(rejoin); scheduler.drain();
        check("remaining claim rejoins placed stack",rejoin.cancelled && player.inventory.getItemInMainHand()==null);
        eq("rejoined stack has two members",store.stackSizeAt(placedRoot,movedPos),2);
        eq("rejoined stack remains bound",store.stackSizeAt(placedRoot,movedPos),2);
        eq("automatic storage retains baseline native count",moved.spawner.spawnCount,4);
        eq("rejoined child storage remains intact",store.page(placedRoot,movedPos,0).items()[0].getAmount(),6);
        eq("rejoined root storage remains intact",store.page(placedRoot,movedPos,20).items()[0].getAmount(),7);

        // Competing interactions on the same source may attach it only once.
        SpawnerItems.Identity race=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        check("race source created",store.create(race));
        ExecutorService threads=Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go=new CountDownLatch(1);
            Future<SpawnerStore.Merge> a=threads.submit(() -> {go.await();return store.merge(placedRoot,movedPos,race);});
            Future<SpawnerStore.Merge> b=threads.submit(() -> {go.await();return store.merge(placedRoot,movedPos,race);});
            go.countDown(); SpawnerStore.Merge x=a.get(), y=b.get();
            check("concurrent source cannot be attached twice",(x==SpawnerStore.Merge.OK && y==SpawnerStore.Merge.INVALID)||(y==SpawnerStore.Merge.OK && x==SpawnerStore.Merge.INVALID));
            eq("race adds exactly one",store.stackSizeAt(placedRoot,movedPos),3);
        } finally {threads.shutdownNow();}
        testStackCap(dir,plugin,world.proxy,items,messages,scheduler);
        testNestedStacks(dir,world.proxy);
        testPartialDepositFailure(dir,world.proxy);
        testFailedAttach(dir,world.proxy);
    }

    private static void testTokenItems(Path dir, FakePlugin plugin, FakeScheduler scheduler,
                                       SpawnerItems items, Messages messages) throws Exception {
        Logger quiet=Logger.getLogger("expected-token-failures"); quiet.setLevel(java.util.logging.Level.OFF);
        Path path=dir.resolve("token-items"); SpawnerStore store=new SpawnerStore(path,quiet);
        SpawnerLootGui gui=new SpawnerLootGui(store,messages);
        SpawnerListener listener=new SpawnerListener(items,store,gui,messages,quiet);
        TestWorld world=new TestWorld(); PlayerState player=new PlayerState(world.proxy);
        SpawnerItems.Identity a=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity b=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity c=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity target=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerStore.Position ap=new SpawnerStore.Position(world.id,1,70,1), bp=new SpawnerStore.Position(world.id,2,70,1);
        SpawnerStore.Position cp=new SpawnerStore.Position(world.id,3,70,1), first=new SpawnerStore.Position(world.id,4,70,1);
        check("token group records created",store.create(a)&&store.create(b)&&store.create(c)&&store.create(target));
        check("token nested roots bound",store.bind(a,ap)&&store.bind(b,bp)&&store.bind(c,cp));
        eq("token member b stores loot",store.deposit(b,bp,List.of(new ItemStack(Material.PORKCHOP,7))),SpawnerStore.Deposit.STORED);
        eq("token member c stores loot",store.deposit(c,cp,List.of(new ItemStack(Material.DIAMOND,9))),SpawnerStore.Deposit.STORED);
        check("token member c picked up",store.unbind(c,cp));
        eq("token nested child attached",store.merge(b,bp,c),SpawnerStore.Merge.OK);
        check("token subtree picked up",store.unbind(b,bp));
        eq("token nested subtree attached",store.merge(a,ap,b),SpawnerStore.Merge.OK);
        check("token nested group picked up",store.unbind(a,ap));
        var stacks=items.createStacks(a,65);
        check("65 members split at Minecraft item limit",stacks.size()==2 && stacks.get(0).getAmount()==64 && stacks.get(1).getAmount()==1);
        check("split pieces have matching metadata",stacks.get(0).isSimilar(stacks.get(1)) && items.tokenized(stacks.get(0)));
        boolean rejected=false; try{items.create(a,65);}catch(IllegalArgumentException expected){rejected=true;}
        check("oversized item stack is rejected",rejected);

        SpawnerStore.Transfer transfer=store.reserveTransfer(target,null,a,3);
        eq("all nested claims transferred provisionally",transfer.moved(),3);
        eq("transfer result OK",transfer.result(),SpawnerStore.Merge.OK);
        eq("reserved target unavailable",store.unplacedSize(target),0);
        check("nested transfer can roll back",store.cancelTransfer(transfer));
        eq("nested source restored",store.unplacedSize(a),3);
        eq("target restored after rollback",store.unplacedSize(target),1);
        SpawnerStore reload=new SpawnerStore(path,quiet);
        eq("nested rollback survives restart",reload.unplacedSize(a),3);
        eq("target rollback survives restart",reload.unplacedSize(target),1);
        SpawnerItems.Identity reservation=store.reserveOne(a,first);
        check("one member reserved",reservation!=null && !reservation.equals(a));
        eq("source blocked while placement pending",store.unplacedSize(a),0);
        check("claimed member also blocked while pending",!store.reservePickup(reservation,first));
        check("pending placement does not expose component storage",store.page(reservation,first,0)==null && store.deposit(reservation,first,List.of(new ItemStack(Material.STONE)))==SpawnerStore.Deposit.INVALID);
        eq("competing use cannot consume reserved source",store.reserveTransfer(target,null,a,1).result(),SpawnerStore.Merge.INVALID);
        check("cancelled placement restores member",store.cancelReservation(a,reservation,first));
        eq("all claims restored after cancellation",store.unplacedSize(a),3);

        // Unversioned items made before this upgrade represent an entire group.
        ItemStack legacy=items.create(a); ItemMeta legacyMeta=legacy.getItemMeta();
        legacyMeta.getPersistentDataContainer().remove(new NamespacedKey(plugin,"custom_spawner_item_version")); legacy.setItemMeta(legacyMeta);
        eq("old item recognised as legacy",items.format(legacy),SpawnerItems.ItemFormat.LEGACY);
        TestBlock oldBlock=new TestBlock(world.proxy,10,70,10); Place denied=new Place(player.proxy,legacy,oldBlock);
        listener.onPlace(denied);denied.cancelled=true;listener.onPlaceFinished(denied);
        eq("cancelled old item placement restores whole group",store.unplacedSize(a),3);
        Place oldPlace=new Place(player.proxy,legacy,oldBlock);listener.onPlace(oldPlace);listener.onPlaceFinished(oldPlace);scheduler.drain();
        SpawnerStore.Position oldPos=SpawnerStore.Position.of(oldBlock);
        check("old item places whole group",!oldPlace.cancelled && store.stackSizeAt(a,oldPos)==3);
        eq("old whole group uses baseline native count",oldBlock.spawner.spawnCount,4);
        int pork=0,diamonds=0;
        for(int page=0;page<60;page++)for(ItemStack item:store.page(a,oldPos,page).items())if(item!=null){
            if(item.getType()==Material.PORKCHOP)pork+=item.getAmount(); if(item.getType()==Material.DIAMOND)diamonds+=item.getAmount();
        }
        check("legacy group preserves every member's storage",pork==7 && diamonds==9);
        ItemStack silk=new ItemStack(Material.DIAMOND_PICKAXE);ItemMeta silkMeta=silk.getItemMeta();
        silkMeta.addEnchant(Enchantment.SILK_TOUCH,1,true);silk.setItemMeta(silkMeta);player.inventory.setItemInMainHand(silk);
        player.inventory.failNextAdd=true;
        Break insertionFailure=new Break(player.proxy,oldBlock);listener.onBreak(insertionFailure);listener.onBreakFinished(insertionFailure);
        check("partial pickup insertion failure cancels break",insertionFailure.cancelled);
        eq("partial pickup insertion rolled back",player.inventory.count(Material.SPAWNER),0);
        eq("partial pickup keeps whole bound group",store.stackSizeAt(a,oldPos),3);
        Break mining=new Break(player.proxy,oldBlock);listener.onBreak(mining);listener.onBreakFinished(mining);scheduler.drain();
        ItemStack returned=player.inventory.findSpawner(a,items);
        check("mining upgrades legacy representation to tokens",!mining.cancelled && returned!=null && items.tokenized(returned) && returned.getAmount()==3);
        // A placed tile may briefly inherit the source's identity from the item.
        TestBlock placed=new TestBlock(world.proxy,11,70,10);check("simulate source PDC on event-time tile",items.configure(placed,a));
        Place one=new Place(player.proxy,returned,placed);listener.onPlace(one);listener.onPlaceFinished(one);
        returned.setAmount(2);scheduler.drain();
        SpawnerItems.Identity leaf=items.identity(placed); SpawnerStore.Position placedPos=SpawnerStore.Position.of(placed);
        check("inherited source PDC is replaced with claimed member",leaf!=null && !leaf.equals(a) && store.stackSizeAt(leaf,placedPos)==1);
        eq("remaining split items still backed",store.unplacedSize(a),2);
        ItemStack targetItem=items.create(target);player.inventory.setItem(5,targetItem);
        player.cursor=returned.clone();
        StackClick protectedClick=new StackClick(player,5,ClickType.LEFT);protectedClick.cancelled=true;listener.onItemStack(protectedClick);
        check("cancelled inventory click cannot combine groups",store.unplacedSize(a)==2 && store.unplacedSize(target)==1);
        StackClick combine=new StackClick(player,5,ClickType.LEFT);listener.onItemStack(combine);
        check("independent item groups combine via inventory click",combine.cancelled && player.cursor==null && player.inventory.getItem(5).getAmount()==3);
        eq("combined target has three backed members",store.unplacedSize(target),3);
        eq("consumed source group cannot be reused",store.unplacedSize(a),0);
        reload=new SpawnerStore(path,quiet);
        eq("combined inventory group survives restart",reload.unplacedSize(target),3);
        eq("separately placed member survives restart",reload.stackSizeAt(leaf,placedPos),1);

        SpawnerItems.Identity extra=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        check("extra claim created",store.create(extra));player.cursor=items.create(extra);
        player.inventory.failNextSet=true; StackClick failed=new StackClick(player,5,ClickType.LEFT);listener.onItemStack(failed);
        check("inventory write failure restores both stacks",failed.cancelled && player.cursor!=null
                && player.cursor.getAmount()==1 && player.inventory.getItem(5).getAmount()==3);
        check("inventory write failure restores both groups",store.unplacedSize(extra)==1 && store.unplacedSize(target)==3);
        StackClick right=new StackClick(player,5,ClickType.RIGHT);listener.onItemStack(right);
        check("right click combines one claim",right.cancelled && player.cursor==null && player.inventory.getItem(5).getAmount()==4);
        eq("right click records one member",store.unplacedSize(target),4);
        player.cursor=items.create(extra); // an old copied item is not backed after transfer
        StackClick stale=new StackClick(player,5,ClickType.LEFT);listener.onItemStack(stale);
        check("copied stale item cannot mint a claim",stale.cancelled && store.unplacedSize(target)==4 && player.cursor!=null);
        ItemStack future=items.create(target);ItemMeta futureMeta=future.getItemMeta();
        futureMeta.getPersistentDataContainer().set(new NamespacedKey(plugin,"custom_spawner_item_version"),PersistentDataType.INTEGER,99);future.setItemMeta(futureMeta);
        TestBlock unsupported=new TestBlock(world.proxy,12,70,10);Place unknown=new Place(player.proxy,future,unsupported);listener.onPlace(unknown);
        check("unknown version cannot be mistaken for a legacy whole stack",unknown.cancelled && store.unplacedSize(target)==4);
        player.cursor=items.create(target,2);StackClick vanilla=new StackClick(player,5,ClickType.LEFT);listener.onItemStack(vanilla);
        check("same-identity pieces use vanilla merging",!vanilla.cancelled);

        // Failed tile setup refunds precisely the detached claim, not the rest of the stack.
        TestBlock bad=new TestBlock(world.proxy,13,70,10);bad.spawner.failUpdate=true;
        Place failedPlace=new Place(player.proxy,items.create(target,4),bad);listener.onPlace(failedPlace);listener.onPlaceFinished(failedPlace);scheduler.drain();
        check("failed setup refunds one item",world.lastDrop!=null && world.lastDrop.stack.getAmount()==1);
        SpawnerItems.Identity refund=items.identity(world.lastDrop.stack);
        check("refunded member is separately backed",refund!=null && store.unplacedSize(refund)==1 && store.unplacedSize(target)==3);
        check("refund owner and lifetime are protected",player.id.equals(world.lastDrop.owner) && world.lastDrop.unlimited && world.lastDrop.invulnerable);
    }

    private static void testSpawnerPurchases(Path dir, FakeScheduler scheduler, SpawnerItems items, Messages messages) {
        Logger quiet=Logger.getLogger("expected-purchase-failures");quiet.setLevel(java.util.logging.Level.OFF);
        SpawnerStore store=new SpawnerStore(dir.resolve("token-purchases"),quiet);
        BalanceData data=new BalanceData();ShardService shards=new ShardService(data.proxy);
        SpawnerShopGui shop=new SpawnerShopGui(shards,items,store,messages,quiet,p -> {});
        TestWorld world=new TestWorld();PlayerState player=new PlayerState(world.proxy);shards.give(player.id,5000);
        shop.open(player.proxy);scheduler.drain();
        shop.onClick(new Click(player.open,player.open,player.proxy,10,false,false));scheduler.drain();
        ItemStack first=player.inventory.getItem(0);SpawnerItems.Identity id=items.identity(first);
        shop.onClick(new Click(player.open,player.open,player.proxy,10,false,false));scheduler.drain();
        check("repeated purchases stack as actual items",player.inventory.getItem(0).getAmount()==2 && id.equals(items.identity(player.inventory.getItem(0))));
        eq("purchased group is fully backed",store.unplacedSize(id),2);
        eq("two purchases charged",shards.balance(player.id),3000L);
        for(int i=1;i<player.inventory.items.length;i++)player.inventory.setItem(i,new ItemStack(Material.STONE,64));
        shop.onClick(new Click(player.open,player.open,player.proxy,10,false,false));scheduler.drain();
        check("purchase fits into existing stack even without empty slot",player.inventory.getItem(0).getAmount()==3 && store.unplacedSize(id)==3);
        long before=shards.balance(player.id);player.inventory.failNextAdd=true;
        shop.onClick(new Click(player.open,player.open,player.proxy,10,false,false));scheduler.drain();
        check("failed purchase restores physical stack",player.inventory.getItem(0).getAmount()==3);
        eq("failed purchase restores group",store.unplacedSize(id),3);
        eq("failed purchase refunds shards",shards.balance(player.id),before);
    }

    private static void testNestedStacks(Path dir, World world) {
        Path path=dir.resolve("nested-stacks");
        SpawnerStore store=new SpawnerStore(path,LOG);
        SpawnerStore.Position aPos=new SpawnerStore.Position(world.getUID(),40,70,40);
        SpawnerStore.Position bPos=new SpawnerStore.Position(world.getUID(),41,70,40);
        SpawnerItems.Identity a=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity ac=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity b=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity bc=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        check("nested test records created",store.create(a)&&store.create(ac)&&store.create(b)&&store.create(bc));
        check("nested roots bound",store.bind(a,aPos)&&store.bind(b,bPos));
        eq("nested first pair merges",store.merge(a,aPos,ac),SpawnerStore.Merge.OK);
        eq("nested second pair merges",store.merge(b,bPos,bc),SpawnerStore.Merge.OK);
        eq("nested source stores items",store.deposit(b,bPos,List.of(new ItemStack(Material.DIAMOND,4))),SpawnerStore.Deposit.STORED);
        check("nested source can be picked up",store.unbind(b,bPos));
        eq("whole substack merges into root",store.merge(a,aPos,b),SpawnerStore.Merge.OK);
        eq("nested merge preserves all members",store.stackSizeAt(a,aPos),4);
        eq("nested stack has 80 pages",store.page(a,aPos,0).totalPages(),80);
        eq("nested root remains bound",store.stackSizeAt(a,aPos),4);
        int diamonds=0;for(int page=0;page<80;page++) for(ItemStack item:store.page(a,aPos,page).items())
            if(item!=null && item.getType()==Material.DIAMOND) diamonds+=item.getAmount();
        eq("nested source loot survives merge",diamonds,4);
        SpawnerStore restarted=new SpawnerStore(path,LOG);
        eq("nested parent chains survive restart",restarted.stackSizeAt(a,aPos),4);
        check("nested source copy cannot bind after restart",!restarted.bind(b,bPos));
    }

    private static void testPartialDepositFailure(Path dir, World world) throws Exception {
        Path path=dir.resolve("partial-deposit");
        Logger quiet=Logger.getLogger("expected-partial-deposit");quiet.setLevel(java.util.logging.Level.OFF);
        SpawnerStore store=new SpawnerStore(path,quiet);
        SpawnerItems.Identity root=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity child=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerStore.Position a=new SpawnerStore.Position(world.getUID(),50,70,50);
        SpawnerStore.Position b=new SpawnerStore.Position(world.getUID(),51,70,50);
        check("partial deposit records created",store.create(root)&&store.create(child)&&store.bind(root,a)&&store.bind(child,b));
        eq("pre-existing child contents stored",store.deposit(child,b,List.of(new ItemStack(Material.PORKCHOP,7))),SpawnerStore.Deposit.STORED);
        check("partial deposit child unbound",store.unbind(child,b));
        eq("partial deposit pair merged",store.merge(root,a,child),SpawnerStore.Merge.OK);
        List<ItemStack> almostFull=new ArrayList<>();
        for(int i=0;i<SpawnerStore.CAPACITY-1;i++)almostFull.add(new ItemStack(Material.STONE,64));
        almostFull.add(new ItemStack(Material.STONE,63));
        eq("root filled except one item",store.deposit(root,a,almostFull),SpawnerStore.Deposit.STORED);
        Files.createDirectory(path.resolve(child.id()+".tmp"));
        eq("multi-file batch reports failure",store.deposit(root,a,List.of(new ItemStack(Material.STONE,2))),SpawnerStore.Deposit.ERROR);
        Files.delete(path.resolve(child.id()+".tmp"));
        SpawnerStore restarted=new SpawnerStore(path,quiet);
        eq("first component may retain partial new loot",restarted.page(root,a,19).items()[44].getAmount(),64);
        eq("later component retains pre-existing loot",restarted.page(root,a,20).items()[0].getAmount(),7);
        check("failed later write did not invent loot",restarted.page(root,a,20).items()[1]==null);
    }

    private static void testFailedAttach(Path dir, World world) throws Exception {
        Path path=dir.resolve("stack-fail");
        Logger quiet=Logger.getLogger("expected-stack-io-failure");quiet.setLevel(java.util.logging.Level.OFF);
        SpawnerStore store=new SpawnerStore(path,quiet);
        SpawnerItems.Identity root=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerItems.Identity child=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.PIG);
        SpawnerStore.Position pos=new SpawnerStore.Position(world.getUID(),1,65,1);
        SpawnerStore.Position other=new SpawnerStore.Position(world.getUID(),2,65,1);
        check("failure test stack created",store.create(root)&&store.bind(root,pos)&&store.create(child));
        Files.createDirectory(path.resolve(child.id()+".tmp"));
        eq("failed parent write refuses merge",store.merge(root,pos,child),SpawnerStore.Merge.ERROR);
        eq("failed merge leaves count untouched",store.stackSizeAt(root,pos),1);
        Files.delete(path.resolve(child.id()+".tmp"));
        check("failed merge leaves source usable",store.bind(child,other));
        check("source can be unbound",store.unbind(child,other));
        check("merge succeeds once disk recovers",store.merge(root,pos,child)==SpawnerStore.Merge.OK);
        java.util.Properties corrupt=new java.util.Properties();
        try(var in=Files.newInputStream(path.resolve(child.id()+".properties"))){corrupt.load(in);}
        corrupt.setProperty("parent",UUID.randomUUID().toString());
        try(var out=Files.newOutputStream(path.resolve(child.id()+".properties"))){corrupt.store(out,"bad parent");}
        SpawnerStore broken=new SpawnerStore(path,quiet);
        eq("corrupt parent graph fails closed",broken.stackSizeAt(root,pos),0);
        check("corrupt graph cannot permit duplicate placement",!broken.bind(child,other));
    }

    private static void testStackCap(Path dir, FakePlugin plugin, World world, SpawnerItems items,
                                     Messages messages, FakeScheduler scheduler) throws Exception {
        Path path=dir.resolve("stack-cap");
        SpawnerStore store=new SpawnerStore(path,LOG);
        SpawnerLootGui gui=new SpawnerLootGui(store,messages);
        SpawnerListener listener=new SpawnerListener(items,store,gui,messages,LOG);
        TestBlock block=new TestBlock(world,200,80,200); SpawnerStore.Position pos=SpawnerStore.Position.of(block);
        SpawnerItems.Identity root=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.SHEEP);
        check("cap root created",store.create(root)&&store.bind(root,pos));
        boolean all=true;
        for(int n=1;n<SpawnerStore.MAX_STACK-1;n++) {
            SpawnerItems.Identity id=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.SHEEP);
            all &= store.create(id) && store.merge(root,pos,id)==SpawnerStore.Merge.OK;
        }
        check("can stack through 1023",all);
        eq("one slot remains",store.stackSizeAt(root,pos),1023);
        SpawnerItems.Identity pair=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.SHEEP);
        SpawnerItems.Identity pairChild=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.SHEEP);
        SpawnerStore.Position pairPos=new SpawnerStore.Position(world.getUID(),202,80,200);
        check("two-stack source created",store.create(pair)&&store.create(pairChild)&&store.bind(pair,pairPos));
        eq("two-stack source assembled",store.merge(pair,pairPos,pairChild),SpawnerStore.Merge.OK);
        check("two-stack source picked up",store.unbind(pair,pairPos));
        eq("partial source group rejected at cap",store.merge(root,pos,pair),SpawnerStore.Merge.FULL);
        eq("rejected source group intact",store.stackSize(pair),2);
        eq("target untouched by rejection",store.stackSizeAt(root,pos),1023);
        SpawnerItems.Identity last=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.SHEEP);
        check("last source created",store.create(last));
        eq("single source reaches exact cap",store.merge(root,pos,last),SpawnerStore.Merge.OK);
        eq("exact stack cap",store.stackSizeAt(root,pos),1024);
        SpawnerItems.Identity extra=new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.SHEEP);
        check("extra item created",store.create(extra));
        eq("1025th is refused",store.merge(root,pos,extra),SpawnerStore.Merge.FULL);
        SpawnerStore.Position other=new SpawnerStore.Position(world.getUID(),201,80,200);
        check("rejected item remains usable",store.bind(extra,other));
        check("max stack parameters configured",items.configure(block,root,1024));
        eq("1024 stack keeps baseline attempts",block.spawner.spawnCount,4);
        eq("1024 stack keeps baseline nearby limit",block.spawner.nearby,6);
        check("automatic counts can be reapplied",items.updateCounts(block,root,1024));
        int[] rolls={0}; Bukkit.testLootFactory=key -> (random,context) -> {rolls[0]++;return List.of(new ItemStack(Material.DIAMOND,1));};
        Spawn event=new Spawn(block.spawner,entity(world,EntityType.SHEEP));listener.onSpawn(event);scheduler.drain();
        int diamonds=0;for(ItemStack stack:store.page(root,pos,0).items())if(stack!=null && stack.getType()==Material.DIAMOND)diamonds+=stack.getAmount();
        eq("1024 independent virtual rolls",rolls[0],1024);
        eq("1024 generated items stored without overflow",diamonds,1024);
        SpawnerStore restarted=new SpawnerStore(path,LOG);
        eq("1024 stack survives restart",restarted.stackSizeAt(root,pos),1024);
        eq("1024 stack storage pages survive",restarted.page(root,pos,0).totalPages(),20480);
        PlayerState miner=new PlayerState(world);ItemStack silk=new ItemStack(Material.DIAMOND_PICKAXE);
        ItemMeta meta=silk.getItemMeta();meta.addEnchant(Enchantment.SILK_TOUCH,1,true);silk.setItemMeta(meta);
        miner.inventory.setItemInMainHand(silk);
        for(int i=16;i<36;i++)miner.inventory.setItem(i,new ItemStack(Material.STONE,64));
        Break tooFull=new Break(miner.proxy,block);listener.onBreak(tooFull);listener.onBreakFinished(tooFull);
        check("1024 pickup needs 16 free slots",tooFull.cancelled && store.stackSizeAt(root,pos)==1024);
        miner.inventory.setItem(16,null);
        Break pickup=new Break(miner.proxy,block);listener.onBreak(pickup);listener.onBreakFinished(pickup);
        check("1024 pickup fits in 16 slots",!pickup.cancelled);
        eq("1024 physical spawner items returned",miner.inventory.count(Material.SPAWNER),1024);
        int stackCount=0;boolean sizes=true;
        for(ItemStack item:miner.inventory.items)if(item!=null && item.getType()==Material.SPAWNER){stackCount++;sizes &= item.getAmount()==64 && items.tokenized(item);}
        check("all pickup stacks obey item maximum",stackCount==16 && sizes);
        restarted=new SpawnerStore(path,LOG);
        eq("large unplaced group survives restart",restarted.unplacedSize(root),1024);
    }

    private static void testRegionScheduler(World world) throws Exception {
        Field folia = PlatformScheduler.class.getDeclaredField("regionScheduling");
        Field getter = PlatformScheduler.class.getDeclaredField("regionSchedulerGet");
        Field run = PlatformScheduler.class.getDeclaredField("regionRun");
        folia.setAccessible(true); getter.setAccessible(true); run.setAccessible(true);
        Object oldFolia = folia.get(null), oldGetter = getter.get(null), oldRun = run.get(null);
        try {
            folia.set(null, true);
            getter.set(null, SpawnerTest.class.getMethod("testRegion"));
            run.set(null, TestRegion.class.getMethod("run", Plugin.class, Location.class, java.util.function.Consumer.class));
            Location location = new Location(world, 100, 70, -100);
            boolean[] executed = {false};
            PlatformScheduler.runForLocation(location, () -> executed[0] = true);
            check("region scheduling is deferred", !executed[0] && TEST_REGION.location == location);
            TEST_REGION.task.accept(null);
            check("region-owned task runs", executed[0]);
            getter.set(null, null);
            boolean rejected = false;
            try { PlatformScheduler.runForLocation(location, () -> {}); }
            catch (IllegalStateException expected) { rejected = true; }
            check("missing region scheduler fails closed", rejected);
        } finally {
            folia.set(null, oldFolia); getter.set(null, oldGetter); run.set(null, oldRun);
        }
    }

    private static final TestRegion TEST_REGION = new TestRegion();
    public static TestRegion testRegion() { return TEST_REGION; }
    public static final class TestRegion {
        Location location; java.util.function.Consumer<Object> task;
        public Object run(Plugin plugin, Location location, java.util.function.Consumer<Object> task) {
            this.location = location; this.task = task; return null;
        }
    }

    private static void testMarketGuards(BalanceData data, Player player, Messages messages, SpawnerItems items) {
        VeltryxConfig config = new VeltryxConfig(new org.bukkit.configuration.file.YamlConfiguration());
        EconomyService economy = new EconomyService(data.proxy, config);
        AhService ah = new AhService(data.proxy, economy, messages, config);
        OrderService orders = new OrderService(data.proxy, economy, messages, config);
        eq("legacy material-only auction cannot strip spawner identity", ah.list(player, "SPAWNER", 1, 100).templateKey(), "spawner.market-disabled");
        ItemStack previous = player.getInventory().getItem(35);
        ItemStack custom = items.create(new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.COW));
        player.getInventory().setItem(35, custom);
        long now = System.currentTimeMillis();
        data.orders.add(new BuyOrder("old-spawner-order", UUID.randomUUID(), "OldBuyer", "SPAWNER",
                1, 0, 100, now, now + 60_000, false));
        eq("old spawner orders are now auction-only", orders.fill(player, "old-spawner-order", 1).templateKey(), "spawner.auction-only");
        check("rejected spawner retains its identity", items.identity(player.getInventory().getItem(35)) != null);
        player.getInventory().setItem(35, previous);
    }

    private static void testFullAndConcurrent(Path dir, FakePlugin plugin, World world, SpawnerStore store, SpawnerItems items) throws Exception {
        SpawnerItems.Identity id = new SpawnerItems.Identity(UUID.randomUUID(), SpawnerType.COW);
        SpawnerStore.Position pos = new SpawnerStore.Position(world.getUID(), 20, 70, 20);
        check("bulk storage created", store.create(id)); check("bulk storage bound", store.bind(id,pos));
        List<ItemStack> fill = new ArrayList<>();
        for (int i=0;i<SpawnerStore.CAPACITY;i++) fill.add(new ItemStack(Material.STONE,64));
        eq("all twenty pages accept loot", store.deposit(id,pos,fill), SpawnerStore.Deposit.STORED);
        eq("last slot of page 20 populated", store.page(id,pos,19).items()[44].getAmount(),64);
        eq("full inventory rejects entire roll", store.deposit(id,pos,List.of(new ItemStack(Material.STONE,1))), SpawnerStore.Deposit.FULL);
        TestInventory receiver = new TestInventory(null,36);
        ItemStack displayed = store.page(id,pos,19).items()[44];
        eq("single item withdrawal from page 20", store.withdraw(id,pos,899,displayed,true,receiver).amount(),1);
        eq("overflowing multi-item roll is atomic", store.deposit(id,pos,List.of(new ItemStack(Material.STONE,1),new ItemStack(Material.DIAMOND,1))),SpawnerStore.Deposit.FULL);
        eq("rejected roll did not partially fill", store.page(id,pos,19).items()[44].getAmount(),63);
        eq("available space accepts a fitting roll", store.deposit(id,pos,List.of(new ItemStack(Material.STONE,1))),SpawnerStore.Deposit.STORED);
        SpawnerStore reopened = new SpawnerStore(dir.resolve("spawners"), LOG);
        eq("last page survives restart", reopened.page(id,pos,19).items()[44].getAmount(),64);

        SpawnerItems.Identity concurrent = new SpawnerItems.Identity(UUID.randomUUID(),SpawnerType.ZOMBIE);
        SpawnerStore.Position p = new SpawnerStore.Position(world.getUID(),21,70,20);
        check("concurrent test created", store.create(concurrent) && store.bind(concurrent,p));
        eq("concurrent stack stored",store.deposit(concurrent,p,List.of(new ItemStack(Material.BONE,64))),SpawnerStore.Deposit.STORED);
        ItemStack sameDisplay = store.page(concurrent,p,0).items()[0];
        TestInventory a=new TestInventory(null,36), b=new TestInventory(null,36);
        ExecutorService executor=Executors.newFixedThreadPool(2);
        try {
            CountDownLatch go=new CountDownLatch(1);
            Future<SpawnerStore.Withdrawal> one=executor.submit(() -> {go.await(); return store.withdraw(concurrent,p,0,sameDisplay,false,a);});
            Future<SpawnerStore.Withdrawal> two=executor.submit(() -> {go.await(); return store.withdraw(concurrent,p,0,sameDisplay,false,b);});
            go.countDown();
            eq("concurrent viewers cannot duplicate loot",one.get().amount()+two.get().amount(),64);
            eq("stored stack removed once",store.page(concurrent,p,0).items()[0],null);
        } finally { executor.shutdownNow(); }
    }

    private static void testAllMobTables(Path dir, FakePlugin plugin, World world, SpawnerStore store,
                                         SpawnerItems items, SpawnerListener listener, SpawnerLootGui gui,
                                         FakeScheduler scheduler) {
        final String[] key = {null};
        Bukkit.testLootFactory = k -> { key[0]=k.toString(); return (random,context) -> List.of(new ItemStack(Material.DIAMOND,1)); };
        int x=30;
        for (SpawnerType type : SpawnerType.values()) {
            SpawnerItems.Identity id=new SpawnerItems.Identity(UUID.randomUUID(),type);
            TestBlock block=new TestBlock(world,x++,70,40); SpawnerStore.Position position=SpawnerStore.Position.of(block);
            check("create and bind " + type,store.create(id) && store.bind(id,position) && items.configure(block,id));
            Spawn event=new Spawn(block.spawner,entity(world,type.entityType())); listener.onSpawn(event); scheduler.drain();
            check("automatic storage intercepts " + type,event.cancelled);
            eq("correct table " + type,key[0],"minecraft:"+type.lootTable());
            eq("generated loot stored " + type,store.page(id,position,0).items()[0].getType(),Material.DIAMOND);
        }
    }

    private static void testDiskFailure(Path dir, FakePlugin plugin, ShardService shards, Messages messages,
                                        Player player, PlayerState state, FakeScheduler scheduler, SpawnerItems items) throws Exception {
        Path regularFile=dir.resolve("not-a-directory"); Files.writeString(regularFile,"x");
        Logger expectedFailure = Logger.getLogger("spawner-test-expected-disk-failure");
        expectedFailure.setLevel(java.util.logging.Level.OFF);
        SpawnerStore failing=new SpawnerStore(regularFile,expectedFailure);
        SpawnerShopGui broken=new SpawnerShopGui(shards,items,failing,messages,expectedFailure,p -> {});
        shards.give(state.id,5000); long before=shards.balance(state.id);
        broken.open(player); scheduler.drain();
        int count=state.inventory.count(Material.SPAWNER);
        Click click=new Click(state.open,state.open,player,10,false,false); broken.onClick(click); scheduler.drain();
        eq("failed storage refunds shards",shards.balance(state.id),before);
        eq("failed storage gives no spawner",state.inventory.count(Material.SPAWNER),count);
    }

    private static Entity entity(World world, EntityType type) {
        return (Entity)Proxy.newProxyInstance(Entity.class.getClassLoader(),new Class<?>[]{Entity.class},(o,m,a) -> switch(m.getName()) {
            case "getType" -> type; case "getWorld" -> world; case "getLocation" -> new Location(world,4,70,8); default -> defaults(m.getReturnType());
        });
    }
    private static ItemStack[] cloneItems(ItemStack[] input) { ItemStack[] out=new ItemStack[input.length]; for(int i=0;i<input.length;i++)out[i]=input[i]==null?null:input[i].clone(); return out; }
    private static void check(String name, boolean condition){if(condition)passed++;else{failed++;System.out.println("FAIL "+name);}}
    private static void eq(String name,Object actual,Object expected){check(name+" expected="+expected+" actual="+actual,Objects.equals(actual,expected));}
    private static Object defaults(Class<?> t){if(!t.isPrimitive() || t==void.class)return null;if(t==boolean.class)return false;if(t==long.class)return 0L;if(t==double.class)return 0d;if(t==float.class)return 0f;return 0;}

    private static final class FakePlugin extends JavaPlugin {
        final Path dir; FakePlugin(Path dir){this.dir=dir;}
        @Override public java.io.File getDataFolder(){return dir.toFile();}
        @Override public Logger getLogger(){return LOG;}
        @Override public java.io.InputStream getResource(String name){try{return Files.newInputStream(RES.resolve(name));}catch(Exception e){return null;}}
    }
    private static final class FakeScheduler implements BukkitScheduler {
        final Deque<Runnable> tasks=new ArrayDeque<>();
        BukkitTask add(Runnable r){tasks.add(r);return () -> {};}
        public BukkitTask runTask(Plugin p,Runnable r){return add(r);} public BukkitTask runTaskAsynchronously(Plugin p,Runnable r){return add(r);}
        public BukkitTask runTaskLater(Plugin p,Runnable r,long delay){return add(r);}
        public BukkitTask runTaskTimer(Plugin p,Runnable r,long delay,long period){return () -> {};}
        void drain(){int count=0;while(!tasks.isEmpty()){if(++count>10000)throw new IllegalStateException("scheduler loop");tasks.removeFirst().run();}}
    }
    private static final class TestInventory implements PlayerInventory {
        final InventoryHolder holder; final ItemStack[] items; boolean failNextSet, failNextAdd, failNextRead;
        TestInventory(InventoryHolder holder,int size){this.holder=holder;items=new ItemStack[size];}
        public void setItem(int slot,ItemStack item){items[slot]=item;if(failNextSet){failNextSet=false;throw new IllegalStateException("injected slot failure");}} public ItemStack getItem(int slot){return items[slot];}
        public int getSize(){return items.length;} public ItemStack[] getContents(){return items;} public InventoryHolder getHolder(){return holder;}
        public ItemStack[] getStorageContents(){if(failNextRead){failNextRead=false;throw new IllegalStateException("injected read failure");}return items;}
        public ItemStack getChestplate(){return null;} public ItemStack getItemInMainHand(){return items[0];} public void setItemInMainHand(ItemStack item){items[0]=item;}
        public HashMap<Integer,ItemStack> addItem(ItemStack... added){
            if(failNextAdd){failNextAdd=false;boolean inserted=false;
                for(ItemStack item:items)if(item!=null && item.isSimilar(added[0]) && item.getAmount()<item.getMaxStackSize()){
                    item.setAmount(item.getAmount()+1);inserted=true;break;
                }
                if(!inserted){int slot=firstEmpty();if(slot>=0)items[slot]=added[0].clone();}
                throw new IllegalStateException("injected partial insertion");}
            HashMap<Integer,ItemStack> left=new HashMap<>();
            for(int n=0;n<added.length;n++){
                ItemStack item=added[n]; int amount=item.getAmount(); int max=item.getMaxStackSize();
                for(ItemStack current:items) if(current!=null && current.getType()!=Material.AIR && current.isSimilar(item) && current.getAmount()<max){
                    int add=Math.min(amount,max-current.getAmount());current.setAmount(current.getAmount()+add);amount-=add;if(amount==0)break;
                }
                for(int i=0;i<items.length && amount>0;i++)if(items[i]==null || items[i].getType()==Material.AIR || items[i].getAmount()<=0){
                    int add=Math.min(amount,max);items[i]=item.clone();items[i].setAmount(add);amount-=add;
                }
                if(amount>0){ItemStack remainder=item.clone();remainder.setAmount(amount);left.put(n,remainder);}
            }
            return left;
        }
        int count(Material material){int n=0;for(ItemStack item:items)if(item!=null&&item.getType()==material)n+=item.getAmount();return n;}
        ItemStack last(Material material){ItemStack result=null;for(ItemStack item:items)if(item!=null&&item.getType()==material)result=item;return result;}
        ItemStack findSpawner(SpawnerItems.Identity id,SpawnerItems factory){for(ItemStack item:items)if(id.equals(factory.identity(item)))return item;return null;}
    }
    private static final class TestView implements InventoryView {
        final Inventory top,bottom; TestView(Inventory top,Inventory bottom){this.top=top;this.bottom=bottom;}
        public Inventory getTopInventory(){return top;} public Inventory getBottomInventory(){return bottom;}
        public ItemStack getCursor(){return null;} public void setCursor(ItemStack stack){}
    }
    private static final class PlayerState implements InvocationHandler {
        final UUID id=UUID.randomUUID(); final TestInventory inventory=new TestInventory(null,36); final World world;
        final Player proxy; Inventory open; ItemStack cursor; boolean allowShards=true; int inventoryAccesses;
        PlayerState(World world){this.world=world;proxy=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},this);}
        public Object invoke(Object o,Method m,Object[] a){return switch(m.getName()){
            case "getUniqueId" -> id; case "getName" -> "Alex"; case "isOnline" -> true;
            case "hasPermission" -> !"veltryx.shards".equals(a[0]) || allowShards;
            case "getInventory" -> {inventoryAccesses++; yield inventory;} case "getWorld" -> world; case "getLocation" -> new Location(world,4,70,8);
            case "setItemOnCursor" -> {cursor=(ItemStack)a[0];yield null;} case "getItemOnCursor" -> cursor;
            case "openInventory" -> {open=(Inventory)a[0];yield new TestView(open,inventory);}
            case "getOpenInventory" -> new TestView(open,inventory); case "closeInventory" -> {open=null;yield null;}
            case "equals" -> o==a[0]; case "hashCode" -> id.hashCode(); default -> defaults(m.getReturnType());
        };}
    }
    private static final class BalanceData implements InvocationHandler {
        final Map<UUID,Long> balances=new HashMap<>(); final List<BuyOrder> orders=new ArrayList<>();
        final DataStore proxy=(DataStore)Proxy.newProxyInstance(DataStore.class.getClassLoader(),new Class<?>[]{DataStore.class},this);
        public Object invoke(Object o,Method m,Object[] a){return switch(m.getName()){
            case "shards" -> balances.getOrDefault((UUID)a[0],0L); case "setShards" -> {balances.put((UUID)a[0],(Long)a[1]);yield null;}
            case "allBuyOrders" -> orders;
            default -> defaults(m.getReturnType());
        };}
    }
    private record TestChunk(World world, int x, int z) implements Chunk {
        public World getWorld() { return world; }
        public int getX() { return x; }
        public int getZ() { return z; }
    }
    private static final class TestWorld implements InvocationHandler {
        final UUID id=UUID.randomUUID();
        final World proxy=(World)Proxy.newProxyInstance(World.class.getClassLoader(),new Class<?>[]{World.class},this);
        DropState lastDrop; final Map<String, Block> blocks = new HashMap<>();
        final Set<String> unloaded = new HashSet<>();
        int chunkChecks, blockReads;
        public Object invoke(Object o,Method m,Object[] a){return switch(m.getName()) {
            case "getUID" -> id;
            case "isChunkLoaded" -> {chunkChecks++; yield !unloaded.contains(a[0] + ":" + a[1]);}
            case "getBlockAt" -> {blockReads++; yield blocks.get(a[0] + ":" + a[1] + ":" + a[2]);}
            case "dropItemNaturally" -> {lastDrop=new DropState((ItemStack)a[1]);yield lastDrop.proxy;}
            default -> defaults(m.getReturnType());
        };}
    }
    private static final class DropState implements InvocationHandler {
        final ItemStack stack; UUID owner; boolean unlimited, invulnerable;
        final org.bukkit.entity.Item proxy=(org.bukkit.entity.Item)Proxy.newProxyInstance(
                org.bukkit.entity.Item.class.getClassLoader(),new Class<?>[]{org.bukkit.entity.Item.class},this);
        DropState(ItemStack stack){this.stack=stack;}
        public Object invoke(Object o,Method m,Object[] a){return switch(m.getName()) {
            case "getItemStack" -> stack; case "setOwner" -> {owner=(UUID)a[0];yield null;}
            case "setUnlimitedLifetime" -> {unlimited=(boolean)a[0];yield null;}
            case "setInvulnerable" -> {invulnerable=(boolean)a[0];yield null;}
            default -> defaults(m.getReturnType());
        };}
    }
    private static final class TestBlock implements Block {
        final World world; final int x,y,z; Material type=Material.SPAWNER; TestSpawner spawner;
        TestBlock(World world,int x,int y,int z){this.world=world;this.x=x;this.y=y;this.z=z;spawner=new TestSpawner(this);
            if (Proxy.isProxyClass(world.getClass()) && Proxy.getInvocationHandler(world) instanceof TestWorld test) test.blocks.put(x+":"+y+":"+z,this); }
        public Material getType(){return type;} public Block getRelative(BlockFace face){return null;} public Location getLocation(){return new Location(world,x,y,z);}
        public BlockData getBlockData(){return null;} public BlockState getState(){return spawner;} public void setType(Material t){type=t;}
        public boolean breakNaturally(){return false;} public boolean breakNaturally(ItemStack tool,boolean effect){return false;}
        public World getWorld(){return world;} public int getX(){return x;} public int getY(){return y;} public int getZ(){return z;}
    }
    private static final class TestSpawner implements CreatureSpawner {
        final TestBlock block; final StubPersistentDataContainer pdc=new StubPersistentDataContainer();
        EntityType type; int spawnCount=4, nearby=6; boolean failUpdate; SpawnerEntry entry; List<SpawnerEntry> potentials=List.of();
        TestSpawner(TestBlock block){this.block=block;} public Block getBlock(){return block;} public boolean update(boolean force,boolean physics){return !failUpdate;}
        public int getSpawnCount(){return spawnCount;} public void setSpawnCount(int n){spawnCount=n;}
        public int getMaxNearbyEntities(){return nearby;} public void setMaxNearbyEntities(int n){nearby=n;}
        public void setSpawnedType(EntityType type){this.type=type;} public EntityType getSpawnedType(){return type;}
        public EntitySnapshot getSpawnedEntity(){return () -> type;} public void setSpawnedEntity(SpawnerEntry entry){this.entry=entry;}
        public void setPotentialSpawns(Collection<SpawnerEntry> entries){potentials=new ArrayList<>(entries);}
        public PersistentDataContainer getPersistentDataContainer(){return pdc;}
    }
    private static final class Click extends InventoryClickEvent {
        final Inventory top,clicked;final Player player;final int slot;final boolean right,shift;boolean cancelled;
        Click(Inventory top,Inventory clicked,Player player,int slot,boolean right,boolean shift){this.top=top;this.clicked=clicked;this.player=player;this.slot=slot;this.right=right;this.shift=shift;}
        public Inventory getInventory(){return top;}public Inventory getClickedInventory(){return clicked;}public HumanEntity getWhoClicked(){return player;}
        public int getSlot(){return slot;}public boolean isRightClick(){return right;}public boolean isShiftClick(){return shift;}
        public void setCancelled(boolean value){cancelled=value;}public boolean isCancelled(){return cancelled;}
    }
    private static final class StackClick extends InventoryClickEvent {
        final PlayerState player; final int slot; final ClickType click; boolean cancelled;
        StackClick(PlayerState player,int slot,ClickType click){this.player=player;this.slot=slot;this.click=click;}
        public Inventory getInventory(){return player.inventory;} public Inventory getClickedInventory(){return player.inventory;}
        public HumanEntity getWhoClicked(){return player.proxy;} public int getSlot(){return slot;}
        public ClickType getClick(){return click;} public ItemStack getCursor(){return player.cursor;}
        public void setCancelled(boolean value){cancelled=value;} public boolean isCancelled(){return cancelled;}
    }
    private static final class Drag extends InventoryDragEvent {
        final Inventory top,bottom;boolean cancelled;Drag(Inventory top,Inventory bottom){this.top=top;this.bottom=bottom;}
        public InventoryView getView(){return new TestView(top,bottom);}public void setCancelled(boolean value){cancelled=value;}
    }
    private static final class Place extends BlockPlaceEvent {
        final Player player;final ItemStack item;final Block block;boolean cancelled,canBuild=true;
        Place(Player player,ItemStack item,Block block){this.player=player;this.item=item;this.block=block;}
        public Player getPlayer(){return player;}public ItemStack getItemInHand(){return item;}public Block getBlockPlaced(){return block;}
        public boolean canBuild(){return canBuild;}public void setCancelled(boolean value){cancelled=value;}public boolean isCancelled(){return cancelled;}
    }
    private static final class Break extends BlockBreakEvent {
        final Player player;final Block block;boolean cancelled,dropItems=true;int xp=10;
        Break(Player player,Block block){this.player=player;this.block=block;}public Player getPlayer(){return player;}public Block getBlock(){return block;}
        public void setDropItems(boolean b){dropItems=b;}public void setExpToDrop(int n){xp=n;}
        public void setCancelled(boolean b){cancelled=b;}public boolean isCancelled(){return cancelled;}
    }
    private static final class Interact extends PlayerInteractEvent {
        final Player player;final Block block;final EquipmentSlot hand;boolean cancelled;
        org.bukkit.event.Event.Result itemUse=org.bukkit.event.Event.Result.DEFAULT;
        Interact(Player player,Block block,EquipmentSlot hand){this.player=player;this.block=block;this.hand=hand;}
        public Player getPlayer(){return player;}public Block getClickedBlock(){return block;}public Action getAction(){return Action.RIGHT_CLICK_BLOCK;}
        public EquipmentSlot getHand(){return hand;}public org.bukkit.event.Event.Result useItemInHand(){return itemUse;}
        public void setCancelled(boolean b){cancelled=b;}public boolean isCancelled(){return cancelled;}
    }
    private static final class Spawn extends SpawnerSpawnEvent {
        final CreatureSpawner spawner;final Entity entity;boolean cancelled;
        Spawn(CreatureSpawner spawner,Entity entity){this.spawner=spawner;this.entity=entity;}
        public CreatureSpawner getSpawner(){return spawner;}public Entity getEntity(){return entity;}
        public void setCancelled(boolean b){cancelled=b;}public boolean isCancelled(){return cancelled;}
    }
    private static final class Explode extends EntityExplodeEvent {
        final List<Block> blocks; Explode(List<Block> blocks){this.blocks=blocks;} public List<Block> blockList(){return blocks;}
    }
}
