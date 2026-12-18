package dev.ac130.check;
import dev.ac130.*;
import dev.ac130.core.*;
import dev.ac130.state.PlayerState;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import java.util.*;

/**
 * All check logic. Packet-driven methods run on Netty threads; anything
 * touching the Bukkit world is queued to the main thread. Every check is
 * buffer+decay gated: single events never alert, sustained patterns do.
 * Statistical checks are alert-only by config default and suppressed at
 * low TPS. Movement here is conservative threshold sanity, NOT simulation.
 */
public final class CheckEngine {
    private final Ac130Plugin plugin;
    public CheckEngine(Ac130Plugin plugin){this.plugin=plugin;}

    public void flag(PlayerState s,String check,double weight,String detail){
        if(s.bypass)return;
        Ac130Config cfg=plugin.config();
        Ac130Config.CheckCfg cc=cfg.check(check);
        if(!cc.enabled()||!plugin.checkEnabled(check))return;
        long now=System.currentTimeMillis();
        boolean crossed=s.violations.flag(check,weight,cc.buffer(),now);
        if(s.debug)plugin.getLogger().info("[debug] "+s.name+" "+check+" w="+weight+" "+detail);
        if(!crossed)return;
        double vl=s.violations.vl(check);
        if(vl>=cc.alertVl())plugin.alerts().alert(s,check,vl,detail);
        if(vl>=cc.punishVl()&&"kick".equalsIgnoreCase(cc.action())){
            Bukkit.getScheduler().runTask(plugin,()->{
                Player p=Bukkit.getPlayer(s.uuid);
                if(p!=null)p.kick(net.kyori.adventure.text.Component.text("Disconnected"));
            });
        }
    }
    private boolean statisticalOk(){return plugin.tps()>=plugin.config().statisticalMinTps;}

