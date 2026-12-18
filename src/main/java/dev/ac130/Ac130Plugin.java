package dev.ac130;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPing;
import dev.ac130.check.CheckEngine;
import dev.ac130.core.Vec3;
import dev.ac130.packet.Ac130PacketListener;
import dev.ac130.state.PlayerState;
import net.momirealms.sparrow.ui.SparrowUI;
import io.github.retrooper.packetevents.factory.spigot.SpigotPacketEventsBuilder;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.InventoryView;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffectType;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ac130: alert-first anticheat for modern crystal/anchor/mace/sword PvP.
 * PacketEvents (shaded+relocated) for detection inputs in wire order;
 * Paper events for semantic state; main-thread snapshots bridge the two.
 */
public final class Ac130Plugin extends JavaPlugin implements Listener {
    private volatile Ac130Config config;
    private CheckEngine engine; private AlertManager alerts;
    private final Map<UUID,PlayerState> states=new ConcurrentHashMap<>();
    private final Map<Integer,UUID> playerByEntityId=new ConcurrentHashMap<>();
    private final Set<Integer> crystalIds=ConcurrentHashMap.newKeySet();
    private final Map<Integer,Long> knownEntityIds=new ConcurrentHashMap<>(); // id -> last seen ms (grace for in-flight attacks on just-died entities)
    private final Map<String,Boolean> checkOverrides=new ConcurrentHashMap<>();
    public boolean checkEnabled(String id){return checkOverrides.getOrDefault(id,true);}
    public void setCheckEnabled(String id,boolean on){checkOverrides.put(id,on);}
    /** Intave-style trust score 0..100 for staff triage; not a verdict. */
    public double trust(PlayerState s){return Math.max(0,100-s.violations.totalVl()*6);}
    private volatile double tps=20.0; private long lastTickNanos;

    @Override public void onLoad(){
        PacketEvents.setAPI(SpigotPacketEventsBuilder.build(this));
        PacketEvents.getAPI().getSettings().checkForUpdates(false).bStats(false);
        PacketEvents.getAPI().load();
    }
    @Override public void onEnable(){
        saveDefaultConfig();
        config=Ac130Config.from(getConfig());
        engine=new CheckEngine(this); alerts=new AlertManager(this);
        SparrowUI.getInstance().setUp(this);
        PacketEvents.getAPI().getEventManager().registerListener(new Ac130PacketListener(this));
        PacketEvents.getAPI().init();
        getServer().getPluginManager().registerEvents(this,this);
        var cmd=getCommand("ac130");
        if(cmd!=null)cmd.setExecutor(new Ac130Command(this));
        for(Player p:Bukkit.getOnlinePlayers())stateFor(p);
        // 1-tick snapshot + TPS measurement
        lastTickNanos=System.nanoTime();
        Bukkit.getScheduler().runTaskTimer(this,this::tick,1L,1L);
        // transaction pings
        Bukkit.getScheduler().runTaskTimer(this,this::sendPings,40L,20L);
        getLogger().info("=== ac130 === alert-first packet anticheat");
        getLogger().info("ac130 enabled: "+config.checks.size()+" checks, alert-first. "
            +"Calibrate alert-only before enabling kick actions.");
    }
    @Override public void onDisable(){
        try{PacketEvents.getAPI().terminate();}catch(Throwable ignored){}
    }
    public Ac130Config config(){return config;}
    public CheckEngine engine(){return engine;}
    public AlertManager alerts(){return alerts;}
    public double tps(){return tps;}
    public PlayerState state(UUID id){return id==null?null:states.get(id);}
    public Collection<PlayerState> states(){return states.values();}
    public PlayerState stateByEntityId(int entityId){
        UUID id=playerByEntityId.get(entityId);
        return id==null?null:states.get(id);
    }
    public boolean isCrystal(int entityId){return crystalIds.contains(entityId);}
    public boolean knownEntity(int entityId){Long seen=knownEntityIds.get(entityId);return (seen!=null&&System.currentTimeMillis()-seen<3000)||playerByEntityId.containsKey(entityId);}
    public void reload(){
        reloadConfig(); config=Ac130Config.from(getConfig());
        getLogger().info("ac130 config reloaded ("+config.checks.size()+" checks).");
    }
    private PlayerState stateFor(Player p){
        return states.computeIfAbsent(p.getUniqueId(),
            id->new PlayerState(id,p.getName(),config.timerCapMs));
    }

