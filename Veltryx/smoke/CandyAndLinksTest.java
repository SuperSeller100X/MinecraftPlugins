package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.christmas.*;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.links.LinksGui;
import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.storage.YamlDataStore;
import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.logging.*;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.attribute.*;
import org.bukkit.command.Command;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.*;

/** Offline GUI, delivery, food-component and sprint-lifecycle doubles. */
public final class CandyAndLinksTest {
    static int checks;
    public static void main(String[] args) throws Exception {
        Path dir=Files.createTempDirectory("candy-links-");
        try { run(dir); }
        finally {
            Bukkit.testScheduler=null; Bukkit.testInventoryFactory=null;
            try(var files=Files.walk(dir)){files.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(Exception ignored){}});}
        }
        System.out.println("Candy and links GUI doubles: "+checks+" passed.");
    }
    static void run(Path dir) throws Exception {
        TestPlugin plugin=new TestPlugin(dir); Scheduler scheduler=new Scheduler(); Bukkit.testScheduler=scheduler;
        Bukkit.testInventoryFactory=(h,n)->new Inv(h,n); PlatformScheduler.init(plugin);
        Messages messages=new Messages(plugin); messages.reload();
        YamlDataStore store=new YamlDataStore(dir.toFile(),plugin.getLogger()); store.load();
        CandyCaneService candy=new CandyCaneService(plugin,store,messages,plugin.getLogger());
        Viewer v=new Viewer(), other=new Viewer();
        ItemStack item=candy.create();
        check("only candy recognized",candy.isCandy(item)&&!candy.isCandy(new ItemStack(Material.PAPER)));
        check("candy uses packed model",CandyCaneService.MODEL.equals(item.getItemMeta().getItemModel()));
        var food=item.getData(DataComponentTypes.FOOD); var use=item.getData(DataComponentTypes.CONSUMABLE);
        check("ten half hunger bars",food.nutrition()==10);
        check("twenty saturation fills resulting food level",food.saturation()==20f);
        check("can eat when full for speed",food.canAlwaysEat());
        check("four seconds to eat",use.consumeSeconds()==4f);
        check("only selected doors give candy",AdventService.candyReward(6)&&AdventService.candyReward(12)
                &&AdventService.candyReward(18)&&AdventService.candyReward(24)&&!AdventService.candyReward(5));
        eq("claim includes candy",store.claimAdvent(v.id,2026,6,25,null,true,()->true),DataStore.AdventClaim.CLAIMED);
        for(int i=0;i<v.inv.getSize();i++)v.inv.setItem(i,new ItemStack(Material.STONE));
        candy.deliver(v.player);
        eq("full inventory leaves candy pending",store.pendingCandyCanes(v.id),1);
        v.inv.setItem(3,null); candy.deliver(v.player);
        eq("delivery consumes pending reward",store.pendingCandyCanes(v.id),0);
        check("correct item delivered",candy.isCandy(v.inv.getItem(3)));
        candy.deliver(v.player); check("no duplicate item",v.inv.getItem(4).getType()==Material.STONE);
        eq("next reward queues another candy",store.claimAdvent(v.id,2026,12,25,null,true,()->true),DataStore.AdventClaim.CLAIMED);
        v.inv.setItem(4,null);
        var february=new ChristmasClock(java.time.Clock.fixed(java.time.Instant.parse("2027-02-01T12:00:00Z"),java.time.ZoneOffset.UTC));
        var progress=new ChristmasProgress(dir.resolve("progress.properties"),february,plugin.getLogger()); progress.load();
        var advent=new AdventService(february,progress,store,new dev.superseller.veltryx.shards.ShardService(store),plugin.getLogger());
        new AdventCommand(february,advent,messages,candy).onCommand(v.player,command(),"adventcalender",new String[0]);
        check("pending candy collected outside December",store.pendingCandyCanes(v.id)==0&&candy.isCandy(v.inv.getItem(4)));
        progress.close();
        v.sprinting=false; candy.onConsume(new Consume(v,item));
        eq("timer is 400 ticks",scheduler.delayed.get(0).delay,400L);
        check("no bonus while walking",v.attr.mods.isEmpty());
        candy.onSprint(new Sprint(v,true));
        check("sprinting gains exactly one multiplier",v.attr.mods.size()==1);
        var modifier=v.attr.mods.get(0);
        check("bonus is twenty percent multiplicative",modifier.getAmount()==0.2&&modifier.getOperation()==AttributeModifier.Operation.MULTIPLY_SCALAR_1);
        check("own anti-cheat can recognize boost",CandyCaneService.sprintBoostApplied(v.player));
        candy.onSprint(new Sprint(v,false)); check("walking loses bonus",v.attr.mods.isEmpty());
        v.sprinting=true; candy.onConsume(new Consume(v,item));
        check("re-eating during sprint reapplies bonus",v.attr.mods.size()==1);
        scheduler.delayed.get(0).task.run(); check("old timer cannot end refreshed boost",v.attr.mods.size()==1);
        scheduler.delayed.get(1).task.run(); check("new timer expires boost",v.attr.mods.isEmpty());
        v.sprinting=true; candy.onConsume(new Consume(v,item)); candy.onQuit(new Quit(v));
        check("quit removes modifier",v.attr.mods.isEmpty());
        v.sprinting=true; candy.onConsume(new Consume(v,item)); candy.stop();
        check("Paper disable removes modifier",v.attr.mods.isEmpty());

        Path links=dir.resolve("links.yml"); Files.copy(Path.of("src/main/resources/links.yml"),links);
        LinksGui gui=new LinksGui(links,messages,plugin.getLogger()); gui.reload();
        gui.onCommand(v.player,command(),"links",new String[0]);
        check("default menu has no placeholder items",Arrays.stream(v.top.getContents()).allMatch(Objects::isNull));
        Files.writeString(links,"links:\n  server:\n    name: '&bCommunity'\n    slot: 13\n    url: 'https://example.org/hello'\n"); gui.reload();
        gui.onCommand(v.player,command(),"links",new String[0]);
        check("configured link rendered",v.top.getItem(13)!=null);
        Click steal=new Click(v,other.player,13,ClickType.LEFT); gui.onClick(steal);
        check("other player click blocked",steal.isCancelled()&&scheduler.next.isEmpty());
        Click shift=new Click(v,v.player,13,ClickType.SHIFT_LEFT); gui.onClick(shift);
        check("shift-click is blocked and never opens",shift.isCancelled()&&scheduler.next.isEmpty());
        Click chosen=new Click(v,v.player,13,ClickType.LEFT); gui.onClick(chosen);
        check("link click cancelled and scheduled",chosen.isCancelled()&&scheduler.next.size()==1);
        scheduler.next.remove(0).run();
        Component clickable=v.components.stream().filter(c->c.clickEvent()!=null).findFirst().orElse(null);
        check("client gets actual open-url event",clickable!=null&&clickable.clickEvent().value().equals("https://example.org/hello"));
        gui.onCommand(v.player,command(),"links",new String[0]);
        Click stale=new Click(v,v.player,13,ClickType.RIGHT); gui.onClick(stale);
        Files.writeString(links,"links:\n  server:\n    slot: 13\n    url: 'https://example.net/new'\n"); gui.reload();
        int before=v.components.size(); scheduler.next.remove(0).run();
        check("changed URL is not sent from old menu",v.components.subList(before,v.components.size()).stream().noneMatch(c->c.clickEvent()!=null));
        Files.writeString(links,"links:\n  server:\n    url: 'file:///etc/passwd'\n"); gui.reload();
        gui.onCommand(v.player,command(),"links",new String[0]);
        check("invalid reload keeps last valid menu",v.top.getItem(13)!=null);
        store.close();
    }
    static Command command(){return new Command(){@Override public String getName(){return "test";}};}
    static void check(String label,boolean b){if(!b)throw new AssertionError(label);checks++;}
    static void eq(String label,Object a,Object b){check(label+" actual="+a+" expected="+b,Objects.equals(a,b));}
    static final class TestPlugin extends JavaPlugin {
        final Path dir;final Logger log=Logger.getLogger("candy-links-test");
        TestPlugin(Path dir){this.dir=dir;log.setLevel(Level.OFF);}
        public java.io.File getDataFolder(){return dir.toFile();} public Logger getLogger(){return log;}
        public java.io.InputStream getResource(String n){try{return Files.newInputStream(Path.of("src/main/resources").resolve(n));}catch(Exception e){return null;}}
    }
    record Delayed(Runnable task,long delay){}
    static final class Scheduler implements BukkitScheduler {
        final List<Runnable> next=new ArrayList<>();final List<Delayed> delayed=new ArrayList<>();final BukkitTask task=()->{};
        public BukkitTask runTask(Plugin p,Runnable r){next.add(r);return task;}
        public BukkitTask runTaskLater(Plugin p,Runnable r,long d){delayed.add(new Delayed(r,d));return task;}
        public BukkitTask runTaskAsynchronously(Plugin p,Runnable r){return runTask(p,r);}
        public BukkitTask runTaskTimer(Plugin p,Runnable r,long d,long every){return task;}
    }
    static class Inv implements Inventory {
        final InventoryHolder holder;final ItemStack[] slots;
        Inv(InventoryHolder h,int n){holder=h;slots=new ItemStack[n];}
        public void setItem(int i,ItemStack item){slots[i]=item;}public ItemStack getItem(int i){return slots[i];}
        public int getSize(){return slots.length;} public ItemStack[] getContents(){return slots.clone();}public InventoryHolder getHolder(){return holder;}
    }
    static final class PlayerInv extends Inv implements PlayerInventory {
        PlayerInv(){super(null,36);}public ItemStack getChestplate(){return null;}public ItemStack getItemInMainHand(){return slots[0];}
        public void setItemInMainHand(ItemStack s){slots[0]=s;}public HashMap<Integer,ItemStack> addItem(ItemStack... items){return new HashMap<>();}
    }
    static final class View implements InventoryView {
        final Inventory top,bottom;ItemStack cursor;View(Inventory t,Inventory b){top=t;bottom=b;}
        public Inventory getTopInventory(){return top;}public Inventory getBottomInventory(){return bottom;}
        public ItemStack getCursor(){return cursor;}public void setCursor(ItemStack s){cursor=s;}
    }
    static final class Attr implements AttributeInstance {
        final List<AttributeModifier> mods=new ArrayList<>();double base=0.1;
        public double getValue(){return base;}public double getBaseValue(){return base;}public void setBaseValue(double d){base=d;}
        public Collection<AttributeModifier> getModifiers(){return List.copyOf(mods);}
        public void addTransientModifier(AttributeModifier m){mods.add(m);}public void removeModifier(AttributeModifier m){mods.remove(m);}
    }
    static final class Viewer {
        final UUID id=UUID.randomUUID();final PlayerInv inv=new PlayerInv();final Attr attr=new Attr();final List<Component> components=new ArrayList<>();
        Inventory top=new Inv(null,5); View view=new View(top,inv); boolean sprinting;final Player player;
        Viewer(){player=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},(p,m,a)->switch(m.getName()){
            case "getUniqueId"->id;case "hasPermission","isOnline"->true;case "isSprinting"->sprinting;
            case "getInventory"->inv;case "getAttribute"->attr;case "getOpenInventory"->view;
            case "openInventory"->{top=(Inventory)a[0];view=new View(top,inv);yield view;}
            case "sendMessage"->{if(a!=null&&a.length==1&&a[0] instanceof Component c)components.add(c);yield null;}
            case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];default->zero(m.getReturnType());});}
    }
    static Object zero(Class<?> c){if(!c.isPrimitive()||c==void.class)return null;if(c==boolean.class)return false;if(c==long.class)return 0L;if(c==double.class)return 0d;if(c==float.class)return 0f;return 0;}
    static final class Click extends InventoryClickEvent {
        final Viewer v;final Player who;final int slot;final ClickType type;
        Click(Viewer v,Player who,int slot,ClickType type){this.v=v;this.who=who;this.slot=slot;this.type=type;}
        public Inventory getInventory(){return v.top;}public org.bukkit.entity.HumanEntity getWhoClicked(){return who;}
        public int getRawSlot(){return slot;}public ClickType getClick(){return type;}public InventoryView getView(){return v.view;}
    }
    static final class Consume extends PlayerItemConsumeEvent {final Viewer v;final ItemStack item;Consume(Viewer v,ItemStack i){this.v=v;item=i;}public Player getPlayer(){return v.player;}public ItemStack getItem(){return item;}}
    static final class Sprint extends PlayerToggleSprintEvent {final Viewer v;final boolean state;Sprint(Viewer v,boolean s){this.v=v;state=s;}public Player getPlayer(){return v.player;}public boolean isSprinting(){return state;}}
    static final class Quit extends PlayerQuitEvent {final Viewer v;Quit(Viewer v){this.v=v;}public Player getPlayer(){return v.player;}}
}