    // ---------------- flying / movement / timer / aim ----------------
    public void onFlying(PlayerState s,Vec3 pos,double yaw,double pitch,boolean onGround,
                         boolean hasPos,boolean hasRot,long nowMs,long nowNanos){
        Ac130Config cfg=plugin.config();
        // BadPackets: impossible rotation / position values.
        if(hasRot&&(Double.isNaN(yaw)||Double.isNaN(pitch)||Math.abs(pitch)>90.01))
            flag(s,"badpackets",2,"invalid rotation pitch="+fmt(pitch));
        if(hasPos&&(Double.isNaN(pos.x())||Double.isNaN(pos.y())||Double.isNaN(pos.z())
                ||Math.abs(pos.x())>3.0e7||Math.abs(pos.z())>3.0e7||pos.y()<-512||pos.y()>4096))
            flag(s,"badpackets",2,"invalid position "+pos);

        // Timer balance (skip join grace so login burst can't flag).
        if(nowMs-s.joinMs>1500){
            double excess=s.timer.onPacket(nowNanos);
            if(excess>0)flag(s,"timer",Math.min(2,excess/60.0),"excess="+fmt(excess)+"ms");
        } else s.timer.onPacket(nowNanos);

        // Blink/fakelag: gap in flying packets then a tight burst. One cycle
        // is lag; the buffer requires repeated cycles before any alert.
        if(nowMs-s.joinMs>3000&&!s.inGrace(nowMs)&&statisticalOk()){
            double moved=(hasPos&&s.lastPos!=null)?pos.sub(s.lastPos).length():0;
            String blinkDetail=s.blink.onPacket(nowMs,moved,cfg.blinkMinGapMs);
            if(blinkDetail!=null)flag(s,"blink",1,blinkDetail);
        } else s.blink.reset();
        // No-swing: an attack with no swing animation packet around it.
        synchronized(s.pendingAttacks){
            while(!s.pendingAttacks.isEmpty()&&nowMs-s.pendingAttacks.peekFirst()>250){
                long attackMs=s.pendingAttacks.pollFirst();
                if(s.lastSwingMs<attackMs-60)flag(s,"noswing",0.7,"attack without swing packet");
            }
        }
        // Totem-pop window context for the dedicated totem check.
        if(s.lastTotemPopMs>0&&s.totemRefillMs<0&&nowMs-s.lastTotemPopMs<2000){
            if(hasPos&&s.lastPos!=null)s.totemWindowDistance+=pos.sub(s.lastPos).horizontalLength();
            if(hasRot)s.totemWindowYawDelta+=Angles.yawDelta(yaw,s.prevYaw);
            if(s.sprinting==1)s.totemWindowSprinted=true;
        }

        // Rotation tracking: snap + GCD samples + silent-rotation return.
        if(hasRot&&s.prevRotMs>0){
            double dyaw=Angles.yawDelta(yaw,s.prevYaw);
            double dpitch=pitch-s.prevPitch;
            if(Math.abs(dpitch)>0.001){
                synchronized(s.pitchDeltas){s.pitchDeltas.addLast(dpitch);while(s.pitchDeltas.size()>60)s.pitchDeltas.pollFirst();}
            }
            if(dyaw>45){s.yawBeforeSnap=s.prevYaw;s.snapMs=nowMs;s.snapDelta=dyaw;}
            // Silent rotation: snapped away for an interaction, now back ~exactly.
            if(s.crystalSnapMs>0&&nowMs-s.crystalSnapMs<200&&Angles.yawDelta(yaw,s.crystalYawBefore)<0.05){
                flag(s,"crystal",1,"silent rotation return");
                s.crystalSnapMs=0;
            }
            evaluateAim(s,nowMs);
        }
        if(hasRot){s.prevYaw=yaw;s.prevPitch=pitch;s.prevRotMs=nowMs;}

        if(hasPos&&s.lastPos!=null&&!s.inGrace(nowMs)){
            double dtMs=s.lastPosNanos>0?(nowNanos-s.lastPosNanos)/1_000_000.0:50;
            Vec3 delta=pos.sub(s.lastPos);
            movement(s,pos,delta,dtMs,onGround,nowMs);
            simulation(s,delta,dtMs,onGround,nowMs);
            sprintState(s,delta,dtMs,nowMs);
            // Elytra gross-speed sanity (rockets legitimately reach ~60-80 b/s;
            // only flag far beyond that, repeatedly via the movement buffer).
            if(s.gliding&&dtMs>=30&&dtMs<=90&&delta.length()>4.6)
                flag(s,"movement",1,"elytra speed "+fmt(delta.length()*20)+" b/s");
            velocitySample(s,pos,nowMs);
            // InventoryMove: sustained, non-decaying movement while a container
            // screen is open. A decaying momentum slide after opening (legit
            // Ghast chest open at d=0.14) must not flag.
            if(s.inventoryOpen&&delta.horizontalLength()>0.08){
                if(delta.horizontalLength()>=s.prevInvDelta*0.9){
                    if(++s.invMoveStreak>=3)
                        flag(s,"inventory",0.5,"move while inventory open d="+fmt(delta.horizontalLength()));
                } else s.invMoveStreak=0;
                s.prevInvDelta=delta.horizontalLength();
            } else {s.invMoveStreak=0;s.prevInvDelta=0;}
        }
        if(hasPos){s.lastPos=pos;s.lastPosNanos=nowNanos;if(onGround)s.lastGroundPos=pos;}
        if(hasRot){s.lastYaw=yaw;s.lastPitch=pitch;}
        s.lastOnGround=onGround;s.lastFlyingMs=nowMs;s.lastFlyingNanos=nowNanos;
    }