    private void tick(){
        long nowNanos=System.nanoTime();
        double ms=(nowNanos-lastTickNanos)/1_000_000.0;
        lastTickNanos=nowNanos;
        if(ms>0)tps=tps*0.95+Math.min(20,1000.0/Math.max(ms,50))*0.05;
        long now=System.currentTimeMillis();
        for(Player p:Bukkit.getOnlinePlayers()){
            PlayerState s=stateFor(p);
            playerByEntityId.put(p.getEntityId(),p.getUniqueId());
            knownEntityIds.put(p.getEntityId(),now);
            snapshot(p,s,now);
            s.violations.decayAll(now,check->config.check(check).decayPerSec(),0.5);
        }
        if(now%1000<50)refreshEntities();
    }
    private void refreshEntities(){
        crystalIds.clear();
        long now=System.currentTimeMillis();
        knownEntityIds.entrySet().removeIf(en->now-en.getValue()>10000);
        for(World w:Bukkit.getWorlds())
            for(Entity e:w.getEntities()){
                knownEntityIds.put(e.getEntityId(),now);
                if(e instanceof EnderCrystal)crystalIds.add(e.getEntityId());
            }
    }
    private void snapshot(Player p,PlayerState s,long now){
        Location loc=p.getLocation();
        s.pushHistory(now,new Vec3(loc.getX(),loc.getY(),loc.getZ()),p.getHeight());
        s.bypass=p.hasPermission("ac130.bypass");
        s.creative=p.getGameMode()==GameMode.CREATIVE;
        s.spectator=p.getGameMode()==GameMode.SPECTATOR;
        s.gliding=p.isGliding(); s.riptiding=p.isRiptiding();
        s.inVehicle=p.isInsideVehicle(); s.swimming=p.isSwimming();
        s.levitation=p.hasPotionEffect(PotionEffectType.LEVITATION);
        s.slowFalling=p.hasPotionEffect(PotionEffectType.SLOW_FALLING);
        var speed=p.getPotionEffect(PotionEffectType.SPEED);
        s.speedEffect=speed!=null; s.speedAmplifier=speed==null?0:speed.getAmplifier();
        s.eyeHeight=p.getEyeHeight(); s.bodyHeight=p.getHeight();
        s.pingMs=p.getPing();
        s.heldItem=p.getInventory().getItemInMainHand().getType().name();
        s.offhandItem=p.getInventory().getItemInOffHand().getType().name();
        s.blocking=p.isBlocking();
        s.usingItem=p.isHandRaised();
        InventoryView view=p.getOpenInventory();
        s.inventoryOpen=view!=null&&view.getType()!=org.bukkit.event.inventory.InventoryType.CRAFTING
            &&view.getType()!=org.bukkit.event.inventory.InventoryType.CREATIVE;
        // Real container only (chest/barrel/shulker/ender chest held by a
        // block or entity). Custom GUI menus have plugin/null holders and
        // must never trip chest-stealer or container click-rate checks.
        s.containerOpen=false;
        if(view!=null){
            var holder=view.getTopInventory().getHolder();
            s.containerOpen=holder instanceof org.bukkit.block.BlockState
                ||holder instanceof Entity
                ||view.getType()==org.bukkit.event.inventory.InventoryType.ENDER_CHEST;
        }
        s.snapshotSneaking=p.isSneaking();
        s.snapshotSprinting=p.isSprinting();
        Block below=p.getWorld().getBlockAt(loc.getBlockX(),loc.getBlockY()-1,loc.getBlockZ());
        Block feet=p.getWorld().getBlockAt(loc);
        s.blockBelow=below.getType().name(); s.blockAtFeet=feet.getType().name();
        var jumpBoost=p.getPotionEffect(PotionEffectType.JUMP_BOOST);
        s.jumpBoostAmplifier=jumpBoost==null?-1:jumpBoost.getAmplifier();
        // Ground support under the player AABB footprint (corners + centre,
        // two layers for slabs/fences whose collision top is above the block).
        s.supportBelow=false;
        outer:
        for(double dx:new double[]{-0.29,0,0.29})for(double dz:new double[]{-0.29,0,0.29})
            for(double dy:new double[]{-0.1,-0.6}){
                Block b=p.getWorld().getBlockAt(
                    (int)Math.floor(loc.getX()+dx),(int)Math.floor(loc.getY()+dy),(int)Math.floor(loc.getZ()+dz));
                String n=b.getType().name();
                if(b.getType().isSolid()||n.contains("CARPET")||n.contains("LILY")||n.contains("SNOW")
                        ||n.contains("SCAFFOLDING")||n.contains("BED")||n.contains("CAKE")){
                    s.supportBelow=true;break outer;
                }
            }
        s.fallDistance=p.getFallDistance();
        // auto-totem refill observation
        if(s.lastTotemPopMs>0&&s.totemRefillMs<0&&"TOTEM_OF_UNDYING".equals(s.offhandItem)){
            long reaction=now-s.lastTotemPopMs;
            s.totemRefillMs=now;
            if(reaction<2000)engine.onTotemRefill(s,reaction);
        }
    }
    private void sendPings(){
        if(!config.transactionPings)return;
        for(Player p:Bukkit.getOnlinePlayers()){
            PlayerState s=state(p.getUniqueId()); if(s==null)continue;
            try{
                var user=PacketEvents.getAPI().getPlayerManager().getUser(p);
                if(user==null)continue;
                int id=++s.pingSeq;
                s.pingSent.put(id,System.currentTimeMillis());
                if(s.pingSent.size()>32)s.pingSent.clear();
                user.sendPacket(new WrapperPlayServerPing(id));
            }catch(Throwable ignored){}
        }
    }
    // ---------- Bukkit semantic events ----------
    @EventHandler public void onJoin(PlayerJoinEvent e){
        PlayerState s=stateFor(e.getPlayer());
        s.graceUntilMs=System.currentTimeMillis()+config.joinGraceMs;
        s.alertsEnabled=e.getPlayer().hasPermission("ac130.alerts");
    }
    @EventHandler public void onQuit(PlayerQuitEvent e){
        PlayerState s=states.remove(e.getPlayer().getUniqueId());
        playerByEntityId.remove(e.getPlayer().getEntityId());
    }
    @EventHandler public void onTeleport(PlayerTeleportEvent e){
        PlayerState s=state(e.getPlayer().getUniqueId());
        if(s!=null){s.graceUntilMs=System.currentTimeMillis()+config.teleportGraceMs;s.timer.reset();s.airTicks=0;s.blink.reset();s.prevDelta=null;}
    }
    @EventHandler public void onRespawn(PlayerRespawnEvent e){
        PlayerState s=state(e.getPlayer().getUniqueId());
        if(s!=null){s.graceUntilMs=System.currentTimeMillis()+config.joinGraceMs;s.blink.reset();s.prevDelta=null;}
    }
    @EventHandler public void onWorldChange(PlayerChangedWorldEvent e){
        PlayerState s=state(e.getPlayer().getUniqueId());
        if(s!=null)s.graceUntilMs=System.currentTimeMillis()+config.teleportGraceMs;
    }
    @EventHandler public void onResurrect(EntityResurrectEvent e){
        if(e.getEntity() instanceof Player p){
            PlayerState s=state(p.getUniqueId());
            if(s!=null)engine.onTotemPop(s,System.currentTimeMillis());
        }
    }
    @EventHandler public void onInteract(PlayerInteractEvent e){
        Material m=e.getMaterial();
        if(m==Material.WIND_CHARGE){
            PlayerState s=state(e.getPlayer().getUniqueId());
            if(s!=null)s.lastWindMs=System.currentTimeMillis();
        }
    }
    @EventHandler public void onDamage(EntityDamageByEntityEvent e){
        if(e.getDamager() instanceof Player p&&p.getInventory().getItemInMainHand().getType()==Material.MACE){
            PlayerState s=state(p.getUniqueId());
            if(s!=null)s.lastWindMs=System.currentTimeMillis(); // wind-burst launch grace
        }
    }
    @EventHandler public void onSpawn(EntitySpawnEvent e){
        knownEntityIds.put(e.getEntity().getEntityId(),System.currentTimeMillis());
        if(e.getEntity() instanceof EnderCrystal)crystalIds.add(e.getEntity().getEntityId());
    }
}
