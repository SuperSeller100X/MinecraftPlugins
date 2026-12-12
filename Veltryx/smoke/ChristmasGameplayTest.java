package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.christmas.*;
import dev.superseller.veltryx.collectibles.*;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.market.AhService;
import dev.superseller.veltryx.shards.ShardService;
import dev.superseller.veltryx.shop.SellPrices;
import dev.superseller.veltryx.shop.SellService;
import dev.superseller.veltryx.storage.YamlDataStore;
import dev.superseller.veltryx.util.PlatformScheduler;
import java.lang.reflect.Proxy;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;

/** In-memory GUI, transfer, sale and ownership doubles (not a running server). */
public final class ChristmasGameplayTest {
    private static int passed;
    public static void main(String[] args) throws Exception {
        Path dir=Files.createTempDirectory("christmas-gameplay-");
        try { exercise(dir); }
        finally {
            Bukkit.testScheduler=null; Bukkit.testInventoryFactory=null;
            try(var paths=Files.walk(dir)){paths.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(Exception ignored){}});}
        }
        System.out.println("Christmas GUI, sale and item-protection doubles: "+passed+" passed.");
    }
    private static void exercise(Path dir) throws Exception {
        Scheduler scheduler=new Scheduler(); Bukkit.testScheduler=scheduler;
        Bukkit.testInventoryFactory=(holder,size)->new Inv(holder,size,InventoryType.CHEST);
        PluginDouble plugin=new PluginDouble(dir); PlatformScheduler.init(plugin);
        Messages messages=new Messages(plugin); messages.reload();
        var data=new YamlDataStore(dir.toFile(),plugin.getLogger()); data.load();
        var clock=new ChristmasClock(Clock.fixed(Instant.parse("2026-12-24T10:00:00Z"),ZoneOffset.UTC));
        var progress=new ChristmasProgress(dir.resolve("christmas.properties"),clock,plugin.getLogger()); progress.load();
        var shards=new ShardService(data); var advent=new AdventService(clock,progress,data,shards,plugin.getLogger());
        var adventGui=new AdventCommand(clock,advent,messages);
        var catalogue=new CollectibleCatalog(); var items=new CollectibleItems(data);
        var guard=new CollectibleProtection(items,progress);
        var gui=new CollectiblesGui(catalogue,items,data,progress,messages);
        Viewer alice=new Viewer("Alice"), bob=new Viewer("Bob");
        progress.joined(alice.id,alice.player); progress.joined(bob.id,bob.player);
        check("calendar command opens",adventGui.onCommand(alice.player,command(),"adventcalender",new String[0]));
        eq("calendar has 27 slots",alice.top.getSize(),27);
        Click day24=new Click(alice,alice.top,23,23,ClickType.LEFT,false,-1); guard.onClick(day24); adventGui.onClick(day24);
        check("calendar click cancelled",day24.isCancelled());
        check("day 24 unlocks persistent hat ownership",data.ownsCollectible(alice.id,"christmas_hat"));
        check("other player does not gain ownership",!data.ownsCollectible(bob.id,"christmas_hat"));
        gui.onCommand(alice.player,command(),"collectibles",new String[0]); scheduler.drain();
        check("collectibles list shows owned entry",alice.top.getItem(0)!=null);
        Click select=new Click(alice,alice.top,0,0,ClickType.LEFT,false,-1); guard.onClick(select);
        check("preview is not mistaken for a bound item",!select.isCancelled()); gui.onClick(select); scheduler.drain();
        check("selected collectible has a Give button",alice.top.getItem(15)!=null);
        Click give=new Click(alice,alice.top,15,15,ClickType.LEFT,false,-1); guard.onClick(give); gui.onClick(give);
        ItemStack hat=alice.inventory.getItem(0);
        check("Give delivers one item",hat!=null && hat.getAmount()==1);
        check("hat is a leather cap with its custom item model",hat.getType()==Material.LEATHER_HELMET
                && catalogue.find("christmas_hat").model().equals(hat.getItemMeta().getItemModel()));
        check("item carries a protected owner marker",CollectibleItems.marked(hat));
        check("owner can possess hat",items.validFor(hat,alice.id));
        check("another player cannot possess hat",!items.validFor(hat,bob.id));
        check("hat wears on head without an armor asset",hat.getItemMeta().hasEquippable()
                && hat.getItemMeta().getEquippable().getSlot()==EquipmentSlot.HEAD
                && hat.getItemMeta().getEquippable().getModel()==null);
        Click repeat=new Click(alice,alice.top,15,15,ClickType.LEFT,false,-1); guard.onClick(repeat); gui.onClick(repeat);
        check("cooldown prevents a second item",alice.inventory.getItem(1)==null);
        ItemStack legacy=hat.withType(Material.PAPER);
        var legacyMeta=legacy.getItemMeta();
        legacyMeta.getPersistentDataContainer().set(org.bukkit.NamespacedKey.fromString("other:custom"),
                org.bukkit.persistence.PersistentDataType.STRING,"retained");
        legacyMeta.lore(List.of(net.kyori.adventure.text.Component.text("custom lore"))); legacy.setItemMeta(legacyMeta);
        alice.inventory.setItem(2,legacy); guard.sanitize(alice.player);
        ItemStack migrated=alice.inventory.getItem(2);
        check("owned paper hat migrates before invalid-item cleanup",migrated!=null && migrated.getType()==Material.LEATHER_HELMET && items.validFor(migrated,alice.id));
        check("legacy conversion preserves all item metadata",migrated.withType(Material.PAPER).isSimilar(legacy));
        ItemStack oldBundle=new ItemStack(Material.BUNDLE); BundleMeta oldBundleMeta=(BundleMeta)oldBundle.getItemMeta();
        oldBundleMeta.addItem(legacy); oldBundleMeta.addItem(new ItemStack(Material.DIAMOND,3)); oldBundle.setItemMeta(oldBundleMeta);
        alice.inventory.setItem(3,oldBundle); guard.sanitize(alice.player);
        var migratedChildren=((BundleMeta)alice.inventory.getItem(3).getItemMeta()).getItems();
        check("nested legacy hat also migrates safely",migratedChildren.size()==2 && migratedChildren.get(0).getType()==Material.LEATHER_HELMET
                && items.validFor(migratedChildren.get(0),alice.id) && migratedChildren.get(1).getType()==Material.DIAMOND);
        Death legacyDeath=new Death(alice,legacy); guard.onDeath(legacyDeath);
        check("legacy hat is retained and migrated on death",legacyDeath.getDrops().isEmpty() && legacyDeath.getItemsToKeep().size()==1
                && items.validFor(legacyDeath.getItemsToKeep().get(0),alice.id));
        bob.inventory.setItem(0,legacy.clone()); guard.sanitize(bob.player);
        check("foreign paper hat is not legitimized by migration",bob.inventory.getItem(0)==null);
        bob.inventory.setItem(0,hat.clone()); guard.sanitize(bob.player);
        check("foreign item is removed from inventory",bob.inventory.getItem(0)==null);
        check("rightful item remains",items.validFor(alice.inventory.getItem(0),alice.id));
        var chest=new Inv(null,27,InventoryType.CHEST); alice.top=chest; alice.view=new View(chest,alice.inventory);
        alice.view.cursor=hat.clone();
        Click cursorToChest=new Click(alice,chest,3,3,ClickType.LEFT,false,-1); guard.onClick(cursorToChest);
        check("cursor deposit to chest blocked before GUI handlers",cursorToChest.isCancelled());
        alice.view.cursor=null;
        Click shift=new Click(alice,alice.inventory,0,27,ClickType.SHIFT_LEFT,true,-1); guard.onClick(shift);
        check("shift-click transfer blocked",shift.isCancelled());
        Click hotbar=new Click(alice,chest,4,4,ClickType.NUMBER_KEY,false,0); guard.onClick(hotbar);
        check("hotbar swap into chest blocked",hotbar.isCancelled());
        Drag drag=new Drag(alice,hat,Set.of(3)); guard.onDrag(drag);
        check("drag into chest blocked",drag.isCancelled());
        Drop drop=new Drop(alice,hat); guard.onDrop(drop); check("dropping bound item blocked",drop.isCancelled());
        Pickup pickupBob=new Pickup(bob,hat); guard.onPickup(pickupBob); check("foreign pickup blocked",pickupBob.isCancelled());
        Pickup pickupAlice=new Pickup(alice,hat); guard.onPickup(pickupAlice); check("owner recovery pickup allowed",!pickupAlice.isCancelled());
        Place place=new Place(alice,hat); guard.onPlace(place); check("placing bound item blocked",place.isCancelled());
        Interact interact=new Interact(alice); guard.onInteractEntity(interact); check("putting bound item on entities blocked",interact.isCancelled());
        Death death=new Death(alice,hat); guard.onDeath(death);
        check("death does not drop collectible",death.getDrops().isEmpty());
        check("death retains owned collectible",death.getItemsToKeep().size()==1);
        ItemStack bundle=new ItemStack(Material.BUNDLE); BundleMeta meta=(BundleMeta)bundle.getItemMeta();
        meta.addItem(hat); meta.addItem(new ItemStack(Material.DIAMOND,3)); bundle.setItemMeta(meta);
        check("nested collectible detected",CollectibleItems.containsBound(bundle));
        bob.inventory.setItem(0,bundle.clone()); guard.sanitize(bob.player);
        ItemStack cleanedBundle=bob.inventory.getItem(0);
        check("foreign nested collectible is removed",!CollectibleItems.containsBound(cleanedBundle));
        check("unrelated bundle contents survive cleanup",((BundleMeta)cleanedBundle.getItemMeta()).getItems().size()==1
                && ((BundleMeta)cleanedBundle.getItemMeta()).getItems().get(0).getType()==Material.DIAMOND);
        Drop bundleDrop=new Drop(alice,bundle); guard.onDrop(bundleDrop); check("dropping a filled bundle is blocked",bundleDrop.isCancelled());
        alice.top=new Inv(null,5,InventoryType.CRAFTING); alice.view=new View(alice.top,alice.inventory); alice.view.cursor=hat;
        alice.inventory.setItem(1,bundle);
        Click bundleInsert=new Click(alice,alice.inventory,1,6,ClickType.RIGHT,false,-1); guard.onClick(bundleInsert);
        check("direct bundle insertion blocked",bundleInsert.isCancelled()); alice.view.cursor=null;
        Click ownMove=new Click(alice,alice.inventory,0,5,ClickType.LEFT,false,-1); guard.onClick(ownMove);
        check("owner can move an item within their inventory",!ownMove.isCancelled());
        VeltryxConfig cfg=new VeltryxConfig(new org.bukkit.configuration.file.YamlConfiguration());
        EconomyService economy=new EconomyService(data,cfg); economy.setBalanceExact(alice.id,"Alice",BigInteger.ZERO);
        AhService auction=new AhService(data,economy,messages,cfg);
        check("auction command rejects held collectible",!auction.listHeldItem(alice.player,BigInteger.TEN).ok());
        check("auction draft rejects collectible",!auction.createDraft(alice.player,hat).ok());
        check("auction draft rejects nested collectible",!auction.createDraft(alice.player,bundle).ok());
        SellPrices prices=new SellPrices(Path.of("src/main/resources/sell-prices.yml"));
        SellService sale=new SellService(economy,prices,()->10);
        ItemStack stone=new ItemStack(Material.STONE,3); BigInteger base=BigInteger.valueOf(sale.unit(stone)).multiply(BigInteger.valueOf(3));
        var result=sale.sell(alice.player,List.of(stone));
        check("seasonal sale succeeds",result.ok());
        eq("sale pays exact 10 percent bonus",result.earned(),SellService.withBonus(base,10));
        eq("actual account receives bonus",economy.getBalanceExact(alice.id),result.earned());
        eq("5 percent rounds half up",SellService.withBonus(BigInteger.TEN,5),BigInteger.valueOf(11));
        eq("zero percent is unchanged",SellService.withBonus(BigInteger.valueOf(999),0),BigInteger.valueOf(999));
        BigInteger huge=BigInteger.TEN.pow(100);
        eq("bonus does not overflow long",SellService.withBonus(huge,10),huge.add(huge.divide(BigInteger.TEN)));
        check("collectible cannot be sold to server",SellService.auctionOnly(hat));
        ItemStack protectedHat=hat.clone(); var protectedSale=sale.sell(alice.player,List.of(protectedHat));
        check("server sale refuses bound item",!protectedSale.ok() && protectedHat.getAmount()==1);
        ItemStack notSold=new ItemStack(Material.STONE);
        SellService broken=new SellService(economy,prices,()->{throw new IllegalStateException("broken bonus");});
        Logger saleLog=Logger.getLogger(SellService.class.getName()); Level level=saleLog.getLevel(); saleLog.setLevel(Level.OFF);
        try { check("bonus failure aborts sale safely",!broken.sell(alice.player,List.of(notSold)).ok() && notSold.getAmount()==1); }
        finally { saleLog.setLevel(level); }
        progress.close(); data.close();
    }
    private static Command command(){return new Command(){@Override public String getName(){return "test";}};}
    private static void check(String name,boolean yes){if(!yes)throw new AssertionError(name);passed++;}
    private static void eq(String name,Object actual,Object expected){check(name+" expected="+expected+" actual="+actual,Objects.equals(actual,expected));}
    private static final class PluginDouble extends JavaPlugin {
        final Path dir; final Logger log=Logger.getLogger("christmas-gameplay");
        PluginDouble(Path dir){this.dir=dir;log.setLevel(Level.OFF);}
        @Override public java.io.File getDataFolder(){return dir.toFile();}
        @Override public Logger getLogger(){return log;}
        @Override public java.io.InputStream getResource(String name){try{return Files.newInputStream(Path.of("src/main/resources").resolve(name));}catch(Exception ex){return null;}}
    }
    private static final class Scheduler implements BukkitScheduler {
        final Queue<Runnable> queue=new ArrayDeque<>(); final BukkitTask task=()->{};
        public BukkitTask runTask(Plugin p,Runnable r){queue.add(r);return task;}
        public BukkitTask runTaskAsynchronously(Plugin p,Runnable r){return runTask(p,r);}
        public BukkitTask runTaskLater(Plugin p,Runnable r,long d){return runTask(p,r);}
        public BukkitTask runTaskTimer(Plugin p,Runnable r,long d,long period){return task;}
        void drain(){int budget=100;while(!queue.isEmpty()&&budget-->0)queue.remove().run();if(budget<=0)throw new AssertionError("scheduler loop");}
    }
    private static class Inv implements Inventory {
        final ItemStack[] contents; final InventoryHolder holder; final InventoryType type;
        Inv(InventoryHolder holder,int size,InventoryType type){this.holder=holder;contents=new ItemStack[size];this.type=type;}
        public void setItem(int i,ItemStack s){contents[i]=s;} public ItemStack getItem(int i){return i<0||i>=contents.length?null:contents[i];}
        public int getSize(){return contents.length;} public ItemStack[] getContents(){return contents.clone();}
        public InventoryHolder getHolder(){return holder;} public InventoryType getType(){return type;}
    }
    private static final class PlayerInv extends Inv implements PlayerInventory {
        PlayerInv(){super(null,41,InventoryType.CRAFTING);}
        public ItemStack getChestplate(){return getItem(38);} public ItemStack getItemInMainHand(){return getItem(0);}
        public void setItemInMainHand(ItemStack item){setItem(0,item);} public ItemStack getItemInOffHand(){return getItem(40);}
        public void setItemInOffHand(ItemStack item){setItem(40,item);}
        public HashMap<Integer,ItemStack> addItem(ItemStack... items){HashMap<Integer,ItemStack> left=new HashMap<>();for(int i=0;i<items.length;i++){int slot=firstEmpty();if(slot<0)left.put(i,items[i]);else setItem(slot,items[i].clone());}return left;}
    }
    private static final class View implements InventoryView {
        final Inventory top,bottom; ItemStack cursor;
        View(Inventory top,Inventory bottom){this.top=top;this.bottom=bottom;}
        public Inventory getTopInventory(){return top;} public Inventory getBottomInventory(){return bottom;}
        public ItemStack getCursor(){return cursor;} public void setCursor(ItemStack s){cursor=s;}
    }
    private static final class Viewer {
        final UUID id=UUID.randomUUID(); final PlayerInv inventory=new PlayerInv(); final Player player; Inventory top; View view;
        Viewer(String name){top=new Inv(null,5,InventoryType.CRAFTING);view=new View(top,inventory);
            player=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},(p,m,a)->switch(m.getName()){
                case "getUniqueId"->id; case "getName"->name; case "hasPermission","isOnline"->true;
                case "getInventory"->inventory; case "getOpenInventory"->view;
                case "openInventory"->{top=(Inventory)a[0];view=new View(top,inventory);yield view;}
                case "hashCode"->System.identityHashCode(p); case "equals"->p==a[0]; default->zero(m.getReturnType());});}
    }
    private static Object zero(Class<?> type){if(!type.isPrimitive()||type==void.class)return null;if(type==boolean.class)return false;if(type==long.class)return 0L;if(type==double.class)return 0d;if(type==float.class)return 0f;return 0;}
    private static final class Click extends InventoryClickEvent {
        final Viewer viewer; final Inventory clicked; final int slot,raw,hotbar; final ClickType click; final boolean shift;
        Click(Viewer v,Inventory c,int slot,int raw,ClickType click,boolean shift,int hotbar){viewer=v;clicked=c;this.slot=slot;this.raw=raw;this.click=click;this.shift=shift;this.hotbar=hotbar;}
        public Inventory getInventory(){return viewer.top;} public Inventory getClickedInventory(){return clicked;}
        public ItemStack getCurrentItem(){return clicked.getItem(slot);} public ItemStack getCursor(){return viewer.view.cursor;}
        public int getSlot(){return slot;} public int getRawSlot(){return raw;} public int getHotbarButton(){return hotbar;}
        public ClickType getClick(){return click;} public boolean isShiftClick(){return shift;}
        public InventoryView getView(){return viewer.view;} public org.bukkit.entity.HumanEntity getWhoClicked(){return viewer.player;}
    }
    private static final class Drag extends InventoryDragEvent {
        final Viewer viewer;final ItemStack cursor;final Set<Integer> slots;
        Drag(Viewer v,ItemStack s,Set<Integer> slots){viewer=v;cursor=s;this.slots=slots;}
        public org.bukkit.entity.HumanEntity getWhoClicked(){return viewer.player;} public InventoryView getView(){return viewer.view;}
        public ItemStack getOldCursor(){return cursor;} public Set<Integer> getRawSlots(){return slots;}
    }
    private static Item item(ItemStack stack){return (Item)Proxy.newProxyInstance(Item.class.getClassLoader(),new Class<?>[]{Item.class},(p,m,a)->m.getName().equals("getItemStack")?stack:zero(m.getReturnType()));}
    private static final class Drop extends PlayerDropItemEvent {final Viewer v;final ItemStack s;Drop(Viewer v,ItemStack s){this.v=v;this.s=s;}public Player getPlayer(){return v.player;}public Item getItemDrop(){return item(s);}}
    private static final class Pickup extends EntityPickupItemEvent {final Viewer v;final ItemStack s;Pickup(Viewer v,ItemStack s){this.v=v;this.s=s;}public org.bukkit.entity.Entity getEntity(){return v.player;}public Item getItem(){return item(s);}}
    private static final class Place extends BlockPlaceEvent {final Viewer v;final ItemStack s;Place(Viewer v,ItemStack s){this.v=v;this.s=s;}public Player getPlayer(){return v.player;}public ItemStack getItemInHand(){return s;}}
    private static final class Interact extends PlayerInteractEntityEvent {final Viewer v;Interact(Viewer v){this.v=v;}public Player getPlayer(){return v.player;}}
    private static final class Death extends PlayerDeathEvent {
        final Viewer v; final List<ItemStack> drops=new ArrayList<>(),keep=new ArrayList<>();
        Death(Viewer v,ItemStack s){this.v=v;drops.add(s);} public Player getEntity(){return v.player;}
        public List<ItemStack> getDrops(){return drops;} public List<ItemStack> getItemsToKeep(){return keep;}
    }
}