    private boolean specialGround(PlayerState s){
        String below=s.blockBelow, feet=s.blockAtFeet;
        return below.contains("SLIME")||below.contains("HONEY")||below.contains("SOUL_SAND")
            ||below.contains("BED")||feet.contains("COBWEB")||feet.contains("POWDER_SNOW")
            ||feet.contains("BERRY")||feet.contains("LADDER")||feet.contains("VINE")
            ||feet.contains("SCAFFOLDING")||feet.contains("WATER")||feet.contains("LAVA")
            ||s.swimming;
    }
    /** Phase 2 simulation-offset movement. Alert-only, buffer-gated.
     *  Exempt: impulses (knockback/explosion/wind/mace), special blocks,
     *  elytra/vehicle/riptide/levitation/creative via exemptMovement. */
    private void simulation(PlayerState s,Vec3 delta,double dtMs,boolean onGround,long nowMs){
        Vec3 prev=s.prevDelta; boolean prevGround=s.prevSimOnGround;
        s.prevDelta=delta; s.prevSimOnGround=onGround;
        if(dtMs<35||dtMs>75){s.prevDelta=null;return;} // well-timed position packets only; a multi-tick delta is not physics
        if(prev==null)return;
        if(s.exemptMovement()||specialGround(s))return;
        boolean recentImpulse=nowMs-s.lastExplosionMs<1500||nowMs-s.lastWindMs<1500
            ||(s.velocitySentMs>0&&nowMs-s.velocitySentMs<1200);
        if(recentImpulse)return;
        MovementSim.Result r=MovementSim.evaluate(new MovementSim.Input(
            // sprint-state lag: was sprinting last tick (legit 5.46 b/s vs walk cap)
            prev,delta,prevGround,onGround,s.sprinting==1||s.snapshotSprinting||prev.horizontalLength()>0.24,s.sneaking||s.snapshotSneaking,
            s.usingItem||s.blocking,s.speedEffect?s.speedAmplifier:-1,s.jumpBoostAmplifier,
            s.blockBelow.contains("ICE"),s.slowFalling,plugin.config().simMargin));
        if(r.weight()>0)flag(s,"simulation",Math.min(1,r.weight()),r.detail()+" dt="+fmt(dtMs)+"ms");
        // Ground claimed with no support under the AABB, sustained.
        if(onGround&&!s.supportBelow&&Math.abs(delta.y())<0.05){
            if(++s.supportStreak>=15){
                flag(s,"simulation",1,"ground claimed with no support x"+s.supportStreak);
                s.supportStreak=0;
            }
        } else s.supportStreak=0;
    }
    private void movement(PlayerState s,Vec3 pos,Vec3 delta,double dtMs,boolean onGround,long nowMs){
        if(s.exemptMovement())return;
        Ac130Config cfg=plugin.config();
        double horiz=delta.horizontalLength();
        String below=s.blockBelow, feet=s.blockAtFeet;
        boolean slippery=below.contains("ICE");
        boolean specialGround=below.contains("SLIME")||below.contains("HONEY")||below.contains("SOUL_SAND")
            ||feet.contains("COBWEB")||feet.contains("POWDER_SNOW")||feet.contains("BERRY")
            ||feet.contains("LADDER")||feet.contains("VINE")||feet.contains("SCAFFOLDING")
            ||feet.contains("WATER")||feet.contains("LAVA")||s.swimming;
        boolean recentImpulse=nowMs-s.lastExplosionMs<1500||nowMs-s.lastWindMs<1500
            ||(s.velocitySentMs>0&&nowMs-s.velocitySentMs<1200);

        // --- horizontal speed (only on well-timed packets; timer covers rate) ---
        if(dtMs>=30&&dtMs<=90&&!specialGround&&!recentImpulse){
            double cap; // blocks/tick: walk .216 sprint .281 sprint-jump .356 sneak .065
            if(onGround)cap=s.sprinting==1?0.281:0.216;
            else cap=s.sprinting==1?0.356:0.30;
            if(s.usingItem||s.blocking)cap=Math.min(cap,0.10); // item-use slowdown (NoSlow)
            if(s.speedEffect)cap*=1.0+0.20*(s.speedAmplifier+1);
            if(slippery)cap*=1.7;
            cap*=cfg.movementSpeedMargin;
            if(horiz>cap){
                flag(s,"movement",Math.min(2,(horiz-cap)*4),
                    "speed "+fmt(horiz*20)+" b/s cap "+fmt(cap*20));
                maybeSetback(s,nowMs,horiz>cap*1.8);
            }
        }
        // --- step ---
        if(onGround&&s.lastOnGround&&delta.y()>0.62&&delta.y()<2.5&&!recentImpulse)
            flag(s,"movement",1,"step "+fmt(delta.y()));
        // --- air / fly / nofall ---
        double vy=delta.y();
        if(!onGround){
            s.airTicks++;
            // Criticals mini-hop: leaving ground with a tiny upward step
            // (legit jump vy ~0.42) right before attacking, repeatedly.
            if(s.airTicks<=2&&vy>0.005&&vy<0.18&&s.lastOnGround)s.lastMiniHopMs=nowMs;
            if(vy<-0.7)s.fallTicks++; else s.fallTicks=0;
            boolean canHover=s.slowFalling||s.levitation||specialGround||recentImpulse||s.gliding;
            if(s.airTicks>14&&vy>-0.04&&!canHover){
                if(++s.hoverTicks>=10){flag(s,"movement",1,"hover airTicks="+s.airTicks+" vy="+fmt(vy));s.hoverTicks=0;}
            } else s.hoverTicks=0;
            if(s.airTicks>6&&vy>0.32&&!canHover&&nowMs-s.lastWindMs>2000)
                flag(s,"movement",1,"airborne rise vy="+fmt(vy));
        } else {
            if(s.fallTicks>=6&&vy<-0.30) // claims ground while still plummeting
                flag(s,"movement",1,"ground spoof vy="+fmt(vy));
            // No-fall: long fast fall, then ground claimed with almost no
            // downward step and nothing solid below in the snapshot.
            boolean airBelow=s.blockBelow.contains("AIR")&&feet.contains("AIR");
            if(s.fallTicks>=7&&vy>-0.05&&airBelow&&!specialGround&&!recentImpulse){
                if(++s.nofallStreak>=2){flag(s,"movement",1,"no-fall fallTicks="+s.fallTicks+" vy="+fmt(vy));s.nofallStreak=0;}
            } else if(s.fallTicks<7)s.nofallStreak=0;
            s.airTicks=0;s.fallTicks=0;s.hoverTicks=0;
        }
        s.lastVy=vy;
    }

