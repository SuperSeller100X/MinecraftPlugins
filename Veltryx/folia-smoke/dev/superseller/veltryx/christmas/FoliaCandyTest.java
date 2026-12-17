package dev.superseller.veltryx.christmas;

import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.Consumer;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.attribute.*;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Simulates Folia entity queues; not a real Folia server. */
public final class FoliaCandyTest {
    static UUID owner; static int checks;
    public static void main(String[] args) {
        JavaPlugin plugin=new JavaPlugin(){@Override public Logger getLogger(){return Logger.getLogger("folia-candy");}};
        PlatformScheduler.init(plugin); Bukkit.testFallback=null;
        CandyCaneService candy=new CandyCaneService(plugin,null,null,plugin.getLogger());
        Viewer alice=new Viewer(),bob=new Viewer(); ItemStack item=candy.create();
        withOwner(alice.id,()->candy.onConsume(new Consume(alice.player,item)));
        check("one delayed entity task",alice.region.delayed.size()==1);
        check("duration is 400 entity ticks",alice.region.delay==400);
        check("sprinting starts modifier on owning region",alice.attr.mods.size()==1);
        check("not a global or other-region task",bob.attr.mods.isEmpty());
        alice.region.drainDelayed();
        check("expiry removes modifier on owning region",alice.attr.mods.isEmpty());
        alice.region.reject=true;
        withOwner(alice.id,()->candy.onConsume(new Consume(alice.player,item)));
        check("failed scheduling never grants a persistent modifier",alice.attr.mods.isEmpty());
        alice.region.reject=false;
        withOwner(alice.id,()->candy.onConsume(new Consume(alice.player,item)));
        candy.stop();
        check("disable does not touch player from global thread",alice.attr.mods.size()==1 && alice.region.immediate.size()==1);
        alice.region.drainImmediate();
        check("disable cleanup uses player entity scheduler",alice.attr.mods.isEmpty());
        System.out.println("Folia candy scheduling doubles: "+checks+" passed.");
    }
    static void check(String label,boolean value){if(!value)throw new AssertionError(label);checks++;}
    static void withOwner(UUID id,Runnable task){UUID old=owner;owner=id;try{task.run();}finally{owner=old;}}
    static final class Task implements ScheduledTask {
        final Consumer<ScheduledTask> callback; Task(Consumer<ScheduledTask> c){callback=c;}
        public CancelledState cancel(){return CancelledState.CANCELLED_BY_CALLER;}
        void fire(){callback.accept(this);}
    }
    static final class Region implements EntityScheduler {
        final UUID id;final Queue<Task> delayed=new ArrayDeque<>(),immediate=new ArrayDeque<>();long delay;boolean reject;
        Region(UUID id){this.id=id;}
        public ScheduledTask run(Plugin p,Consumer<ScheduledTask> c,Runnable retired){if(reject)return null;Task t=new Task(c);immediate.add(t);return t;}
        public ScheduledTask runDelayed(Plugin p,Consumer<ScheduledTask> c,Runnable retired,long d){delay=d;if(reject)return null;Task t=new Task(c);delayed.add(t);return t;}
        void drainDelayed(){withOwner(id,()->{while(!delayed.isEmpty())delayed.remove().fire();});}
        void drainImmediate(){withOwner(id,()->{while(!immediate.isEmpty())immediate.remove().fire();});}
    }
    static final class Attr implements AttributeInstance {
        final UUID id;final List<AttributeModifier> mods=new ArrayList<>(); Attr(UUID id){this.id=id;}
        void guard(){if(!id.equals(owner))throw new AssertionError("wrong player region");}
        public double getValue(){guard();return 0.1;}public double getBaseValue(){guard();return 0.1;}public void setBaseValue(double n){guard();}
        public Collection<AttributeModifier> getModifiers(){guard();return List.copyOf(mods);}
        public void addTransientModifier(AttributeModifier m){guard();mods.add(m);}public void removeModifier(AttributeModifier m){guard();mods.remove(m);}
    }
    static final class Viewer {
        final UUID id=UUID.randomUUID();final Region region=new Region(id);final Attr attr=new Attr(id);final Player player;
        Viewer(){player=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},(p,m,a)->switch(m.getName()){
            case "getUniqueId"->id;case "getScheduler"->region;case "isOnline","isSprinting"->true;
            case "getAttribute"->{attr.guard();yield attr;}
            case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];default->zero(m.getReturnType());});}
    }
    static Object zero(Class<?> c){if(!c.isPrimitive()||c==void.class)return null;if(c==boolean.class)return false;if(c==long.class)return 0L;if(c==double.class)return 0d;if(c==float.class)return 0f;return 0;}
    static final class Consume extends PlayerItemConsumeEvent {final Player player;final ItemStack item;
        Consume(Player p,ItemStack i){player=p;item=i;}public Player getPlayer(){return player;}public ItemStack getItem(){return item;}}
}
