package dev.superseller.veltryx.smoke;

import dev.superseller.veltryx.config.VeltryxConfig;
import dev.superseller.veltryx.config.Messages;
import dev.superseller.veltryx.market.AhService;
import dev.superseller.veltryx.market.OrderService;
import dev.superseller.veltryx.economy.EconomyService;
import dev.superseller.veltryx.model.BuyOrder;
import dev.superseller.veltryx.model.AhListing;
import dev.superseller.veltryx.shop.SellPrices;
import dev.superseller.veltryx.shop.SellService;
import dev.superseller.veltryx.storage.DataStore;
import dev.superseller.veltryx.storage.SqliteDataStore;
import dev.superseller.veltryx.util.Money;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

/** Optional integration test: run with an actual SQLite JDBC driver on the classpath. */
public final class SqliteIntegrationTest {
    private static int passed, failed;
    public static void main(String[] args) throws Exception {
        Class.forName("org.sqlite.JDBC");
        Path dir=Files.createTempDirectory("veltryx-sqlite-integration-");
        try {
            run(dir.resolve("old.db"));
            testBountyTransactions(dir.resolve("bounty.db"));
            testStatsProfiles(dir.resolve("stats.db"));
            testHighValueSale(dir.resolve("high-value-sale.db"));
            testAdventTransactions(dir.resolve("advent.db"));
            testAdventRollbackFailure(dir.resolve("advent-rollback.db"));
            testTransferRollbackFailure(dir.resolve("transfer-rollback.db"));
            testPostCommitResetFailure(dir.resolve("advent-reset.db"), true);
            testPostCommitResetFailure(dir.resolve("transfer-reset.db"), false);
        }
        finally {try(var paths=Files.walk(dir)){paths.sorted(Comparator.reverseOrder()).forEach(p -> {try {Files.deleteIfExists(p);}catch(Exception ignored){}});}}
        System.out.println("SQLite integration: "+passed+" passed, "+failed+" failed.");
        if(failed>0)System.exit(1);
    }
    private static void testStatsProfiles(Path file) {
        Logger log=Logger.getLogger("sqlite-stats-test"); log.setLevel(java.util.logging.Level.OFF);
        UUID older=UUID.randomUUID(), newer=UUID.randomUUID();
        SqliteDataStore store=new SqliteDataStore(file.toFile(),log); store.load();
        store.upsertProfile(older,"Alex",1_000L,3_600_000L,true);
        store.upsertProfile(newer,"aLEX",2_000L,120_000L,true);
        eq("SQLite case-insensitive name lookup selects latest",store.findProfileByName("alex").uuid(),newer);
        store.upsertProfile(newer,"Blake",3_000L,0L,true);
        eq("SQLite renamed player does not shadow old name",store.findProfileByName("ALEX").uuid(),older);
        eq("SQLite unknown profile is not fabricated",store.findProfileByName("Nobody"),null);
        store.setBalanceExact(older,"Alex",Money.parseExact("12345678901234567890.75"));
        store.setShards(older,12_345L); store.setDeaths(older,67L); store.setKills(older,89L);
        store.close();
        SqliteDataStore restarted=new SqliteDataStore(file.toFile(),log); restarted.load();
        eq("SQLite offline name survives restart",restarted.findProfileByName("aLeX").uuid(),older);
        eq("SQLite playtime survives restart",restarted.getProfile(older).playtimeMs(),3_600_000L);
        eq("SQLite stats money stays exact",restarted.getBalanceExact(older),Money.parseExact("12345678901234567890.75"));
        eq("SQLite stats shards survive restart",restarted.shards(older),12_345L);
        eq("SQLite stats deaths survive restart",restarted.deaths(older),67L);
        eq("SQLite stats kills survive restart",restarted.kills(older),89L);
        eq("SQLite renamed profile survives restart",restarted.findProfileByName("blake").uuid(),newer);
        restarted.close();
    }