    /** Sprint-state impossibilities, sustained over several packets so a
     *  single desynced state packet cannot flag: sprinting while sneaking,
     *  while using an item at full speed, or sprint-speed backwards. */
    private void sprintState(PlayerState s,Vec3 delta,double dtMs,long nowMs){
        if(s.exemptMovement()||s.swimming||(s.sprinting!=1&&!s.snapshotSprinting)||dtMs<30||dtMs>90){s.sprintStreak=0;return;}
        double horiz=delta.horizontalLength();
        String why=null;
        if((s.sneaking||s.snapshotSneaking)&&horiz>0.14)why="sprint while sneaking";
        else if((s.usingItem||s.blocking)&&horiz>0.18)why="sprint while using item speed "+fmt(horiz*20)+" b/s";
        else if(horiz>0.20){
            double moveYaw=Math.toDegrees(Math.atan2(-delta.x(),delta.z()));
            if(Angles.yawDelta(moveYaw,s.lastYaw)>135)why="sprint backwards speed "+fmt(horiz*20)+" b/s";
        }
        if(why==null){s.sprintStreak=Math.max(0,s.sprintStreak-1);return;}
        if(++s.sprintStreak>=6){flag(s,"sprint",1,why);s.sprintStreak=0;}
    }
    private void maybeSetback(PlayerState s,long nowMs,boolean gross){
        if(!gross||!plugin.config().movementSetback||s.lastGroundPos==null)return;
        if(nowMs-s.lastSetbackMs<1000)return;
        s.lastSetbackMs=nowMs;
        Vec3 to=s.lastGroundPos;
        s.graceUntilMs=nowMs+plugin.config().teleportGraceMs;
        Bukkit.getScheduler().runTask(plugin,()->{
            Player p=Bukkit.getPlayer(s.uuid);
            if(p!=null)p.teleport(new Location(p.getWorld(),to.x(),to.y(),to.z(),(float)s.lastYaw,(float)s.lastPitch));
        });
    }

    private void evaluateAim(PlayerState s,long nowMs){
        if(!statisticalOk()||nowMs-s.lastAimFlagMs<10000||nowMs-s.lastAimEvalMs<2000)return;
        List<Double> deltas;
        synchronized(s.pitchDeltas){if(s.pitchDeltas.size()<45)return;deltas=new ArrayList<>(s.pitchDeltas);}
        s.lastAimEvalMs=nowMs;
        // Search every legal sensitivity grid (see GcdMath.bestGridFit):
        // legit deltas fit one grid, synthetic rotations fit none.
        double[] fit=GcdMath.bestGridFit(deltas);
        double onGrid=fit[0],sens=fit[1];
        if(onGrid>=0&&onGrid<0.55){
            s.lastAimFlagMs=nowMs;
            flag(s,"aim",1.5,"off-grid rotations onGrid="+fmt(onGrid)+" sens~"+fmt(sens));
            synchronized(s.pitchDeltas){s.pitchDeltas.clear();}
        }
    }

