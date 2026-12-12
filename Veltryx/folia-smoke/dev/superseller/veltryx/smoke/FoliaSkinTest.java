package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.rank.*;
import dev.superseller.veltryx.skins.*;
import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.threadedregions.scheduler.*;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.logging.*;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Player-region queues for skins; these are scheduling doubles, not real Folia. */
public final class FoliaSkinTest {
    static final ThreadLocal<UUID> OWNER = new ThreadLocal<>(); static int checks;
    static final Logger LOG = Logger.getLogger("folia-skins");
    public static void main(String[] args) throws Exception {
        LOG.setLevel(Level.OFF); Path dir=Files.createTempDirectory("folia-skins-");
        try {
            TestPlugin plugin=new TestPlugin(dir);PlatformScheduler.init(plugin);
            Bukkit.testInventoryFactory=Inv::new; Bukkit.testFallback=null;
            Files.copy(Path.of("src/main/resources/skins.yml"),dir.resolve("skins.yml"));
            RankStore ranks=new RankStore(dir.resolve("ranks.properties"),LOG);ranks.load();
            SkinOwnershipStore grants=new SkinOwnershipStore(dir.resolve("skins.properties"),LOG);grants.load();
            SkinService service=new SkinService(dir.resolve("skins.yml"),grants,ranks,LOG);service.reload();
            Messages messages=new Messages(plugin);messages.reload();SkinCommands command=new SkinCommands(service,messages);
            Viewer a=new Viewer(),b=new Viewer();ranks.set(a.id,Rank.OG,RankStore.PERMANENT);ranks.set(b.id,Rank.OG,RankStore.PERMANENT);
            check("OG alone has no automatic skins",service.availableTo(a.id).isEmpty() && service.availableTo(b.id).isEmpty());
            grants.grant(a.id,"theo_trident");grants.grant(b.id,"theo_trident");
            with(a.id,()->command.onCommand(a.player,null,"skins",new String[0]));
            with(b.id,()->command.onCommand(b.player,null,"skins",new String[0]));
            check("each player gets an owned-skin GUI",a.top.getItem(0)!=null && b.top.getItem(0)!=null);
            with(a.id,()->command.onClick(new Click(a)));
            with(b.id,()->command.onClick(new Click(b)));
            check("clicks queue only their own region",a.region.queue.size()==1 && b.region.queue.size()==1);
            b.region.drain();a.region.drain();
            check("both player-owned items are skinned",SkinCatalog.THEO_MODEL.equals(a.inv.item.getItemMeta().getItemModel())
                    && SkinCatalog.THEO_MODEL.equals(b.inv.item.getItemMeta().getItemModel()));
            check("no cross-region player access",a.wrongOwner==0 && b.wrongOwner==0);
            with(a.id,()->command.onClick(new Click(a)));ranks.remove(a.id,"OG");a.region.drain();
            check("direct grant still works when OG is removed before the queued click",!ranks.hasRank(a.id,"OG")
                    && a.messages.get(a.messages.size()-1).contains("Applied"));
            with(a.id,()->command.onClick(new Click(a)));grants.revoke(a.id,"theo_trident");a.region.drain();
            check("queued click still rechecks direct grant revocation",a.messages.get(a.messages.size()-1).contains("direct grant"));
            with(b.id,()->command.onClick(new Click(b)));b.region.drain();
            check("repeated application has no cooldown",b.messages.get(b.messages.size()-1).contains("Applied"));
            with(b.id,()->command.onClick(new Click(b)));b.region.retireNext();
            with(b.id,()->command.onClick(new Click(b)));
            check("retirement clears the pending flag off-region",b.region.queue.size()==1 && b.wrongOwner==0);
            b.region.drain();
            b.region.reject=true;int messagesBefore=b.messages.size();
            with(b.id,()->command.onClick(new Click(b)));
            check("rejected region scheduling reports unavailable without global fallback",b.region.queue.isEmpty()
                    && b.messages.size()==messagesBefore+1 && b.messages.get(messagesBefore).contains("unavailable"));
            b.region.reject=false;with(b.id,()->command.onClick(new Click(b)));
            check("rejected task does not leave the menu stuck",b.region.queue.size()==1);
            b.region.drain();
            System.out.println("Folia skin GUI scheduling doubles: "+checks+" passed.");
        } finally {
            Bukkit.testInventoryFactory=null;
            try(var files=Files.walk(dir)){files.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.deleteIfExists(p);}catch(Exception ignored){}});}
        }
    }
    static void check(String name,boolean value){if(!value)throw new AssertionError(name);checks++;}
    static void with(UUID id,Runnable task){UUID old=OWNER.get();OWNER.set(id);try{task.run();}finally{if(old==null)OWNER.remove();else OWNER.set(old);}}
    static final class TestPlugin extends JavaPlugin {
        final Path dir;TestPlugin(Path dir){this.dir=dir;}public java.io.File getDataFolder(){return dir.toFile();}public Logger getLogger(){return LOG;}
        public java.io.InputStream getResource(String n){try{return Files.newInputStream(Path.of("src/main/resources").resolve(n));}catch(Exception ex){return null;}}
    }
    static final class Task implements ScheduledTask {
        final Consumer<ScheduledTask> callback;final Runnable retired;
        Task(Consumer<ScheduledTask> c,Runnable r){callback=c;retired=r;}
        public CancelledState cancel(){return CancelledState.CANCELLED_BY_CALLER;}void fire(){callback.accept(this);}
    }
    static final class Region implements EntityScheduler {
        final UUID id;final Queue<Task> queue=new ArrayDeque<>();boolean reject;Region(UUID id){this.id=id;}
        public ScheduledTask run(Plugin p,Consumer<ScheduledTask> c,Runnable retired){if(reject)return null;Task t=new Task(c,retired);queue.add(t);return t;}
        void drain(){with(id,()->{while(!queue.isEmpty())queue.remove().fire();});}
        void retireNext(){Task task=queue.remove();if(task.retired!=null)task.retired.run();}
    }
    static class Inv implements Inventory {
        final InventoryHolder holder;final ItemStack[] items;Inv(InventoryHolder h,int size){holder=h;items=new ItemStack[size];}
        public void setItem(int i,ItemStack item){items[i]=item;}public ItemStack getItem(int i){return items[i];}public int getSize(){return items.length;}
        public ItemStack[] getContents(){return items.clone();}public InventoryHolder getHolder(){return holder;}
    }
    static final class PlayerInv extends Inv implements PlayerInventory {
        final Viewer owner;ItemStack item=new ItemStack(Material.TRIDENT);PlayerInv(Viewer owner){super(null,36);this.owner=owner;}
        public ItemStack getChestplate(){return null;}public java.util.HashMap<Integer,ItemStack> addItem(ItemStack... x){throw new AssertionError("skin must not give items");}
        public ItemStack getItemInMainHand(){owner.guard();return item;}public void setItemInMainHand(ItemStack x){owner.guard();item=x;}
    }
    static final class View implements InventoryView {
        final Inventory top,bottom;View(Inventory top,Inventory bottom){this.top=top;this.bottom=bottom;}
        public Inventory getTopInventory(){return top;}public Inventory getBottomInventory(){return bottom;}
        public ItemStack getCursor(){return null;}public void setCursor(ItemStack stack){}
    }
    static final class Viewer {
        final UUID id=UUID.randomUUID();final Region region=new Region(id);final PlayerInv inv=new PlayerInv(this);final List<String> messages=new ArrayList<>();
        final Player player;Inventory top=new Inv(null,5);View view=new View(top,inv);int wrongOwner;
        Viewer(){player=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},(p,m,a)->switch(m.getName()){
            case "getUniqueId"->id;case "getScheduler"->region;case "isOnline"->true;case "hasPermission"->true;
            case "getInventory"->{guard();yield inv;}case "getOpenInventory"->{guard();yield view;}
            case "openInventory"->{guard();top=(Inventory)a[0];view=new View(top,inv);yield view;}
            case "sendMessage"->{guard();messages.add(((net.kyori.adventure.text.StubComponent)a[0]).content);yield null;}
            case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];default->zero(m.getReturnType());});}
        void guard(){if(!id.equals(OWNER.get())){wrongOwner++;throw new IllegalStateException("wrong player region");}}
    }
    static Object zero(Class<?> c){if(!c.isPrimitive()||c==void.class)return null;if(c==boolean.class)return false;if(c==long.class)return 0L;if(c==double.class)return 0d;if(c==float.class)return 0f;return 0;}
    static final class Click extends InventoryClickEvent {
        final Viewer viewer;Click(Viewer v){viewer=v;}public Inventory getInventory(){return viewer.top;}
        public org.bukkit.entity.HumanEntity getWhoClicked(){return viewer.player;}public int getRawSlot(){return 0;}public ClickType getClick(){return ClickType.LEFT;}
    }
}