    private static void testBountyTransactions(Path file) throws Exception {
        String url="jdbc:sqlite:"+file.toAbsolutePath();
        Logger log=Logger.getLogger("sqlite-bounty-test");log.setLevel(java.util.logging.Level.OFF);
        UUID payer=UUID.randomUUID(),victim=UUID.randomUUID(),killer=UUID.randomUUID();
        BigInteger balance=new BigInteger("987654321098765432109876543210"), amount=new BigInteger("123456789012345678901234");
        var config=new VeltryxConfig(new YamlConfiguration());
        var store=new SqliteDataStore(file.toFile(),log);store.load();var economy=new EconomyService(store,config);
        economy.setBalanceExact(payer,"Payer",balance);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER deny_bounty BEFORE INSERT ON vel_bounties BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        boolean failed=false;try{economy.addBounty(payer,"Payer",victim,"Victim",amount);}catch(IllegalStateException expected){failed=true;}
        check("SQLite failed bounty insert reported",failed);
        eq("SQLite failed bounty insert rolls back account cache",economy.getBalanceExact(payer),balance);
        eq("SQLite failed bounty insert leaves no bounty",store.bounty(victim),null);
        var disk=new SqliteDataStore(file.toFile(),log);disk.load();
        eq("SQLite failed bounty insert rolls back account on disk",disk.getBalanceExact(payer),balance);
        eq("SQLite failed bounty insert leaves disk empty",disk.bounty(victim),null);disk.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()){st.execute("DROP TRIGGER deny_bounty");}
        check("SQLite bounty escrow succeeds",economy.addBounty(payer,"Payer",victim,"Victim",amount));
        eq("SQLite bounty escrow debits exact cents",economy.getBalanceExact(payer),balance.subtract(amount));store.close();
        store=new SqliteDataStore(file.toFile(),log);store.load();economy=new EconomyService(store,config);
        eq("SQLite bounty survives restart",store.bounty(victim).amount(),amount);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER deny_claim BEFORE DELETE ON vel_bounties BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        failed=false;try{economy.claimBounty(victim,killer,"Killer");}catch(IllegalStateException expected){failed=true;}
        check("SQLite failed payout reported",failed);
        eq("SQLite failed payout does not credit killer",economy.getBalanceExact(killer),BigInteger.ZERO);
        eq("SQLite failed payout retains bounty cache",store.bounty(victim).amount(),amount);
        disk=new SqliteDataStore(file.toFile(),log);disk.load();
        eq("SQLite failed payout rolls back killer on disk",disk.getBalanceExact(killer),BigInteger.ZERO);
        eq("SQLite failed payout retains bounty on disk",disk.bounty(victim).amount(),amount);disk.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()){st.execute("DROP TRIGGER deny_claim");}
        eq("SQLite pays full bounty",economy.claimBounty(victim,killer,"Killer"),amount);
        eq("SQLite replay cannot pay twice",economy.claimBounty(victim,killer,"Killer"),BigInteger.ZERO);store.close();
        disk=new SqliteDataStore(file.toFile(),log);disk.load();
        eq("SQLite claim remains cleared",disk.bounty(victim),null);
        eq("SQLite killer payout persists",disk.getBalanceExact(killer),amount);
        eq("SQLite payer debit persists",disk.getBalanceExact(payer),balance.subtract(amount));disk.close();
    }

    private static void testAdventTransactions(Path file) throws Exception {
        String url="jdbc:sqlite:"+file.toAbsolutePath();
        Logger log=Logger.getLogger("sqlite-advent-test"); log.setLevel(java.util.logging.Level.OFF);
        UUID player=UUID.randomUUID();
        SqliteDataStore store=new SqliteDataStore(file.toFile(),log); store.load();
        UUID candy=UUID.randomUUID();
        var candyChecks=new java.util.concurrent.atomic.AtomicInteger();
        eq("SQLite stale candy claim rolls back", store.claimAdvent(candy,2026,6,25,null,true,
                ()->candyChecks.getAndIncrement()==0), DataStore.AdventClaim.STALE_DATE);
        eq("SQLite stale candy not cached",store.pendingCandyCanes(candy),0);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER deny_candy BEFORE INSERT ON vel_candy_pending BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        boolean candyFailed=false;
        try { store.claimAdvent(candy,2026,6,25,null,true,()->true); } catch(IllegalStateException expected) { candyFailed=true; }
        check("SQLite candy insert failure reported",candyFailed);
        eq("SQLite candy failure rolls back shards",store.shards(candy),0L);
        eq("SQLite candy failure rolls back claim",store.adventClaims(candy,2026),0);
        var candyFailureDisk=new SqliteDataStore(file.toFile(),log); candyFailureDisk.load();
        eq("SQLite candy failure rolls back disk claim",candyFailureDisk.adventClaims(candy,2026),0);
        eq("SQLite candy failure rolls back disk shards",candyFailureDisk.shards(candy),0L);
        eq("SQLite candy failure leaves no disk candy",candyFailureDisk.pendingCandyCanes(candy),0); candyFailureDisk.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) { st.execute("DROP TRIGGER deny_candy"); }
        eq("SQLite candy claim succeeds",store.claimAdvent(candy,2026,6,25,null,true,()->true),DataStore.AdventClaim.CLAIMED);
        eq("SQLite repeat candy claim rejected",store.claimAdvent(candy,2026,6,25,null,true,()->true),DataStore.AdventClaim.ALREADY_CLAIMED);
        var candyDisk=new SqliteDataStore(file.toFile(),log); candyDisk.load();
        eq("SQLite candy persisted",candyDisk.pendingCandyCanes(candy),1);
        eq("SQLite candy and shards persisted",candyDisk.shards(candy),25L); candyDisk.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER deny_candy_take BEFORE DELETE ON vel_candy_pending BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        candyFailed=false; try { store.takePendingCandyCane(candy); } catch(IllegalStateException expected) { candyFailed=true; }
        check("SQLite failed delivery reservation is reported",candyFailed);
        eq("SQLite failed reservation retains candy",store.pendingCandyCanes(candy),1);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) { st.execute("DROP TRIGGER deny_candy_take"); }
        check("SQLite candy reservation succeeds",store.takePendingCandyCane(candy));
        check("SQLite candy cannot be taken twice",!store.takePendingCandyCane(candy));
        candyDisk=new SqliteDataStore(file.toFile(),log); candyDisk.load();
        eq("SQLite candy reservation persisted",candyDisk.pendingCandyCanes(candy),0); candyDisk.close();
        store.setShards(player,100);
        testShardReadIsolation(store,player);
        UUID stale=UUID.randomUUID();
        var checks=new java.util.concurrent.atomic.AtomicInteger();
        eq("SQLite rejects a date change after SQL writes",
                store.claimAdvent(stale,2026,24,25,"christmas_hat",()->checks.getAndIncrement()==0), DataStore.AdventClaim.STALE_DATE);
        eq("SQLite stale claim has no cached bit",store.adventClaims(stale,2026),0);
        eq("SQLite stale claim has no cached reward",store.shards(stale),0L);
        check("SQLite stale claim has no cached ownership",!store.ownsCollectible(stale,"christmas_hat"));
        var staleDisk=new SqliteDataStore(file.toFile(),log); staleDisk.load();
        eq("SQLite stale claim has no disk bit",staleDisk.adventClaims(stale,2026),0);
        eq("SQLite stale claim has no disk reward",staleDisk.shards(stale),0L);
        check("SQLite stale claim has no disk ownership",!staleDisk.ownsCollectible(stale,"christmas_hat")); staleDisk.close();
        checks.set(0); boolean guardFailed=false;
        try { store.claimAdvent(stale,2026,24,25,"christmas_hat",()->{
            if(checks.getAndIncrement()==0)return true;
            throw new IllegalStateException("injected clock failure");
        }); } catch(IllegalStateException expected) { guardFailed=true; }
        check("SQLite clock failure is reported",guardFailed);
        staleDisk=new SqliteDataStore(file.toFile(),log); staleDisk.load();
        eq("SQLite clock failure rolls back disk claim",staleDisk.adventClaims(stale,2026),0);
        eq("SQLite clock failure rolls back disk reward",staleDisk.shards(stale),0L);
        check("SQLite clock failure rolls back disk ownership",!staleDisk.ownsCollectible(stale,"christmas_hat")); staleDisk.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER deny_advent BEFORE INSERT ON vel_advent BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        boolean failed=false;
        try { store.claimAdvent(player,2026,1,25,null); } catch(IllegalStateException expected) { failed=true; }
        check("SQLite failed claim is reported",failed);
        eq("SQLite failed claim rolls back shard cache",store.shards(player),100L);
        eq("SQLite failed claim leaves no bit",store.adventClaims(player,2026),0);
        var disk=new SqliteDataStore(file.toFile(),log); disk.load();
        eq("SQLite failed claim rolls back shard on disk",disk.shards(player),100L);
        eq("SQLite failed claim leaves disk mask empty",disk.adventClaims(player,2026),0); disk.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) { st.execute("DROP TRIGGER deny_advent"); }
        check("SQLite claim succeeds after repair",store.claimAdvent(player,2026,1,25,null));
        check("SQLite repeat claim cannot pay again",!store.claimAdvent(player,2026,1,25,null));
        eq("SQLite exactly one reward",store.shards(player),125L);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER deny_collectible BEFORE INSERT ON vel_collectibles BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        failed=false;
        try { store.claimAdvent(player,2026,24,0,"christmas_hat"); } catch(IllegalStateException expected) { failed=true; }
        check("SQLite failed hat unlock is reported",failed);
        check("SQLite failed hat does not publish ownership",!store.ownsCollectible(player,"christmas_hat"));
        check("SQLite failed hat rolls back claim bit",(store.adventClaims(player,2026)&(1<<23))==0);
        disk=new SqliteDataStore(file.toFile(),log); disk.load();
        check("SQLite failed hat also rolls back disk ownership",!disk.ownsCollectible(player,"christmas_hat"));
        check("SQLite failed hat also rolls back disk bit",(disk.adventClaims(player,2026)&(1<<23))==0); disk.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) { st.execute("DROP TRIGGER deny_collectible"); }
        check("SQLite hat unlock succeeds after repair",store.claimAdvent(player,2026,24,0,"christmas_hat"));
        disk=new SqliteDataStore(file.toFile(),log); disk.load();
        check("SQLite ownership persisted immediately",disk.ownsCollectible(player,"christmas_hat"));
        check("SQLite day-24 bit persisted immediately",(disk.adventClaims(player,2026)&(1<<23))!=0);
        eq("SQLite payout persisted immediately",disk.shards(player),125L); disk.close();
        UUID recipient=UUID.randomUUID(); store.setShards(recipient,20L);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER deny_shard_recipient BEFORE UPDATE ON vel_shards WHEN NEW.uuid='"+recipient
                    +"' BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        failed=false; try { store.transferShards(player,recipient,10); } catch(IllegalStateException expected) { failed=true; }
        check("SQLite failed two-account shard transfer is reported",failed);
        eq("SQLite failed shard transfer restores source",store.shards(player),125L);
        eq("SQLite failed shard transfer restores recipient",store.shards(recipient),20L);
        disk=new SqliteDataStore(file.toFile(),log); disk.load();
        eq("SQLite failed shard transfer rolls back source on disk",disk.shards(player),125L);
        eq("SQLite failed shard transfer rolls back recipient on disk",disk.shards(recipient),20L); disk.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) { st.execute("DROP TRIGGER deny_shard_recipient"); }
        check("SQLite shard transfer succeeds after repair",store.transferShards(player,recipient,10));
        disk=new SqliteDataStore(file.toFile(),log); disk.load();
        eq("SQLite shard debit persists",disk.shards(player),115L); eq("SQLite shard credit persists",disk.shards(recipient),30L);
        disk.close(); store.close();
    }

    private static void testAdventRollbackFailure(Path file) throws Exception {
        Logger log=Logger.getLogger("sqlite-advent-rollback-test"); log.setLevel(java.util.logging.Level.OFF);
        SqliteDataStore store=new SqliteDataStore(file.toFile(),log); store.load();
        var field=SqliteDataStore.class.getDeclaredField("connection"); field.setAccessible(true);
        Connection real=(Connection)field.get(store); boolean[] autoCommitEnabled={false};
        Connection broken=(Connection)java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},(proxy,method,args)->{
                    if(method.getName().equals("rollback"))throw new java.sql.SQLException("injected rollback failure");
                    if(method.getName().equals("setAutoCommit")&&Boolean.TRUE.equals(args[0]))autoCommitEnabled[0]=true;
                    try{return method.invoke(real,args);}catch(java.lang.reflect.InvocationTargetException ex){throw ex.getCause();}
                });
        field.set(store,broken); UUID player=UUID.randomUUID(); var checks=new java.util.concurrent.atomic.AtomicInteger();
        boolean failed=false;
        try { store.claimAdvent(player,2026,24,25,"christmas_hat",()->checks.getAndIncrement()==0); }
        catch(IllegalStateException expected) { failed=true; }
        check("SQLite rollback failure is reported",failed);
        check("SQLite never enables auto-commit after rollback failure",!autoCommitEnabled[0]);
        check("SQLite abandons the failed connection",field.get(store)==null&&real.isClosed());
        failed=false; try { store.claimAdvent(player,2026,24,25,"christmas_hat"); }
        catch(IllegalStateException expected) { failed=true; }
        check("SQLite refuses subsequent claims on the failed connection",failed);
        SqliteDataStore disk=new SqliteDataStore(file.toFile(),log); disk.load();
        eq("SQLite abandoned transaction did not commit its claim",disk.adventClaims(player,2026),0);
        eq("SQLite abandoned transaction did not commit shards",disk.shards(player),0L);
        check("SQLite abandoned transaction did not commit ownership",!disk.ownsCollectible(player,"christmas_hat"));
        disk.close(); store.close();
    }

    private static void testTransferRollbackFailure(Path file) throws Exception {
        Logger log=Logger.getLogger("sqlite-transfer-rollback-test"); log.setLevel(java.util.logging.Level.OFF);
        SqliteDataStore store=new SqliteDataStore(file.toFile(),log); store.load();
        UUID source=UUID.randomUUID(), target=UUID.randomUUID(); store.setShards(source,100); store.setShards(target,20);
        var field=SqliteDataStore.class.getDeclaredField("connection"); field.setAccessible(true);
        Connection real=(Connection)field.get(store); boolean[] autoCommitEnabled={false};
        var writes=new java.util.concurrent.atomic.AtomicInteger();
        Connection broken=(Connection)java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},(proxy,method,args)->{
                    if(method.getName().equals("rollback"))throw new java.sql.SQLException("injected rollback failure");
                    if(method.getName().equals("setAutoCommit")&&Boolean.TRUE.equals(args[0]))autoCommitEnabled[0]=true;
                    try {
                        Object value=method.invoke(real,args);
                        if(method.getName().equals("prepareStatement")&&value instanceof java.sql.PreparedStatement statement)
                            return java.lang.reflect.Proxy.newProxyInstance(java.sql.PreparedStatement.class.getClassLoader(),
                                    new Class<?>[]{java.sql.PreparedStatement.class},(p,m,a)->{
                                        if(m.getName().equals("executeUpdate")&&writes.incrementAndGet()==2)
                                            throw new java.sql.SQLException("injected recipient write failure");
                                        try{return m.invoke(statement,a);}catch(java.lang.reflect.InvocationTargetException ex){throw ex.getCause();}
                                    });
                        return value;
                    } catch(java.lang.reflect.InvocationTargetException ex){throw ex.getCause();}
                });
        field.set(store,broken); boolean failed=false;
        try { store.transferShards(source,target,10); } catch(IllegalStateException expected) { failed=true; }
        check("SQLite transfer rollback failure is reported",failed);
        check("SQLite never enables auto-commit after a failed transfer rollback",!autoCommitEnabled[0]);
        check("SQLite abandons the failed transfer connection",field.get(store)==null&&real.isClosed());
        failed=false; try { store.transferShards(source,target,10); } catch(IllegalStateException expected) { failed=true; }
        check("SQLite refuses further transfers on the failed connection",failed);
        SqliteDataStore disk=new SqliteDataStore(file.toFile(),log); disk.load();
        eq("SQLite abandoned transfer leaves source unchanged",disk.shards(source),100L);
        eq("SQLite abandoned transfer leaves recipient unchanged",disk.shards(target),20L);
        disk.close(); store.close();
    }

    /** A reset failure after commit abandons the connection, but the committed reward remains successful. */
    private static void testPostCommitResetFailure(Path file, boolean adventClaim) throws Exception {
        Logger log=Logger.getLogger("sqlite-reset-failure-test"); log.setLevel(java.util.logging.Level.OFF);
        SqliteDataStore store=new SqliteDataStore(file.toFile(),log); store.load();
        UUID source=UUID.randomUUID(), target=UUID.randomUUID();
        store.setShards(source,100); store.setShards(target,20);
        var field=SqliteDataStore.class.getDeclaredField("connection"); field.setAccessible(true);
        Connection real=(Connection)field.get(store);
        Connection broken=(Connection)java.lang.reflect.Proxy.newProxyInstance(Connection.class.getClassLoader(),
                new Class<?>[]{Connection.class},(proxy,method,args)->{
                    if(method.getName().equals("setAutoCommit")&&Boolean.TRUE.equals(args[0]))
                        throw new java.sql.SQLException("injected post-commit reset failure");
                    try{return method.invoke(real,args);}catch(java.lang.reflect.InvocationTargetException ex){throw ex.getCause();}
                });
        field.set(store,broken);
        boolean ok=adventClaim ? store.claimAdvent(source,2026,24,25,"christmas_hat")
                               : store.transferShards(source,target,10);
        String type=adventClaim ? "claim" : "transfer";
        check("SQLite committed "+type+" stays successful despite reset failure",ok);
        check("SQLite abandons "+type+" connection after reset failure",field.get(store)==null&&real.isClosed());
        eq("SQLite "+type+" publishes committed source balance",store.shards(source),adventClaim?125L:90L);
        if(adventClaim) {
            check("SQLite committed claim publishes ownership",store.ownsCollectible(source,"christmas_hat"));
            check("SQLite committed claim publishes its bit",(store.adventClaims(source,2026)&(1<<23))!=0);
        } else eq("SQLite committed transfer publishes recipient balance",store.shards(target),30L);
        boolean refused=false;
        try { store.transferShards(source,target,1); } catch(IllegalStateException expected) { refused=true; }
        check("SQLite refuses writes after "+type+" reset failure",refused);
        SqliteDataStore disk=new SqliteDataStore(file.toFile(),log); disk.load();
        eq("SQLite committed "+type+" source is durable",disk.shards(source),adventClaim?125L:90L);
        if(adventClaim) {
            check("SQLite committed claim ownership survives restart",disk.ownsCollectible(source,"christmas_hat"));
            check("SQLite committed claim bit survives restart",(disk.adventClaims(source,2026)&(1<<23))!=0);
        } else eq("SQLite committed transfer recipient is durable",disk.shards(target),30L);
        disk.close(); store.close();
    }

    private static void testShardReadIsolation(SqliteDataStore store, UUID player) throws Exception {
        var field=SqliteDataStore.class.getDeclaredField("lock");field.setAccessible(true);Object lock=field.get(store);
        var pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var started=new java.util.concurrent.CountDownLatch(2);
            java.util.concurrent.Future<Long> one;
            java.util.concurrent.Future<java.util.Map<UUID,Long>> all;
            synchronized(lock) {
                one=pool.submit(()->{started.countDown();return store.shards(player);});
                all=pool.submit(()->{started.countDown();return store.shardBalances();});
                check("SQLite shard readers started",started.await(2,java.util.concurrent.TimeUnit.SECONDS));
                boolean blocked=false;try{one.get(150,java.util.concurrent.TimeUnit.MILLISECONDS);}catch(java.util.concurrent.TimeoutException expected){blocked=true;}
                check("SQLite balance waits for an atomic transfer",blocked);
                blocked=false;try{all.get(150,java.util.concurrent.TimeUnit.MILLISECONDS);}catch(java.util.concurrent.TimeoutException expected){blocked=true;}
                check("SQLite leaderboard waits for an atomic transfer",blocked);
            }
            eq("SQLite balance resumes after transfer lock",one.get(2,java.util.concurrent.TimeUnit.SECONDS),100L);
            eq("SQLite leaderboard resumes after transfer lock",all.get(2,java.util.concurrent.TimeUnit.SECONDS).get(player),100L);
        } finally {pool.shutdownNow();}
    }
    private static void testHighValueSale(Path file) throws Exception {
        String url="jdbc:sqlite:"+file.toAbsolutePath();
        Logger log=Logger.getLogger("sqlite-sell-test"); log.setLevel(java.util.logging.Level.OFF);
        SqliteDataStore store=new SqliteDataStore(file.toFile(),log); store.load();
        EconomyService economy=new EconomyService(store,new VeltryxConfig(new YamlConfiguration()));
        UUID seller=UUID.randomUUID();
        var player=testPlayer(seller,"HighValueSeller",new TestInventory());
        BigInteger opening=BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.valueOf(12_345L));
        BigInteger payout=BigInteger.valueOf(7_500_000_000L), expected=opening.add(payout);
        economy.setBalanceExact(seller,"HighValueSeller",opening);
        SellService service=new SellService(economy,new SellPrices(Path.of("src/main/resources/sell-prices.yml")));
        ItemStack wings=new ItemStack(Material.ELYTRA);
        var sale=service.sell(player,List.of(wings));
        check("SQLite high-value elytra sale succeeds",sale.ok());
        eq("SQLite elytra sale pays $75 million",sale.earned(),payout);
        eq("SQLite elytra sale consumes the item",wings.getAmount(),0);
        eq("SQLite elytra sale credits above-long balance",economy.getBalanceExact(seller),expected);

        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER reject_high_sale BEFORE UPDATE ON vel_accounts WHEN NEW.uuid='"+seller
                    +"' BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        ItemStack rejected=new ItemStack(Material.ELYTRA);
        Logger sellLog=Logger.getLogger(SellService.class.getName()); var sellLevel=sellLog.getLevel();
        sellLog.setLevel(java.util.logging.Level.OFF);
        SellService.Result failedSale;
        try { failedSale=service.sell(player,List.of(rejected)); }
        finally { sellLog.setLevel(sellLevel); }
        eq("SQLite failed high-value credit reports an error",failedSale.failKey(),"shop.transaction-error");
        eq("SQLite failed high-value credit preserves the item",rejected.getAmount(),1);
        eq("SQLite failed high-value credit preserves the balance",economy.getBalanceExact(seller),expected);
        store.close();
        SqliteDataStore reopened=new SqliteDataStore(file.toFile(),log); reopened.load();
        eq("SQLite high-value sale survives restart exactly",reopened.getBalanceExact(seller),expected);
        reopened.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement();
                var rows=st.executeQuery("SELECT balance_exact FROM vel_accounts WHERE uuid='"+seller+"'")) {
            check("SQLite high-value account exists on disk",rows.next());
            eq("SQLite stores exact high-value balance as text",rows.getString(1),expected.toString());
        }
    }

    private static void run(Path file) throws Exception {
        String url="jdbc:sqlite:"+file.toAbsolutePath();
        UUID a=UUID.randomUUID(), b=UUID.randomUUID();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TABLE vel_accounts (uuid TEXT PRIMARY KEY, name TEXT, balance INTEGER)");
            st.execute("INSERT INTO vel_accounts VALUES ('"+a+"','Alice',123456789)");
            st.execute("CREATE TABLE vel_orders (id TEXT PRIMARY KEY,buyer TEXT,buyer_name TEXT,material TEXT,amount INTEGER,filled INTEGER,price_each INTEGER,created INTEGER,expires INTEGER,closed INTEGER)");
            st.execute("INSERT INTO vel_orders VALUES ('old','"+a+"','Alice','IRON_INGOT',5,3,100,1,9999999999999,0)");
            st.execute("CREATE TABLE vel_ah (id TEXT PRIMARY KEY,seller TEXT,seller_name TEXT,material TEXT,amount INTEGER,price INTEGER,listed INTEGER,expires INTEGER,closed INTEGER)");
            st.execute("INSERT INTO vel_ah VALUES ('old-ah','"+a+"','Alice','DIAMOND',3,12345,1,9999999999999,0)");
            // Pre-slot schema: the upgrade must preserve names, coordinates and icons.
            st.execute("CREATE TABLE vel_homes (owner TEXT, name TEXT, world TEXT, x REAL, y REAL, z REAL, yaw REAL, pitch REAL, icon TEXT, PRIMARY KEY(owner,name))");
            for(int i=0;i<5;i++) st.execute("INSERT INTO vel_homes VALUES ('"+a+"','old"+i+"','world',"+(10+i)+",64,"+(20+i)+",90,5,'DIAMOND')");
        }
        Logger log=Logger.getLogger("sqlite-integration"); log.setLevel(java.util.logging.Level.OFF);
        SqliteDataStore store=new SqliteDataStore(file.toFile(),log); store.load();
        eq("old integer balance migrated",store.getBalanceExact(a),BigInteger.valueOf(123456789));
        var homeConfig=new VeltryxConfig(new YamlConfiguration());
        var homeEconomy=new EconomyService(store,homeConfig);
        var homeMessages=new Messages(new org.bukkit.plugin.java.JavaPlugin() { });
        var homeService=new dev.superseller.veltryx.home.HomeService(store,homeEconomy,homeMessages,homeConfig);
        var homePlayer=testPlayer(a,"Alice",new TestInventory());
        eq("SQLite legacy homes retained",store.homesFor(a).size(),5);
        eq("SQLite legacy capacity migrated",homeService.availableSlots(homePlayer),5);
        eq("SQLite legacy paid capacity inferred",homeService.purchasedSlots(homePlayer),1);
        eq("SQLite legacy icon preserved",homeService.icon(a,"old0"),"DIAMOND");
        eq("SQLite next paid price",homeService.nextPrice(homePlayer),125_000L);
        check("SQLite home purchase succeeds",homeService.purchase(homePlayer,1).ok());
        eq("SQLite home purchase charged",store.getBalanceExact(a),BigInteger.valueOf(123331789));
        eq("SQLite home capacity increases",homeService.purchasedSlots(homePlayer),2);
        java.util.logging.Logger homeLog=java.util.logging.Logger.getLogger(dev.superseller.veltryx.home.HomeService.class.getName());
        var homeLogLevel=homeLog.getLevel();homeLog.setLevel(java.util.logging.Level.OFF);
        try {
            try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
                st.execute("CREATE TRIGGER reject_home_capacity BEFORE UPDATE ON vel_home_capacity BEGIN SELECT RAISE(ABORT, 'blocked'); END");
            }
            var failure=homeService.purchase(homePlayer,1);
            check("SQLite capacity write failure reported",!failure.ok() && failure.templateKey().equals("home.storage-error"));
            eq("SQLite failed capacity purchase refunds balance",store.getBalanceExact(a),BigInteger.valueOf(123331789));
            eq("SQLite failed capacity purchase leaves cache unchanged",homeService.purchasedSlots(homePlayer),2);
            try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
                st.execute("DROP TRIGGER reject_home_capacity");
                st.execute("CREATE TRIGGER reject_home_rename BEFORE UPDATE ON vel_homes WHEN NEW.name='blocked' BEGIN SELECT RAISE(ABORT, 'blocked'); END");
            }
            check("SQLite rename write failure reported",!homeService.rename(homePlayer,"old0","blocked").ok());
            check("SQLite failed rename leaves original intact",homeService.find(a,"old0")!=null && homeService.find(a,"blocked")==null);
            try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {st.execute("DROP TRIGGER reject_home_rename");}
        } finally {homeLog.setLevel(homeLogLevel);}
        check("SQLite legacy home rename succeeds",homeService.rename(homePlayer,"old0","harbor").ok());
        eq("SQLite renamed home keeps icon",homeService.icon(a,"harbor"),"DIAMOND");
        eq("SQLite renamed home keeps coordinate",homeService.find(a,"harbor").x(),10.0);
        BuyOrder legacy=order(store,"old");
        eq("legacy order total migrated exactly",legacy.totalCents(),BigInteger.valueOf(500));
        eq("legacy auction price migrated exactly",listing(store,"old-ah").priceExactCents(),BigInteger.valueOf(12345));
        eq("legacy auction remains material-only",listing(store,"old-ah").itemData(),null);
        eq("legacy fills are not minted automatically",legacy.claimable(),0);
        BuyOrder collected=new BuyOrder(legacy.id(),legacy.buyer(),legacy.buyerName(),legacy.material(),legacy.amount(),
                legacy.filled(),legacy.priceEachCents(),legacy.created(),legacy.expires(),legacy.closed(),2);
        store.saveBuyOrder(collected);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER reject_order BEFORE UPDATE ON vel_orders BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        boolean rejectedOrder=false;
        try{store.saveBuyOrder(legacy);}catch(IllegalStateException expected){rejectedOrder=true;}
        check("sqlite order write failure reported",rejectedOrder);
        eq("sqlite failed order write leaves cache intact",order(store,"old").collected(),2);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {st.execute("DROP TRIGGER reject_order");}
        BigInteger marketTotal=new BigInteger("123456789012345678901234567890123456789");
        String itemData=java.util.Base64.getEncoder().encodeToString(new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND, 3).serializeAsBytes());
        AhListing auction=new AhListing("big-ah",a,"Alice","DIAMOND",3,marketTotal,1,9_999_999_999_999L,false,itemData);
        BuyOrder largeOrder=new BuyOrder("big-order",a,"Alice","IRON_INGOT",3,1,marketTotal,1,9_999_999_999_999L,false,0);
        store.saveAhListing(auction);store.saveBuyOrder(largeOrder);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER reject_ah BEFORE UPDATE ON vel_ah BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        boolean rejectedAh=false;
        try {store.saveAhListing(auction.withClosed(true));} catch(IllegalStateException expected) {rejectedAh=true;}
        check("SQLite auction write failure reported",rejectedAh);
        check("SQLite auction write failure leaves cache intact",!listing(store,"big-ah").closed());
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {st.execute("DROP TRIGGER reject_ah");}
        EconomyService economy=new EconomyService(store,new VeltryxConfig(new YamlConfiguration()));
        BigInteger big=Money.parseExact("3l");
        economy.setBalanceExact(a,"Alice",big); economy.setBalanceExact(b,"Bob",big.multiply(BigInteger.TWO));
        eq("large sqlite account exact",store.getBalanceExact(a),big);
        eq("sqlite top uses full precision",store.top(2).get(0).uuid(),b);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("CREATE TRIGGER reject_b BEFORE UPDATE ON vel_accounts WHEN NEW.uuid = '"+b+"' BEGIN SELECT RAISE(ABORT, 'blocked'); END");
        }
        boolean failedTransfer=false;
        try {economy.transferExact(a,"Alice",b,"Bob",Money.parseExact("1l"));}
        catch(IllegalStateException expected){failedTransfer=true;}
        check("failed sqlite transaction reported",failedTransfer);
        eq("failed sqlite transfer retains source cache",store.getBalanceExact(a),big);
        eq("failed sqlite transfer retains destination cache",store.getBalanceExact(b),big.multiply(BigInteger.TWO));
        SqliteDataStore readBack=new SqliteDataStore(file.toFile(),log);readBack.load();
        eq("failed sqlite transaction rolled back source on disk",readBack.getBalanceExact(a),big);
        eq("failed sqlite transaction rolled back destination on disk",readBack.getBalanceExact(b),big.multiply(BigInteger.TWO));
        readBack.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {st.execute("DROP TRIGGER reject_b");}
        check("successful sqlite transfer",economy.transferExact(a,"Alice",b,"Bob",Money.parseExact("1l")));
        UUID sellerId=UUID.randomUUID(), buyerId=UUID.randomUUID();
        TestInventory sellerInventory=new TestInventory(), buyerInventory=new TestInventory();
        var seller=testPlayer(sellerId,"SqlSeller",sellerInventory); var buyer=testPlayer(buyerId,"SqlBuyer",buyerInventory);
        BigInteger tradeTotal=Money.parseExact("123456789012345678901234567.89");
        economy.setBalanceExact(buyerId,"SqlBuyer",tradeTotal.multiply(BigInteger.TWO));
        var tradeItem=new org.bukkit.inventory.ItemStack(org.bukkit.Material.EMERALD,7);
        var meta=tradeItem.getItemMeta();meta.displayName(new net.kyori.adventure.text.StubComponent("SQLite item"));
        var key=org.bukkit.NamespacedKey.minecraft("sqlite_auction");
        meta.getPersistentDataContainer().set(key,org.bukkit.persistence.PersistentDataType.STRING,"persisted");
        meta.addEnchant(org.bukkit.enchantments.Enchantment.MENDING,1,true);tradeItem.setItemMeta(meta);
        sellerInventory.setItemInMainHand(tradeItem.clone());
        var config=new VeltryxConfig(new YamlConfiguration());
        var messages=new Messages(new org.bukkit.plugin.java.JavaPlugin() { });
        var market=new AhService(store,economy,messages,config);
        var created=market.listHeldItem(seller,tradeTotal);check("SQLite marketplace lists held item",created.ok());
        String tradeId=created.values().get("id");
        check("SQLite marketplace clears only held stack",sellerInventory.getItemInMainHand()==null);
        var pendingItem=new org.bukkit.inventory.ItemStack(org.bukkit.Material.DIAMOND,2);
        var pendingMeta=pendingItem.getItemMeta();pendingMeta.displayName(new net.kyori.adventure.text.StubComponent("Pending item"));pendingItem.setItemMeta(pendingMeta);
        var pending=market.createDraft(seller,pendingItem);check("SQLite creates reclaimable draft",pending.ok());String draftId=pending.values().get("id");
        store.close();
        SqliteDataStore restarted=new SqliteDataStore(file.toFile(),log); restarted.load();
        eq("SQLite home capacity survives restart",restarted.purchasedHomeSlots(a),2);
        eq("SQLite renamed home icon survives restart",restarted.homeIcon(a,"harbor"),"DIAMOND");
        var retainedHome=restarted.homesFor(a).stream().filter(h -> h.name().equals("harbor")).findFirst().orElseThrow();
        check("SQLite home coordinates and assigned slot survive restart",retainedHome.x()==10.0 && retainedHome.slot()>0);
        eq("order collection survives SQLite restart",order(restarted,"old").collected(),2);
        eq("SQLite retains remaining claim",order(restarted,"old").claimable(),1);
        eq("large sqlite source survives restart",restarted.getBalanceExact(a),Money.parseExact("2l"));
        eq("large sqlite destination survives restart",restarted.getBalanceExact(b),Money.parseExact("7l"));
        eq("SQLite auction total survives restart",listing(restarted,"big-ah").priceExactCents(),marketTotal);
        eq("SQLite auction item data survives restart",listing(restarted,"big-ah").itemData(),itemData);
        check("failed SQLite listing update leaves disk intact",!listing(restarted,"big-ah").closed());
        eq("SQLite order total survives restart",order(restarted,"big-order").totalCents(),marketTotal);
        eq("SQLite partial order escrow survives restart",order(restarted,"big-order").refundCents(),largeOrder.refundCents());
        var restartedEconomy=new EconomyService(restarted,config);
        var restartedMarket=new AhService(restarted,restartedEconomy,messages,config);
        check("SQLite auction draft survives restart",listing(restarted,draftId).isDraft());
        check("SQLite draft retains item data",restartedMarket.listingItem(listing(restarted,draftId)).isSimilar(pendingItem));
        check("SQLite draft can be reclaimed after restart",restartedMarket.reclaim(seller,draftId).ok());
        check("SQLite draft returns original item",sellerInventory.getItem(0).isSimilar(pendingItem));
        sellerInventory.setItem(0,null);
        check("SQLite listing is still live after restart",!listing(restarted,tradeId).closed());
        check("SQLite marketplace buys listing after restart",restartedMarket.buy(buyer,tradeId).ok());
        var received=buyerInventory.getItem(0);
        check("SQLite delivers original custom stack",received!=null && received.getAmount()==7 && received.isSimilar(tradeItem));
        eq("SQLite delivers custom metadata",received.getItemMeta().getPersistentDataContainer().get(key,org.bukkit.persistence.PersistentDataType.STRING),"persisted");
        eq("SQLite trade debits exact total",restartedEconomy.getBalanceExact(buyerId),tradeTotal);
        eq("SQLite trade credits exact total",restartedEconomy.getBalanceExact(sellerId),tradeTotal);
        var orderService=new OrderService(restarted,restartedEconomy,messages,config);
        var placed=orderService.create(buyer,"IRON_INGOT",3,BigInteger.valueOf(101));
        check("SQLite creates exact-total order",placed.ok());String orderId=placed.values().get("id");
        sellerInventory.setItemInMainHand(new org.bukkit.inventory.ItemStack(org.bukkit.Material.IRON_INGOT,1));
        check("SQLite partial order fill succeeds",orderService.fill(seller,orderId,1).ok());
        restarted.close();
        var verifyTrade=new SqliteDataStore(file.toFile(),log);verifyTrade.load();
        check("SQLite completed sale remains closed",listing(verifyTrade,tradeId).closed());
        eq("SQLite seller payouts survive restart",verifyTrade.getBalanceExact(sellerId),tradeTotal.add(BigInteger.valueOf(34)));
        var verifyEconomy=new EconomyService(verifyTrade,config);var resumed=new OrderService(verifyTrade,verifyEconomy,messages,config);
        check("SQLite partial order can be cancelled after restart",resumed.cancel(buyer,orderId).ok());
        eq("SQLite restart refunds exact remainder",verifyEconomy.getBalanceExact(buyerId),tradeTotal.subtract(BigInteger.valueOf(34)));
        check("SQLite partial claim survives restart and cancellation",resumed.claim(buyer,orderId).ok());
        eq("SQLite order buyer receives item",buyerInventory.getItem(1).getType(),org.bukkit.Material.IRON_INGOT);
        var factory = new dev.superseller.veltryx.spawner.SpawnerItems(new org.bukkit.plugin.java.JavaPlugin() {
            @Override public Logger getLogger() { return log; }
        });
        var identity = new dev.superseller.veltryx.spawner.SpawnerItems.Identity(UUID.randomUUID(), dev.superseller.veltryx.spawner.SpawnerType.COW);
        sellerInventory.setItemInMainHand(factory.create(identity, 3));
        var latestMarket = new AhService(verifyTrade, verifyEconomy, messages, config);
        var spawnerListing = latestMarket.listHeldItem(seller, BigInteger.valueOf(100));
        check("SQLite accepts an identity-bearing spawner", spawnerListing.ok());
        String spawnerId = spawnerListing.values().get("id"); verifyTrade.close();
        var verifySpawner = new SqliteDataStore(file.toFile(), log); verifySpawner.load();
        var spawnerMarket = new AhService(verifySpawner, new EconomyService(verifySpawner, config), messages, config);
        check("SQLite restart can reclaim identity-bearing spawner", spawnerMarket.reclaim(seller, spawnerId).ok());
        eq("SQLite restart preserves spawner identity", factory.identity(sellerInventory.getItem(0)), identity);
        eq("SQLite restart preserves spawner item quantity",sellerInventory.getItem(0).getAmount(),3);
        verifySpawner.close();
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("UPDATE vel_homes SET x='invalid' WHERE owner='"+a+"' AND name='harbor'");
        }
        var badHome=new SqliteDataStore(file.toFile(),log);boolean badHomeRefused=false;
        try{badHome.load();}catch(IllegalStateException expected){badHomeRefused=true;}finally{badHome.close();}
        check("invalid SQLite home coordinates fail closed",badHomeRefused);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement();
                var rs=st.executeQuery("SELECT x FROM vel_homes WHERE owner='"+a+"' AND name='harbor'")) {
            check("invalid SQLite home remains unchanged for repair",rs.next() && "invalid".equals(rs.getString(1)));
        }
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("UPDATE vel_homes SET x=10 WHERE owner='"+a+"' AND name='harbor'");
            st.execute("UPDATE vel_home_capacity SET purchased=-1 WHERE owner='"+a+"'");
        }
        var badCapacity=new SqliteDataStore(file.toFile(),log);boolean badCapacityRefused=false;
        try{badCapacity.load();}catch(IllegalStateException expected){badCapacityRefused=true;}finally{badCapacity.close();}
        check("invalid SQLite home capacity fails closed",badCapacityRefused);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("UPDATE vel_home_capacity SET purchased=2 WHERE owner='"+a+"'");
            st.execute("UPDATE vel_orders SET collected=99 WHERE id='old'");
        }
        SqliteDataStore badOrder=new SqliteDataStore(file.toFile(),log); boolean badOrderRefused=false;
        try{badOrder.load();}catch(IllegalStateException expected){badOrderRefused=true;}finally{badOrder.close();}
        check("corrupt SQLite order fails closed",badOrderRefused);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("UPDATE vel_orders SET collected=2 WHERE id='old'");
            st.execute("UPDATE vel_orders SET total_exact='broken' WHERE id='big-order'");
        }
        SqliteDataStore badTotal=new SqliteDataStore(file.toFile(),log); boolean badTotalRefused=false;
        try{badTotal.load();}catch(IllegalStateException expected){badTotalRefused=true;}finally{badTotal.close();}
        check("invalid exact order total fails closed",badTotalRefused);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("UPDATE vel_orders SET total_exact='"+marketTotal+"' WHERE id='big-order'");
            st.execute("UPDATE vel_ah SET price_exact='broken' WHERE id='big-ah'");
        }
        SqliteDataStore badAh=new SqliteDataStore(file.toFile(),log); boolean badAhRefused=false;
        try{badAh.load();}catch(IllegalStateException expected){badAhRefused=true;}finally{badAh.close();}
        check("invalid exact auction total fails closed",badAhRefused);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement()) {
            st.execute("UPDATE vel_ah SET price_exact='"+marketTotal+"' WHERE id='big-ah'");
            st.execute("UPDATE vel_accounts SET balance_exact='broken' WHERE uuid='"+a+"'");
        }
        SqliteDataStore invalid=new SqliteDataStore(file.toFile(),log); boolean refused=false;
        try{invalid.load();}catch(IllegalStateException expected){refused=true;} finally{invalid.close();}
        check("invalid sqlite exact balance fails closed",refused);
        try(Connection db=DriverManager.getConnection(url);Statement st=db.createStatement();var rs=st.executeQuery("SELECT balance_exact FROM vel_accounts WHERE uuid='"+a+"'")) {
            check("invalid sqlite value is not overwritten",rs.next() && "broken".equals(rs.getString(1)));
        }
    }
    private static org.bukkit.entity.Player testPlayer(UUID id,String name,TestInventory inventory) {
        return (org.bukkit.entity.Player)java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.entity.Player.class.getClassLoader(),new Class<?>[]{org.bukkit.entity.Player.class},(proxy,method,args)->switch(method.getName()) {
                    case "getUniqueId" -> id; case "getName" -> name; case "getInventory" -> inventory; case "isOnline" -> true;
                    case "equals" -> proxy==args[0]; case "hashCode" -> id.hashCode(); case "toString" -> name;
                    default -> {
                        Class<?> type=method.getReturnType();
                        if(type==boolean.class) yield false;
                        if(type==int.class) yield 0;
                        if(type==long.class) yield 0L;
                        yield null;
                    }
                });
    }
    private static final class TestInventory implements org.bukkit.inventory.PlayerInventory {
        final org.bukkit.inventory.ItemStack[] items=new org.bukkit.inventory.ItemStack[36];
        public void setItem(int slot,org.bukkit.inventory.ItemStack item){items[slot]=item;}
        public org.bukkit.inventory.ItemStack getItem(int slot){return items[slot];}
        public int getSize(){return items.length;}
        public org.bukkit.inventory.ItemStack[] getContents(){return items;}
        public org.bukkit.inventory.InventoryHolder getHolder(){return null;}
        public org.bukkit.inventory.ItemStack getChestplate(){return null;}
        public org.bukkit.inventory.ItemStack getItemInMainHand(){return items[0];}
        public void setItemInMainHand(org.bukkit.inventory.ItemStack item){items[0]=item;}
        public java.util.HashMap<Integer,org.bukkit.inventory.ItemStack> addItem(org.bukkit.inventory.ItemStack... stacks){
            var left=new java.util.HashMap<Integer,org.bukkit.inventory.ItemStack>();
            for(int j=0;j<stacks.length;j++){
                int slot=firstEmpty(); if(slot<0)left.put(j,stacks[j]);else items[slot]=stacks[j].clone();
            }
            return left;
        }
    }
    private static BuyOrder order(SqliteDataStore store,String id) {return store.allBuyOrders().stream().filter(o->o.id().equals(id)).findFirst().orElseThrow();}
    private static AhListing listing(SqliteDataStore store,String id) {return store.allAhListings().stream().filter(a->a.id().equals(id)).findFirst().orElseThrow();}
    private static void check(String name,boolean ok){if(ok)passed++;else{failed++;System.out.println("FAIL "+name);}}
    private static void eq(String name,Object actual,Object expected){check(name+" expected="+expected+" actual="+actual,java.util.Objects.equals(actual,expected));}
}