    // ---------------- combat ----------------
    /** Returns true when the attack packet should be cancelled (mitigation). */
    public boolean onAttack(PlayerState s,int targetId,long nowMs){
        Ac130Config cfg=plugin.config();
        if(s.inventoryOpen)flag(s,"badpackets",1,"attack while inventory open");
        synchronized(s.pendingAttacks){s.pendingAttacks.addLast(nowMs);while(s.pendingAttacks.size()>12)s.pendingAttacks.pollFirst();}
        if(s.lastTotemPopMs>0&&s.totemRefillMs<0&&nowMs-s.lastTotemPopMs<2000)s.totemWindowAttacks++;
        // Criticals: attack immediately after a mini-hop, repeatedly.
        if(s.lastMiniHopMs>0&&nowMs-s.lastMiniHopMs<350){
            if(nowMs-s.lastCritHopMs>10000)s.critHopStreak=0;
            s.lastCritHopMs=nowMs;s.lastMiniHopMs=0;
            if(++s.critHopStreak>=3){flag(s,"criticals",1,"mini-hop crit pattern x"+s.critHopStreak);s.critHopStreak=0;}
        }
        if(plugin.isCrystal(targetId)){
            crystalBreak(s,nowMs);
            return false; // crystals excluded from aura/reach: legit crystal play
        }
        PlayerState victim=plugin.stateByEntityId(targetId);
        if(victim==null){
            if(!plugin.knownEntity(targetId))flag(s,"badpackets",0.5,"attack unknown entity "+targetId);
            return false;
        }
        if(s.lastPos==null||victim.snapshotPos==null)return false;
        // multi-target switching
        synchronized(s.recentTargets){
            s.recentTargets.addLast(targetId);
            while(s.recentTargets.size()>6)s.recentTargets.pollFirst();
        }
        if(s.lastAttackTarget!=-1&&s.lastAttackTarget!=targetId&&nowMs-s.lastAttackMs<90)
            flag(s,"killaura",0.7,"target switch "+(nowMs-s.lastAttackMs)+"ms");
        s.lastAttackTarget=targetId;s.lastAttackMs=nowMs;

        Vec3 eye=s.lastPos.add(new Vec3(0,s.eyeHeight,0));
        int ping=(int)Math.min(Math.max(s.measuredRttMs>=0?s.measuredRttMs:s.pingMs,0),cfg.maxCompensatedPingMs);
        Vec3 vpos=victim.positionAt(nowMs-ping);
        if(vpos==null)return false;
        Aabb box=Aabb.playerAt(vpos,victim.bodyHeight).expand(0.05);
        double dist=box.distanceTo(eye);
        double tol=cfg.reachTolerance+ping/1000.0*0.35;
        if(dist>cfg.reachMax+tol)
            flag(s,"reach",Math.min(2,dist-cfg.reachMax),
                "reach "+fmt(dist)+" tol "+fmt(tol)+" ping "+ping);
        // angle / snap-before-hit
        double angle=Angles.angleTo(eye,s.lastYaw,s.lastPitch,box.center());
        if(angle>cfg.killauraAngleDeg)
            flag(s,"killaura",1,"angle "+fmt(angle)+"deg");
        else if(nowMs-s.snapMs<110&&s.snapDelta>55&&angle<28)
            flag(s,"killaura",0.7,"snap "+fmt(s.snapDelta)+"deg before hit");
        // occlusion on main thread (needs world raytrace)
        if(dist<=cfg.reachMax+0.8){
            Vec3 look=Vec3.look(s.lastYaw,s.lastPitch);
            double entry=box.rayEntry(eye,look);
            double maxDist=(entry>0?entry:dist)-0.12;
            if(maxDist>0.3){
                UUID uuid=s.uuid;
                Bukkit.getScheduler().runTask(plugin,()->{
                    Player p=Bukkit.getPlayer(uuid);
                    if(p==null)return;
                    RayTraceResult r=p.getWorld().rayTraceBlocks(
                        new Location(p.getWorld(),eye.x(),eye.y(),eye.z()),
                        new Vector(look.x(),look.y(),look.z()),maxDist,
                        FluidCollisionMode.NEVER,true);
                    if(r!=null&&r.getHitBlock()!=null)
                        flag(s,"occlusion",1,"hit through "+r.getHitBlock().getType());
                });
            }
        }
        // Mitigation while uncertain (Intave-style): high combat VL + implausible
        // geometry -> cancel the hit instead of waiting for a punish threshold.
        if(cfg.mitigateEnabled&&dist>cfg.reachMax+tol
            &&(s.violations.vl("reach")>=cfg.mitigateVl||s.violations.vl("occlusion")>=cfg.mitigateVl))
            return true;
        return false;
    }

    public void onSwing(PlayerState s,long nowMs){
        long interval=nowMs-s.lastSwingMs;
        if(s.lastSwingMs>0&&interval<8)return; // ANIMATION+PUNCH duplicate for one swing
        if(s.lastSwingMs>0&&interval<14)
            flag(s,"badpackets",0.5,"swing interval "+interval+"ms");
        s.lastSwingMs=nowMs;
        synchronized(s.pendingAttacks){s.pendingAttacks.removeIf(t->nowMs-t<300);}
        if(s.lastTotemPopMs>0&&s.totemRefillMs<0&&nowMs-s.lastTotemPopMs<2000)s.totemWindowSwings++;
        s.leftClicks.click(nowMs);
        evaluateClicker(s,s.leftClicks,"left",nowMs);
    }
    public void onUseItem(PlayerState s,long nowMs){
        s.lastUseMs=nowMs;
        s.rightClicks.click(nowMs);
        evaluateClicker(s,s.rightClicks,"right",nowMs);
        // anchor cycle: place anchor -> charge/use implausibly fast, repeatedly
        if(nowMs-s.lastAnchorMs>0&&nowMs-s.lastAnchorMs<30&&"GLOWSTONE".equals(s.heldItem))
            flag(s,"crystal",0.5,"anchor charge "+(nowMs-s.lastAnchorMs)+"ms after place");
    }
    private void evaluateClicker(PlayerState s,ClickStats stats,String side,long nowMs){
        Ac130Config cfg=plugin.config();
        if(!statisticalOk()||nowMs-s.lastClickerFlagMs<5000)return;
        if(stats.samples()<cfg.clickerMinSamples||stats.cps()<cfg.clickerMinCps)return;
        double cv=stats.cv(), kurt=stats.excessKurtosis();
        if(cv<cfg.clickerMaxCv||(kurt<cfg.clickerMaxKurtosis&&cv<0.22)){ // bounded-band kurtosis only counts with low variance; legit fast clicking cv=0.31 kurt=-0.68 (Ghast)
            s.lastClickerFlagMs=nowMs;
            flag(s,"autoclicker",1.5,side+" cps="+fmt(stats.cps())+" cv="+fmt(cv)+" kurt="+fmt(kurt));
        }
    }

