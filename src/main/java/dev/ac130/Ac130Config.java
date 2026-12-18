package dev.ac130;
import org.bukkit.configuration.file.FileConfiguration;
import java.util.*;
/** Immutable snapshot of config.yml; swapped atomically on reload. */
public final class Ac130Config {
    public record CheckCfg(boolean enabled,double buffer,double decayPerSec,double alertVl,double punishVl,String action){}
    public final boolean transactionPings; public final int pingIntervalTicks;
    public final long alertCooldownMs; public final boolean evidenceLog;
    public final int maxCompensatedPingMs; public final long joinGraceMs, teleportGraceMs;
    public final double statisticalMinTps;
    public final Map<String,CheckCfg> checks;
    public final double reachMax, reachTolerance, killauraAngleDeg, timerCapMs;
    public final int clickerMinSamples; public final double clickerMinCps, clickerMaxCv, clickerMaxKurtosis;
    public final double scaffoldAngleDeg, velocityMinRatio, movementSpeedMargin;
    public final boolean movementSetback,mitigateEnabled; public final double mitigateVl;
    public final long blinkMinGapMs; public final int placeRatePerSec,breakRatePerSec;
    public final int chestStealSlotsPerSec; public final long totemUnknownMethodMaxMs; public final double simMargin;

    private Ac130Config(FileConfiguration c){
        transactionPings=c.getBoolean("settings.transaction-pings",true);
        pingIntervalTicks=Math.max(5,c.getInt("settings.ping-interval-ticks",20));
        alertCooldownMs=c.getLong("settings.alert-cooldown-ms",5000);
        evidenceLog=c.getBoolean("settings.evidence-log",true);
        maxCompensatedPingMs=c.getInt("settings.max-compensated-ping-ms",500);
        joinGraceMs=c.getLong("settings.join-grace-ms",3000);
        teleportGraceMs=c.getLong("settings.teleport-grace-ms",1500);
        statisticalMinTps=c.getDouble("settings.statistical-min-tps",18.5);
        Map<String,CheckCfg> m=new LinkedHashMap<>();
        var sec=c.getConfigurationSection("checks");
        if(sec!=null) for(String k:sec.getKeys(false)){
            String p="checks."+k+".";
            m.put(k,new CheckCfg(c.getBoolean(p+"enabled",true),c.getDouble(p+"buffer",3),
                c.getDouble(p+"decay-per-sec",0.15),c.getDouble(p+"alert-vl",1),
                c.getDouble(p+"punish-vl",999),c.getString(p+"action","none")));
        }
        // Upgrade safety: checks added in newer versions appear with safe
        // alert-only defaults even when an old config.yml is kept.
        for(String id:new String[]{"badpackets","timer","reach","occlusion","killaura",
                "autoclicker","aim","scaffold","crystal","inventory","velocity","movement",
                "totem","blink","noswing","criticals","sprint","block","simulation"})
            m.putIfAbsent(id,new CheckCfg(true,3,0.15,1,999,"none"));
        checks=Collections.unmodifiableMap(m);
        reachMax=c.getDouble("thresholds.reach-max",3.0);
        reachTolerance=c.getDouble("thresholds.reach-tolerance",0.15);
        killauraAngleDeg=c.getDouble("thresholds.killaura-angle-deg",78);
        timerCapMs=c.getDouble("thresholds.timer-cap-ms",120);
        clickerMinSamples=c.getInt("thresholds.clicker-min-samples",50);
        clickerMinCps=c.getDouble("thresholds.clicker-min-cps",8);
        clickerMaxCv=c.getDouble("thresholds.clicker-max-cv",0.12);
        clickerMaxKurtosis=c.getDouble("thresholds.clicker-max-kurtosis",-0.6);
        scaffoldAngleDeg=c.getDouble("thresholds.scaffold-angle-deg",82);
        velocityMinRatio=c.getDouble("thresholds.velocity-min-ratio",0.18);
        movementSpeedMargin=c.getDouble("thresholds.movement-speed-margin",1.35);
        movementSetback=c.getBoolean("thresholds.movement-setback",false);
        mitigateEnabled=c.getBoolean("thresholds.mitigate-enabled",true);
        mitigateVl=c.getDouble("thresholds.mitigate-vl",4);
        blinkMinGapMs=c.getLong("thresholds.blink-min-gap-ms",400);
        placeRatePerSec=c.getInt("thresholds.place-rate-per-sec",14);
        breakRatePerSec=c.getInt("thresholds.break-rate-per-sec",7);
        chestStealSlotsPerSec=c.getInt("thresholds.chest-steal-slots-per-sec",9);
        totemUnknownMethodMaxMs=c.getLong("thresholds.totem-unknown-method-max-ms",250);
        simMargin=c.getDouble("thresholds.sim-margin",1.12);
    }
    public static Ac130Config from(FileConfiguration c){return new Ac130Config(c);}
    public CheckCfg check(String id){
        return checks.getOrDefault(id,new CheckCfg(true,3,0.15,1,999,"none"));
    }
}
