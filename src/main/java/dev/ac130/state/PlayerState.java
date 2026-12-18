package dev.ac130.state;
import dev.ac130.core.*;
import java.util.*;
import java.util.concurrent.*;
/**
 * Per-player state. Packet fields are written on Netty threads, snapshot
 * fields on the main thread; volatile/atomic where shared. Check logic for
 * one player effectively serialises on its channel for packet-driven checks.
 */
public final class PlayerState {
    public final UUID uuid; public final String name;
    public final long joinMs=System.currentTimeMillis();
    public final ViolationTracker violations=new ViolationTracker();
    public volatile boolean alertsEnabled;
    public volatile boolean debug;
    public volatile long graceUntilMs=System.currentTimeMillis()+3000;

    // --- packet-stream state (Netty) ---
    public volatile Vec3 lastPos; public volatile double lastYaw,lastPitch;
    public volatile boolean lastOnGround=true;
    public volatile long lastFlyingMs; public volatile long lastFlyingNanos; public volatile long lastPosNanos;
    public volatile int invMoveStreak; public volatile double prevInvDelta;
    public final TimerBalance timer;
    public volatile double prevYaw,prevPitch; public volatile long prevRotMs;
    public volatile double yawBeforeSnap; public volatile long snapMs; public volatile double snapDelta;
    public final ClickStats leftClicks=new ClickStats(80);
    public final ClickStats rightClicks=new ClickStats(80);
    public volatile long lastSwingMs,lastAttackMs,lastPlaceMs,lastUseMs,lastClickWindowMs;
    public volatile int lastAttackTarget=-1; public volatile long lastTargetSwitchMs;
    public final Deque<Long> attackTimes=new ArrayDeque<>();
    public final Deque<Integer> recentTargets=new ArrayDeque<>();
    public final Deque<Double> pitchDeltas=new ArrayDeque<>();
    public volatile long lastCrystalBreakMs,lastCrystalPlaceMs,lastAnchorMs;
    public volatile double crystalYawBefore; public volatile long crystalSnapMs;
    public final Deque<Long> placeTimes=new ArrayDeque<>();
    public final Deque<Long> windowClickTimes=new ArrayDeque<>();
    public volatile int sprinting; // 1 sprint, 0 unknown/stopped
    // velocity expectation
    public volatile Vec3 expectedVelocity; public volatile long velocitySentMs,velocityAckMs;
    public volatile Vec3 velocityStartPos; public volatile int velocitySamples;
    public volatile double velocityTaken;
    // transaction ping
    public final ConcurrentHashMap<Integer,Long> pingSent=new ConcurrentHashMap<>();
    public volatile int pingSeq; public volatile long measuredRttMs=-1;
    public volatile int lastPongId=-1; public volatile long pongOutOfOrder;
    // movement
    public volatile int airTicks; public volatile double lastVy; public volatile int hoverTicks;
    public volatile Vec3 lastGroundPos;
    public volatile long lastAlertMs,lastClickerFlagMs,lastAimFlagMs,lastAimEvalMs,lastScaffoldFlagMs; public volatile int fallTicks,placeBelowStreak,crystalStreak; public volatile double lastPlacePitch=999; public volatile long lastSetbackMs; public final ConcurrentHashMap<String,Long> alertCooldown=new ConcurrentHashMap<>();
    // --- Phase 1 coverage state ---
    public final BlinkTracker blink=new BlinkTracker();
    public final RateWindow placeRate=new RateWindow();
    public final RateWindow breakRate=new RateWindow();
    public final RateWindow clickSlotRate=new RateWindow();
    public final RateWindow quickMoveRate=new RateWindow();
    public final Deque<Long> pendingAttacks=new ArrayDeque<>();
    public volatile boolean sneaking;
    public volatile long lastSwapMs,lastCloseWindowMs,lastDigStartMs,lastBlockFlagMs,lastBlinkFlagMs;
    public volatile String lastDigPos="";
    public volatile int sprintStreak,critHopStreak,nofallStreak,fastClickStreak,vehicleMoveStreak;
    public volatile long lastMiniHopMs,lastCritHopMs;
    // totem-pop window context (reset on pop, read on refill)
    public volatile int totemWindowClicks,totemWindowSwaps,totemWindowAttacks,totemWindowSwings,totemWindowPlaces;
    public volatile double totemWindowDistance,totemWindowYawDelta;
    public volatile boolean totemWindowSprinted;
    // movement simulation (Phase 2)
    public volatile Vec3 prevDelta; public volatile boolean prevSimOnGround=true;
    public volatile int supportStreak;

    // --- main-thread snapshot (semantic state packets can't tell us) ---
    public volatile boolean bypass,creative,spectator,gliding,riptiding,inVehicle,swimming;
    public volatile boolean levitation,slowFalling,speedEffect,inventoryOpen,blocking,usingItem;
    public volatile boolean containerOpen,snapshotSneaking,snapshotSprinting,supportBelow;
    public volatile int jumpBoostAmplifier=-1;
    public volatile int speedAmplifier; public volatile double eyeHeight=1.62,bodyHeight=1.8;
    public volatile int pingMs; public volatile String heldItem="AIR",offhandItem="AIR";
    public volatile String blockBelow="AIR",blockAtFeet="AIR";
    public volatile double fallDistance; public volatile long lastTotemPopMs,lastExplosionMs,lastWindMs;
    public volatile long totemRefillMs=-1; public final Deque<Long> totemRefillReactions=new ArrayDeque<>();
    /** Position history (main thread, per tick) for reach rewind. */
    public record Sample(long ms,Vec3 pos,double height){}
    public final Deque<Sample> history=new ArrayDeque<>();
    public volatile Vec3 snapshotPos;

    public PlayerState(UUID uuid,String name,double timerCapMs){
        this.uuid=uuid;this.name=name;this.timer=new TimerBalance(timerCapMs);
    }
    public boolean inGrace(long now){return now<graceUntilMs;}
    public boolean exemptMovement(){
        return bypass||creative||spectator||gliding||riptiding||inVehicle||levitation;
    }
    /** Rewound position at (now - rewindMs), interpolated between samples. */
    public Vec3 positionAt(long targetMs){
        Sample prev=null;
        synchronized(history){
            for(Sample s:history){
                if(s.ms()>=targetMs){
                    if(prev==null)return s.pos();
                    double span=s.ms()-prev.ms();
                    if(span<=0)return s.pos();
                    double t=(double)(targetMs-prev.ms())/span;
                    return prev.pos().add(s.pos().sub(prev.pos()).scale(t));
                }
                prev=s;
            }
            return prev==null?snapshotPos:prev.pos();
        }
    }
    public void pushHistory(long ms,Vec3 pos,double height){
        synchronized(history){
            history.addLast(new Sample(ms,pos,height));
            while(history.size()>60)history.pollFirst();
        }
        snapshotPos=pos;
    }
}