    // ---------------- placement / scaffold / crystal ----------------
    public void onPlace(PlayerState s,int bx,int by,int bz,int faceModX,int faceModY,int faceModZ,long nowMs){
        Ac130Config cfg=plugin.config();
        s.lastPlaceMs=nowMs;
        if(s.lastTotemPopMs>0&&s.totemRefillMs<0&&nowMs-s.lastTotemPopMs<2000)s.totemWindowPlaces++;
        // Fast-place: sustained block placement beyond human click rates.
        // (Crystal placement is an entity, not a block place, so legit
        // crystal CPS does not trip this.)
        s.placeRate.add(nowMs,bx+","+by+","+bz,1000);
        int placeRate=s.placeRate.count(nowMs,1000);
        if(placeRate>cfg.placeRatePerSec&&nowMs-s.lastBlockFlagMs>1000){
            s.lastBlockFlagMs=nowMs;
            flag(s,"block",0.7,"fast-place "+placeRate+" blocks/s");
        }
        s.rightClicks.click(nowMs);
        if(s.lastPos==null)return;
        Vec3 eye=s.lastPos.add(new Vec3(0,s.eyeHeight,0));
        Vec3 clicked=new Vec3(bx+0.5,by+0.5,bz+0.5);
        Vec3 placed=new Vec3(bx+faceModX+0.5,by+faceModY+0.5,bz+faceModZ+0.5);
        if(eye.distanceTo(clicked)>5.4)
            flag(s,"scaffold",1,"place reach "+fmt(eye.distanceTo(clicked)));
        double angle=Angles.angleTo(eye,s.lastYaw,s.lastPitch,placed);
        if(angle>cfg.scaffoldAngleDeg)
            flag(s,"scaffold",0.7,"place angle "+fmt(angle)+"deg");
        // bridging under feet at sprint with identical pitch, repeatedly
        boolean belowFeet=placed.y()<s.lastPos.y()-0.4;
        if(belowFeet&&s.sprinting==1&&Math.abs(s.lastPitch-s.lastPlacePitch)<0.001){
            if(++s.placeBelowStreak>=8){flag(s,"scaffold",1,"sprint bridge exact pitch x"+s.placeBelowStreak);s.placeBelowStreak=0;}
        } else if(!belowFeet)s.placeBelowStreak=0;
        s.lastPlacePitch=s.lastPitch;
        if("END_CRYSTAL".equals(s.heldItem)){
            s.lastCrystalPlaceMs=nowMs;
            if(s.snapDelta>25&&nowMs-s.snapMs<110){s.crystalYawBefore=s.yawBeforeSnap;s.crystalSnapMs=nowMs;}
        }
        if("RESPAWN_ANCHOR".equals(s.heldItem))s.lastAnchorMs=nowMs;
    }
    private void crystalBreak(PlayerState s,long nowMs){
        long sincePlace=nowMs-s.lastCrystalPlaceMs;
        if(s.lastCrystalPlaceMs>0&&sincePlace<24){
            if(++s.crystalStreak>=5){flag(s,"crystal",1,"place+break <24ms x"+s.crystalStreak);s.crystalStreak=0;}
        } else if(sincePlace>80)s.crystalStreak=0;
        if(s.snapDelta>25&&nowMs-s.snapMs<110){s.crystalYawBefore=s.yawBeforeSnap;s.crystalSnapMs=nowMs;}
        s.lastCrystalBreakMs=nowMs;
    }

