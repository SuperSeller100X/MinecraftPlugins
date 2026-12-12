package dev.superseller.veltryx.christmas;

import dev.superseller.veltryx.util.PlatformScheduler;
import io.papermc.paper.event.packet.PlayerChunkLoadEvent;
import io.papermc.paper.event.packet.PlayerChunkUnloadEvent;
import io.papermc.paper.threadedregions.scheduler.*;
import java.lang.reflect.Proxy;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** Cross-region snow capture/send doubles, not a real Folia server. */
public final class FoliaSnowTest {
    private static final ThreadLocal<Integer> REGION=new ThreadLocal<>();
    private static final ThreadLocal<UUID> ENTITY=new ThreadLocal<>();
    private static int passed;
    public static void main(String[] args) throws Exception {
        var global=new Global();var regions=new Regions();Bukkit.testGlobal=global;Bukkit.testRegion=regions;Bukkit.testFallback=null;
        Bukkit.testChunkOwnership=(x,z)->Objects.equals(REGION.get(),x);
        var world=new FakeWorld();var viewer=new Viewer(world.world);Bukkit.testPlayers=List.of(viewer.player);
        var plugin=new FakePlugin();PlatformScheduler.init(plugin); MutableClock time=new MutableClock(Instant.parse("2026-12-01T10:00:00Z"));
        var bridge=new Bridge(viewer);var service=new SnowViewService(new ChristmasClock(time),plugin.getLogger(),bridge);service.start();
        global.drain();check("global scan and weather recovery schedule player work",viewer.queue.size()==2);
        viewer.drain();check("scan does not read chunk state on player thread",bridge.captured.isEmpty());
        global.fire();check("snapshot work goes to two chunk regions",regions.pending(0)==1&&regions.pending(1)==1);
        regions.drain(0);regions.drain(1);
        check("packets not sent on chunk region",bridge.sent.isEmpty());
        viewer.drain();eq("two December overlays sent on viewer region",bridge.sent,List.of("0:true","1:true"));
        check("no cross-region world reads",world.wrong==0);
        service.onChunkLoad(new PlayerChunkLoadEvent(world.chunk(0),viewer.player));global.fire();
        service.onChunkUnload(new PlayerChunkUnloadEvent(world.chunk(0),viewer.player));viewer.keys.remove(0L);
        regions.drain(0);viewer.drain();eq("unload invalidates queued snapshot",bridge.sent.size(),2);
        viewer.keys.add(0L);service.onChunkLoad(new PlayerChunkLoadEvent(world.chunk(0),viewer.player));global.fire();regions.drain(0);
        service.onChunkUnload(new PlayerChunkUnloadEvent(world.chunk(0),viewer.player));viewer.keys.remove(0L);
        viewer.drain();eq("unload after snapshot invalidates queued send",bridge.sent.size(),2);
        time.set(Instant.parse("2026-12-31T22:59:59Z")); // 23:59:59 in Berlin
        global.fire(); viewer.drain(); regions.drain(1); viewer.drain();
        eq("snow remains through the last Berlin second of December",bridge.sent,List.of("0:true","1:true"));
        time.set(Instant.parse("2026-12-31T23:00:00Z")); // exactly January 1 in Berlin
        global.fire();viewer.drain();global.fire();regions.drain(1);viewer.drain();
        eq("Berlin midnight restores the original biome packet",bridge.sent,List.of("0:true","1:true","1:false"));
        check("no snapshot or send ran on the wrong owner",bridge.wrong==0&&world.wrong==0);
        service.stop();Bukkit.testPlayers=List.of();Bukkit.testGlobal=null;Bukkit.testRegion=null;Bukkit.testChunkOwnership=null;
        testQueueOverflowRestoration(); testInFlightLimitAndTimeout(); testHotDisable(); testConfigToggle();
        testWeatherLeases(); testWeatherStopRace();
        System.out.println("Folia Christmas snow scheduling doubles: "+passed+" passed.");
    }
    private static void testQueueOverflowRestoration() {
        var global=new Global();var regions=new Regions();Bukkit.testGlobal=global;Bukkit.testRegion=regions;Bukkit.testFallback=null;
        Bukkit.testChunkOwnership=(x,z)->Objects.equals(REGION.get(),x);
        var world=new FakeWorld();var viewer=new Viewer(world.world);viewer.keys.clear();Bukkit.testPlayers=List.of(viewer.player);
        var plugin=new FakePlugin();PlatformScheduler.init(plugin);
        var time=new MutableClock(Instant.parse("2026-12-31T22:59:50Z"));var bridge=new Bridge(viewer);
        var service=new SnowViewService(new ChristmasClock(time),plugin.getLogger(),bridge,2,1);service.start();
        // Deliver six overlays, each with a saved original, without filling the small queue.
        for(int x=0;x<6;x++){
            viewer.keys.add((long)x);service.onChunkLoad(new PlayerChunkLoadEvent(world.chunk(x),viewer.player));
            global.fire();regions.drain(x);viewer.drain();
        }
        eq("all test overlays delivered",bridge.sent.size(),6);
        // Saturate the queue with old-generation work just before Berlin midnight.
        for(int x=6;x<8;x++){viewer.keys.add((long)x);service.onChunkLoad(new PlayerChunkLoadEvent(world.chunk(x),viewer.player));}
        time.set(Instant.parse("2026-12-31T23:00:00Z"));
        for(int i=0;i<25;i++){
            global.fire();viewer.drain();for(int x=0;x<8;x++)regions.drain(x);viewer.drain();
        }
        for(int x=0;x<6;x++) check("queue overflow eventually restores chunk "+x,bridge.sent.contains(x+":false"));
        eq("no lost or duplicate January restores",bridge.sent.size(),12);
        check("overflow recovery stays on the right regions",bridge.wrong==0&&world.wrong==0);
        service.stop();Bukkit.testPlayers=List.of();Bukkit.testGlobal=null;Bukkit.testRegion=null;Bukkit.testChunkOwnership=null;
    }
    private static void testInFlightLimitAndTimeout() {
        var global=new Global();var regions=new Regions();Bukkit.testGlobal=global;Bukkit.testRegion=regions;Bukkit.testFallback=null;
        Bukkit.testChunkOwnership=(x,z)->Objects.equals(REGION.get(),x);
        var world=new FakeWorld();var viewer=new Viewer(world.world);viewer.keys.clear();Bukkit.testPlayers=List.of(viewer.player);
        var plugin=new FakePlugin();PlatformScheduler.init(plugin);var nanos=new java.util.concurrent.atomic.AtomicLong();
        var bridge=new Bridge(viewer);var service=new SnowViewService(new ChristmasClock(
                new MutableClock(Instant.parse("2026-12-12T10:00:00Z"))),plugin.getLogger(),bridge,2,2,()->true,nanos::get);
        service.start();global.drain();viewer.drain();
        for(int x=0;x<4;x++){
            viewer.keys.add((long)x);service.onChunkLoad(new PlayerChunkLoadEvent(world.chunk(x),viewer.player));global.fire();
        }
        check("waiting plus in-flight work never exceeds the bound",regions.pending(0)==1&&regions.pending(1)==1
                &&regions.pending(2)==0&&regions.pending(3)==0);
        Task old0=regions.detach(0),old1=regions.detach(1); // server drops accepted tasks without a callback
        nanos.set(61_000_000_000L);global.fire();
        check("timed-out region tasks are cancelled",old0.cancelled&&old1.cancelled);
        for(int i=0;i<12&&regions.pending(0)==0;i++){global.fire();viewer.drain();}
        global.fire();
        check("a later scan retries cancelled captures",regions.pending(0)==1&&regions.pending(1)==1);
        regions.force(0,old0); // even a late callback cannot complete the replacement ticket
        global.fire();
        check("late cancelled callback does not free the new reservation",regions.pending(0)==1&&regions.pending(1)==1);
        regions.drain(0);regions.drain(1);viewer.drain();
        for(int i=0;i<12&&(!bridge.sent.contains("2:true")||!bridge.sent.contains("3:true"));i++){
            global.fire();viewer.drain();for(int x=0;x<4;x++)regions.drain(x);viewer.drain();
        }
        check("overflow scans prioritize previously unpainted chunks",bridge.sent.contains("2:true")&&bridge.sent.contains("3:true"));
        eq("no duplicate from late task for chunk zero",bridge.sent.stream().filter(s->s.equals("0:true")).count(),1L);
        check("bounded retries retain region ownership",bridge.wrong==0&&world.wrong==0);
        service.stop();Bukkit.testPlayers=List.of();Bukkit.testGlobal=null;Bukkit.testRegion=null;Bukkit.testChunkOwnership=null;
    }
    private static void testHotDisable() {
        var global=new Global();var regions=new Regions();Bukkit.testGlobal=global;Bukkit.testRegion=regions;Bukkit.testFallback=null;
        Bukkit.testChunkOwnership=(x,z)->Objects.equals(REGION.get(),x);
        var world=new FakeWorld();var viewer=new Viewer(world.world);Bukkit.testPlayers=List.of(viewer.player);
        var plugin=new FakePlugin();PlatformScheduler.init(plugin);
        var bridge=new Bridge(viewer);var service=new SnowViewService(new ChristmasClock(
                new MutableClock(Instant.parse("2026-12-12T10:00:00Z"))),plugin.getLogger(),bridge);
        service.start();global.drain();viewer.drain();global.fire();regions.drain(0);regions.drain(1);viewer.drain();
        viewer.keys.add(2L);service.onChunkLoad(new PlayerChunkLoadEvent(world.chunk(2),viewer.player));
        global.fire();regions.drain(2); // a new overlay send is pending on the viewer
        service.stop();viewer.drain(); // invoked outside the player region, as during disable
        check("disable restores cached first chunk",bridge.sent.contains("0:false"));
        check("disable restores cached second chunk",bridge.sent.contains("1:false"));
        check("disable invalidates the in-flight overlay",!bridge.sent.contains("2:true"));
        eq("disable sends exactly the two cached restores",bridge.sent.size(),4);
        check("disable uses captured connections, not player/world access",bridge.wrong==0&&world.wrong==0);
        Bukkit.testPlayers=List.of();Bukkit.testGlobal=null;Bukkit.testRegion=null;Bukkit.testChunkOwnership=null;
    }
    private static void testConfigToggle() {
        var global=new Global();var regions=new Regions();Bukkit.testGlobal=global;Bukkit.testRegion=regions;Bukkit.testFallback=null;
        Bukkit.testChunkOwnership=(x,z)->Objects.equals(REGION.get(),x);
        var world=new FakeWorld();var viewer=new Viewer(world.world);Bukkit.testPlayers=List.of(viewer.player);
        var plugin=new FakePlugin();PlatformScheduler.init(plugin);var enabled=new java.util.concurrent.atomic.AtomicBoolean(true);
        var bridge=new Bridge(viewer);var service=new SnowViewService(new ChristmasClock(
                new MutableClock(Instant.parse("2026-12-12T10:00:00Z"))),plugin.getLogger(),bridge,8,4,enabled::get);
        service.start();global.drain();viewer.drain();global.fire();regions.drain(0);regions.drain(1);viewer.drain();
        enabled.set(false);global.fire();viewer.drain();global.fire();regions.drain(0);regions.drain(1);viewer.drain();
        check("disabling snow restores both current chunks",bridge.sent.contains("0:false")&&bridge.sent.contains("1:false"));
        enabled.set(true);global.fire();viewer.drain();global.fire();regions.drain(0);regions.drain(1);viewer.drain();
        eq("re-enabling snow reapplies both overlays",bridge.sent.stream().filter(s->s.endsWith(":true")).count(),4L);
        check("config toggle uses owning regions",bridge.wrong==0&&world.wrong==0);
        service.stop();Bukkit.testPlayers=List.of();Bukkit.testGlobal=null;Bukkit.testRegion=null;Bukkit.testChunkOwnership=null;
    }
    private static void testWeatherLeases() {
        var global=new Global();var regions=new Regions();Bukkit.testGlobal=global;Bukkit.testRegion=regions;Bukkit.testFallback=null;
        var world=new FakeWorld();var viewer=new Viewer(world.world);Bukkit.testPlayers=List.of(viewer.player);Bukkit.testWorlds=List.of(world.world);
        Bukkit.testOwnership=entity->viewer.id.equals(ENTITY.get());
        var plugin=new FakePlugin();PlatformScheduler.init(plugin);var nanos=new java.util.concurrent.atomic.AtomicLong();
        var weather=new SnowfallWeather(plugin.getLogger(),nanos::get);
        weather.tick(true);world.storm=true;nanos.set(10_000_000_000L);weather.tick(true);
        world.storm=false;nanos.set(110_000_000_000L);weather.tick(true);viewer.drain();
        eq("observed storm extends personal snowfall",viewer.personal,WeatherType.DOWNFALL);
        check("weather lease records the login for reload recovery",!viewer.pdc.values.isEmpty());
        weather.onJoin(viewer.player);viewer.drain();
        check("late recovery does not clear a live lease",viewer.personal==WeatherType.DOWNFALL&&!viewer.pdc.values.isEmpty());
        nanos.set(199_000_000_000L);weather.tick(true);viewer.drain();eq("extension lasts 90 percent of observed storm",viewer.personal,WeatherType.DOWNFALL);
        nanos.set(200_000_000_000L);weather.tick(true);viewer.drain();
        check("expired extension returns to world weather",viewer.personal==null&&viewer.pdc.values.isEmpty());
        world.storm=true;nanos.set(300_000_000_000L);weather.tick(true);viewer.personal=WeatherType.CLEAR;
        world.storm=false;nanos.set(400_000_000_000L);weather.tick(true);viewer.drain();
        eq("another plugin's personal clear weather is respected",viewer.personal,WeatherType.CLEAR);
        viewer.personal=null;nanos.set(401_000_000_000L);weather.tick(true);viewer.drain();
        eq("unclaimed personal weather can receive the extension",viewer.personal,WeatherType.DOWNFALL);
        viewer.personal=WeatherType.CLEAR;nanos.set(402_000_000_000L);weather.tick(true);viewer.drain();
        check("another plugin's later change is not overwritten",viewer.personal==WeatherType.CLEAR&&viewer.pdc.values.isEmpty());
        viewer.personal=null;nanos.set(403_000_000_000L);weather.tick(true);viewer.drain();weather.stop();viewer.drain();
        check("deferred disable restores on player region",viewer.personal==null&&viewer.pdc.values.isEmpty());

        var interrupted=new SnowfallWeather(plugin.getLogger(),nanos::get);
        world.storm=false;nanos.set(500_000_000_000L);interrupted.tick(true);
        world.storm=true;nanos.set(510_000_000_000L);interrupted.tick(true);
        world.storm=false;nanos.set(610_000_000_000L);interrupted.tick(true);viewer.drain();
        interrupted.stop();viewer.queue.clear(); // the server cancels accepted tasks during plugin disable
        check("cancelled disable leaves a recoverable lease",viewer.personal==WeatherType.DOWNFALL&&!viewer.pdc.values.isEmpty());
        var restarted=new SnowfallWeather(plugin.getLogger(),nanos::get);
        restarted.recoverOnline();global.drain();viewer.drain();
        check("re-enable restores an interrupted same-session lease",viewer.personal==null&&viewer.pdc.values.isEmpty());
        var key=NamespacedKey.fromString("veltryx:christmas_weather_login");
        viewer.pdc.set(key,org.bukkit.persistence.PersistentDataType.LONG,viewer.login);viewer.login++;viewer.personal=WeatherType.DOWNFALL;
        restarted.onJoin(viewer.player);viewer.drain();
        check("reconnect cleanup preserves another plugin's new-session weather",viewer.personal==WeatherType.DOWNFALL&&viewer.pdc.values.isEmpty());
        check("weather state stays on the correct scheduler",world.wrong==0);
        Bukkit.testPlayers=List.of();Bukkit.testWorlds=List.of();Bukkit.testOwnership=null;Bukkit.testGlobal=null;Bukkit.testRegion=null;
    }
    private static void testWeatherStopRace() throws Exception {
        var global=new Global();var regions=new Regions();Bukkit.testGlobal=global;Bukkit.testRegion=regions;Bukkit.testFallback=null;
        var world=new FakeWorld();var viewer=new Viewer(world.world);Bukkit.testPlayers=List.of(viewer.player);Bukkit.testWorlds=List.of(world.world);
        Bukkit.testOwnership=entity->viewer.id.equals(ENTITY.get());
        var plugin=new FakePlugin();PlatformScheduler.init(plugin);var nanos=new java.util.concurrent.atomic.AtomicLong();
        var weather=new SnowfallWeather(plugin.getLogger(),nanos::get);
        weather.tick(true);world.storm=true;nanos.set(10_000_000_000L);weather.tick(true);
        world.storm=false;nanos.set(110_000_000_000L);weather.tick(true);
        viewer.weatherEntered=new java.util.concurrent.CountDownLatch(1);viewer.weatherContinue=new java.util.concurrent.CountDownLatch(1);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var sync=pool.submit(viewer::drain);
            check("weather acquisition reached the player region",viewer.weatherEntered.await(2,java.util.concurrent.TimeUnit.SECONDS));
            var stop=pool.submit(weather::stop);boolean blocked=false;
            try{stop.get(150,java.util.concurrent.TimeUnit.MILLISECONDS);}catch(java.util.concurrent.TimeoutException expected){blocked=true;}
            check("disable waits for an in-progress lease acquisition",blocked);
            viewer.weatherContinue.countDown();sync.get(2,java.util.concurrent.TimeUnit.SECONDS);stop.get(2,java.util.concurrent.TimeUnit.SECONDS);
            viewer.weatherEntered=null;viewer.weatherContinue=null;viewer.drain();
            check("disable snapshot includes the racing lease",viewer.personal==null&&viewer.pdc.values.isEmpty());
            weather.tick(true);viewer.drain();check("no lease is acquired after stop",viewer.personal==null&&viewer.pdc.values.isEmpty());
        } finally {if(viewer.weatherContinue!=null)viewer.weatherContinue.countDown();pool.shutdownNow();}
        Bukkit.testPlayers=List.of();Bukkit.testWorlds=List.of();Bukkit.testOwnership=null;Bukkit.testGlobal=null;Bukkit.testRegion=null;
    }
    private static void check(String name,boolean value){if(!value)throw new AssertionError(name);passed++;}
    private static void eq(String name,Object a,Object b){check(name+" expected="+b+" actual="+a,Objects.equals(a,b));}
    private static Object zero(Class<?> t){if(!t.isPrimitive()||t==void.class)return null;if(t==boolean.class)return false;if(t==long.class)return 0L;if(t==double.class)return 0d;if(t==float.class)return 0f;return 0;}
    private static final class MutableClock extends Clock {
        final java.util.concurrent.atomic.AtomicReference<Instant> now; final ZoneId zone;
        MutableClock(Instant now){this(new java.util.concurrent.atomic.AtomicReference<>(now),ZoneOffset.UTC);}
        MutableClock(java.util.concurrent.atomic.AtomicReference<Instant> now,ZoneId zone){this.now=now;this.zone=zone;}
        public ZoneId getZone(){return zone;}
        public Clock withZone(ZoneId zone){return new MutableClock(now,zone);}
        public Instant instant(){return now.get();} void set(Instant value){now.set(value);}
    }
    private static final class FakePlugin extends JavaPlugin { final Logger logger=Logger.getLogger("folia-snow");
        FakePlugin(){logger.setLevel(Level.OFF);}public Logger getLogger(){return logger;} }
    private static final class Task implements ScheduledTask {final Consumer<ScheduledTask> action;boolean cancelled;
        Task(Consumer<ScheduledTask> action){this.action=action;}
        public CancelledState cancel(){cancelled=true;return CancelledState.CANCELLED_BY_CALLER;}
        void fire(){if(!cancelled)action.accept(this);}void force(){action.accept(this);} }
    private static final class Global implements GlobalRegionScheduler {
        final Deque<Task> queue=new ArrayDeque<>();final List<Task> timers=new ArrayList<>();
        public ScheduledTask run(Plugin p,Consumer<ScheduledTask> c){Task t=new Task(c);queue.add(t);return t;}
        public ScheduledTask runDelayed(Plugin p,Consumer<ScheduledTask> c,long delay){return run(p,c);}
        public ScheduledTask runAtFixedRate(Plugin p,Consumer<ScheduledTask> c,long delay,long period){Task t=new Task(c);timers.add(t);return t;}
        void drain(){while(!queue.isEmpty())queue.removeFirst().fire();}void fire(){for(Task t:timers)t.fire();}
    }
    private static final class Regions implements RegionScheduler {
        final Map<Integer,Deque<Task>> queue=new HashMap<>();
        public ScheduledTask run(Plugin p,Location loc,Consumer<ScheduledTask> c){int x=loc.getBlockX()>>4;Task t=new Task(c);queue.computeIfAbsent(x,k->new ArrayDeque<>()).add(t);return t;}
        int pending(int x){return (int)queue.getOrDefault(x,new ArrayDeque<>()).stream().filter(t->!t.cancelled).count();}
        Task detach(int x){return queue.get(x).removeFirst();}
        void force(int x,Task task){REGION.set(x);try{task.force();}finally{REGION.remove();}}
        void drain(int x){REGION.set(x);try{Deque<Task> q=queue.get(x);while(q!=null&&!q.isEmpty())q.removeFirst().fire();}finally{REGION.remove();}}
    }
    private static final class FakeWorld {
        final UUID id=UUID.randomUUID();final World world;int wrong;boolean storm;
        FakeWorld(){world=(World)Proxy.newProxyInstance(World.class.getClassLoader(),new Class<?>[]{World.class},(p,m,a)->switch(m.getName()){
            case "getUID"->id;case "getEnvironment"->World.Environment.NORMAL;case "getMinHeight"->-64;
            case "hasStorm"->{if(REGION.get()!=null||ENTITY.get()!=null){wrong++;throw new IllegalStateException("weather read off global scheduler");}yield storm;}
            case "isChunkLoaded"->{guard((int)a[0]);yield true;}case "getChunkAt"->{int x=(int)a[0];guard(x);yield chunk(x);}
            case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];default->zero(m.getReturnType());});}
        void guard(int x){if(!Objects.equals(REGION.get(),x)){wrong++;throw new IllegalStateException("wrong region");}}
        Chunk chunk(int x){return (Chunk)Proxy.newProxyInstance(Chunk.class.getClassLoader(),new Class<?>[]{Chunk.class},(p,m,a)->switch(m.getName()){
            case "getX"->x;case "getZ"->0;case "getWorld"->world;default->zero(m.getReturnType());});}
    }
    private static final class Viewer implements EntityScheduler {
        final UUID id=UUID.randomUUID();final World world;final Player player;final Deque<Task> queue=new ArrayDeque<>();final Set<Long> keys=new LinkedHashSet<>(List.of(0L,1L));
        final org.bukkit.persistence.StubPersistentDataContainer pdc=new org.bukkit.persistence.StubPersistentDataContainer();
        WeatherType personal; long login=12345L;
        java.util.concurrent.CountDownLatch weatherEntered,weatherContinue;
        Viewer(World w){world=w;player=(Player)Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},(p,m,a)->switch(m.getName()){
            case "getUniqueId"->id;case "isOnline"->true;case "getScheduler"->this;
            case "getWorld"->{guard();yield world;}case "getSentChunkKeys"->{guard();yield new LinkedHashSet<>(keys);}
            case "isChunkSent"->{guard();yield keys.contains((Long)a[0]);}
            case "getPersistentDataContainer"->{guard();yield pdc;}case "getLastLogin"->{guard();yield login;}
            case "getPlayerWeather"->{guard();yield personal;}
            case "setPlayerWeather"->{guard();if(weatherEntered!=null){weatherEntered.countDown();
                if(!weatherContinue.await(3,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("weather race timed out");}
                personal=(WeatherType)a[0];yield null;}
            case "resetPlayerWeather"->{guard();personal=null;yield null;}
            case "hashCode"->System.identityHashCode(p);case "equals"->p==a[0];default->zero(m.getReturnType());});}
        void guard(){if(!id.equals(ENTITY.get()))throw new IllegalStateException("wrong player region");}
        public ScheduledTask run(Plugin p,Consumer<ScheduledTask> c,Runnable retired){Task t=new Task(c);queue.add(t);return t;}
        void drain(){ENTITY.set(id);try{while(!queue.isEmpty())queue.removeFirst().fire();}finally{ENTITY.remove();}}
    }
    private static final class Bridge implements SnowViewService.PacketAdapter {
        final Viewer viewer;final List<String> captured=new ArrayList<>(),sent=new ArrayList<>();int wrong;
        Bridge(Viewer v){viewer=v;}
        public Object capture(World world,Chunk chunk,boolean snowy){if(!Objects.equals(REGION.get(),chunk.getX())){wrong++;throw new IllegalStateException("wrong chunk");}
            String packet=chunk.getX()+":"+snowy;captured.add(packet);return packet;}
        public void send(Player p,Object packet){if(!viewer.id.equals(ENTITY.get())){wrong++;throw new IllegalStateException("wrong viewer");}sent.add((String)packet);}
        public SnowViewService.PacketSink sink(Player p){
            if(!viewer.id.equals(ENTITY.get())){wrong++;throw new IllegalStateException("connection captured off viewer region");}
            return packet -> sent.add((String)packet); // a connection can send without accessing the player
        }
    }
}