    // ---------------- inventory / totem / block ----------------
    public void onClickWindow(PlayerState s,int slot,int windowId,boolean quickMove,long nowMs){
        if(slot<-999||slot>200)flag(s,"badpackets",1,"invalid slot "+slot);
        if(s.lastTotemPopMs>0&&s.totemRefillMs<0&&nowMs-s.lastTotemPopMs<2000)s.totemWindowClicks++;
        // Fast-click streak: repeated sub-25ms window clicks.
        if(s.lastClickWindowMs>0&&nowMs-s.lastClickWindowMs<25){
            if(++s.fastClickStreak>=6){flag(s,"inventory",0.7,"window click interval <25ms x"+s.fastClickStreak);s.fastClickStreak=0;}
        } else s.fastClickStreak=0;
        synchronized(s.windowClickTimes){
            s.windowClickTimes.addLast(nowMs);
            while(!s.windowClickTimes.isEmpty()&&nowMs-s.windowClickTimes.peekFirst()>1000)s.windowClickTimes.pollFirst();
            int rate=s.windowClickTimes.size();
            if(rate>14)flag(s,"inventory",0.5,"window clicks "+rate+"/s");
            else if(s.containerOpen&&rate>9)flag(s,"inventory",0.5,"container clicks "+rate+"/s");
        }
        // Chest-stealer: many distinct container slots / shift-clicks per
        // second. Only real containers count — custom GUI menus (Riptide)
        // are not containers in the snapshot, so menu clicks cannot flag.
        if(s.containerOpen&&slot>=0){
            s.clickSlotRate.add(nowMs,"slot"+slot,1000);
            int distinct=s.clickSlotRate.distinct(nowMs,1000);
            if(distinct>=plugin.config().chestStealSlotsPerSec&&nowMs-s.lastBlockFlagMs>1000){
                s.lastBlockFlagMs=nowMs;
                flag(s,"inventory",0.7,"chest-stealer "+distinct+" distinct slots/s");
            }
            if(quickMove){
                s.quickMoveRate.add(nowMs,"slot"+slot,1000);
                int qm=s.quickMoveRate.count(nowMs,1000);
                if(qm>=8&&nowMs-s.lastBlockFlagMs>1000){
                    s.lastBlockFlagMs=nowMs;
                    flag(s,"inventory",0.7,"chest-stealer "+qm+" shift-clicks/s");
                }
            }
        }
        s.lastClickWindowMs=nowMs;
    }
    public void onCloseWindow(PlayerState s,long nowMs){s.lastCloseWindowMs=nowMs;}
    public void onSwapOffhand(PlayerState s,long nowMs){
        s.lastSwapMs=nowMs;
        if(s.lastTotemPopMs>0&&s.totemRefillMs<0&&nowMs-s.lastTotemPopMs<2000)s.totemWindowSwaps++;
    }
    /** Digging packets: nuker/fast-break reach and rate. Creative exempt. */
    public void onDigging(PlayerState s,String action,int bx,int by,int bz,long nowMs){
        if(s.creative||s.spectator)return;
        String pos=bx+","+by+","+bz;
        if("START_DIGGING".equals(action)){
            s.lastDigStartMs=nowMs;s.lastDigPos=pos;
            if(s.inventoryOpen)flag(s,"block",0.5,"dig while inventory open");
            if(s.lastPos!=null){
                Vec3 eye=s.lastPos.add(new Vec3(0,s.eyeHeight,0));
                double dist=eye.distanceTo(new Vec3(bx+0.5,by+0.5,bz+0.5));
                if(dist>6.5)flag(s,"block",0.7,"dig reach "+fmt(dist));
            }
        } else if("FINISHED_DIGGING".equals(action)){
            s.breakRate.add(nowMs,pos,1000);
            int rate=s.breakRate.count(nowMs,1000);
            int distinct=s.breakRate.distinct(nowMs,1000);
            if((rate>plugin.config().breakRatePerSec||distinct>=6)&&nowMs-s.lastBlockFlagMs>1000){
                s.lastBlockFlagMs=nowMs;
                flag(s,"block",0.7,"fast-break/nuker "+rate+" breaks/s, "+distinct+" distinct blocks/s");
            }
        }
    }
    /** Vehicle-move packets from a player who is not in a vehicle, or gross
     *  vehicle teleport steps (boat-on-ice is fast but far below this). */
    public void onVehicleMove(PlayerState s,Vec3 pos,long nowMs){
        if(!s.inVehicle){
            if(++s.vehicleMoveStreak>=5){flag(s,"badpackets",1,"vehicle-move while not in vehicle x"+s.vehicleMoveStreak);s.vehicleMoveStreak=0;}
            return;
        }
        s.vehicleMoveStreak=0;
        if(s.lastPos!=null&&!s.inGrace(nowMs)&&pos.distanceTo(s.lastPos)>8.0)
            flag(s,"movement",1,"vehicle step "+fmt(pos.distanceTo(s.lastPos))+" blocks");
    }
    /** Called from Bukkit on totem pop: reset the refill-context window. */
    public void onTotemPop(PlayerState s,long nowMs){
        s.lastTotemPopMs=nowMs;s.totemRefillMs=-1;
        s.totemWindowClicks=0;s.totemWindowSwaps=0;s.totemWindowAttacks=0;
        s.totemWindowSwings=0;s.totemWindowPlaces=0;
        s.totemWindowDistance=0;s.totemWindowYawDelta=0;s.totemWindowSprinted=false;
    }
    /** Called from Bukkit when a totem refill is observed after a pop.
     *  Dedicated totem check: reaction statistics plus how the refill was
     *  done. Alert-only; fast refill is a legit crystal skill. */
    public void onTotemRefill(PlayerState s,long reactionMs){
        List<Long> reactions;
        synchronized(s.totemRefillReactions){
            s.totemRefillReactions.addLast(reactionMs);
            while(s.totemRefillReactions.size()>12)s.totemRefillReactions.pollFirst();
            reactions=new ArrayList<>(s.totemRefillReactions);
        }
        TotemStats.Assessment a=TotemStats.assess(reactions);
        if(a.weight()>0)flag(s,"totem",a.weight(),"auto-totem "+a.reason());
        // Refill with no observed method: a legit refill needs an offhand
        // swap packet or inventory clicks. Neither + very fast = suspicious.
        boolean methodSeen=s.totemWindowSwaps>0||s.totemWindowClicks>0;
        if(!methodSeen&&reactionMs<plugin.config().totemUnknownMethodMaxMs)
            flag(s,"totem",1,"refill "+reactionMs+"ms with no swap/click packets");
        // Fighting through an inventory refill: attacks plus window clicks
        // inside a sub-400ms refill window is not a human hand.
        if(reactionMs<400&&s.totemWindowClicks>0&&s.totemWindowAttacks>0)
            flag(s,"totem",1,"attacked during "+reactionMs+"ms inventory refill (clicks="+s.totemWindowClicks+" attacks="+s.totemWindowAttacks+")");
        if(reactionMs<300&&s.totemWindowClicks>=2&&s.totemWindowDistance>1.2)
            flag(s,"totem",0.7,"inventory refill "+reactionMs+"ms while moving "+fmt(s.totemWindowDistance)+" blocks");
    }

    // ---------------- velocity ----------------
    public void onVelocitySent(PlayerState s,Vec3 velocity,long nowMs){
        s.expectedVelocity=velocity;s.velocitySentMs=nowMs;s.velocityAckMs=0;
        s.velocityStartPos=s.lastPos;s.velocitySamples=0;s.velocityTaken=0;
    }
    private void velocitySample(PlayerState s,Vec3 pos,long nowMs){
        Vec3 exp=s.expectedVelocity;
        if(exp==null||s.velocityStartPos==null||s.lastPos==null)return;
        long startAt=s.velocityAckMs>0?s.velocityAckMs:s.velocitySentMs+Math.min(s.pingMs,300);
        if(nowMs<startAt)return;
        if(nowMs-s.velocitySentMs>1500){s.expectedVelocity=null;return;}
        Vec3 horiz=new Vec3(exp.x(),0,exp.z());
        double mag=horiz.length();
        if(mag<0.22){s.expectedVelocity=null;return;}
        Vec3 step=pos.sub(s.lastPos);
        s.velocityTaken+=step.dot(horiz.normalized());
        if(++s.velocitySamples>=6){
            double expectedTotal=mag*2.2; // ground-friction decayed displacement over 6 samples; weight 0.5: legit W-holding/collision took 2-12% repeatedly (Ghast combat), sustained anti-KB still crosses buffer 6
            double ratio=s.velocityTaken/expectedTotal;
            boolean exempt=s.blocking||s.inVehicle||s.gliding||nowMs-s.lastWindMs<2000
                ||s.blockAtFeet.contains("COBWEB")||s.blockBelow.contains("SLIME");
            if(!exempt&&ratio<plugin.config().velocityMinRatio)
                flag(s,"velocity",0.5,"took "+fmt(ratio*100)+"% of KB "+fmt(mag));
            s.expectedVelocity=null;
        }
    }
    static String fmt(double v){return String.format(Locale.ROOT,"%.2f",v);}
}
