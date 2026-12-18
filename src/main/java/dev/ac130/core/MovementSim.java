package dev.ac130.core;
import java.util.Locale;
/**
 * Simulation-offset movement prediction, clean-room from vanilla physics
 * constants (gravity 0.08/tick, vertical drag 0.98, jump velocity 0.42,
 * ground friction factor ~0.546 on normal blocks, air drag 0.91, sprint
 * 0.281 blocks/tick, sprint-jump boost 0.2). No third-party code.
 *
 * We do not know the player's input keys, so instead of one predicted
 * position we predict the envelope of physically reachable next deltas:
 *  - vertical delta is almost fully determined by the previous one;
 *  - horizontal delta must lie within input-acceleration radius of the
 *    friction-decayed previous horizontal delta, and under the state
 *    speed cap unless decaying from a higher (knockback) velocity.
 * Anything outside the envelope is not reachable by vanilla physics
 * without an impulse (knockback/explosion/wind), which the caller exempts.
 * Alert-only and buffer-gated: this is a prototype engine, calibration on
 * real players decides the final tolerances.
 */
public final class MovementSim {
    public record Input(Vec3 prevDelta,Vec3 delta,boolean prevOnGround,boolean onGround,
                        boolean sprinting,boolean sneaking,boolean usingItem,
                        int speedAmplifier,int jumpBoostAmplifier,
                        boolean slippery,boolean slowFalling,double margin){}
    public record Result(double weight,String detail){}
    private static final Result OK=new Result(0,"");
    private MovementSim(){}

    public static Result evaluate(Input in){
        Vec3 prev=in.prevDelta(), d=in.delta();
        double speedMul=in.speedAmplifier()>=0?1.0+0.20*(in.speedAmplifier()+1):1.0;

        // ---- vertical ----
        if(!in.prevOnGround()&&!in.onGround()){
            double gravity=in.slowFalling()?0.01:0.08;
            double expectedVy=(prev.y()-gravity)*0.98;
            // Rising faster / falling slower than gravity allows = fly/hover.
            if(d.y()>expectedVy+0.06)
                return new Result(1,"sim vertical vy="+fmt(d.y())+" expected "+fmt(expectedVy));
            // Falling far faster than gravity allows = phase/speed down.
            if(d.y()<expectedVy-0.75) // generous: head-bumps truncate vy legitimately
                return new Result(0.7,"sim vertical vy="+fmt(d.y())+" expected "+fmt(expectedVy));
        } else if(in.prevOnGround()&&!in.onGround()){
            double jumpVel=0.42+(in.jumpBoostAmplifier()>=0?0.1*(in.jumpBoostAmplifier()+1):0);
            if(d.y()>jumpVel+0.08)
                return new Result(1,"sim jump vy="+fmt(d.y())+" max "+fmt(jumpVel));
        }

        // ---- horizontal envelope ----
        double horiz=d.horizontalLength();
        double prevHoriz=prev.horizontalLength();
        double cap;
        if(in.sneaking())cap=0.075;
        else if(in.onGround())cap=in.sprinting()?0.281:0.216;
        else cap=in.sprinting()?0.40:0.30; // sprint-jump boost tick peaks ~0.44 delta (legit Ghast 8.79 b/s)
        if(in.usingItem())cap=Math.min(cap,0.12);
        cap*=speedMul;
        if(in.slippery()&&in.onGround())cap*=1.45;
        double decay=in.onGround()?(in.slippery()?0.89:0.75):0.92;
        double allowed=Math.max(cap*in.margin(),prevHoriz*decay+0.02);
        if(horiz>allowed+0.03)
            return new Result(Math.min(2,(horiz-allowed)*6),
                "sim speed "+fmt(horiz*20)+" b/s allowed "+fmt(allowed*20));

        // ---- horizontal acceleration radius ----
        double frictionDecay=in.onGround()?(in.slippery()?0.89:0.546):0.91;
        double radius;
        if(in.prevOnGround()&&!in.onGround())radius=0.30; // sprint-jump boost 0.2 + air accel
        else if(in.onGround())radius=in.sneaking()?0.06:in.sprinting()?0.17:0.14;
        else radius=0.055; // air control is weak; instant air turns are impossible
        if(in.slippery()&&in.onGround())radius=Math.min(radius,0.07);
        radius*=speedMul;
        double dvx=d.x()-prev.x()*frictionDecay;
        double dvz=d.z()-prev.z()*frictionDecay;
        double dv=Math.sqrt(dvx*dvx+dvz*dvz);
        // Deceleration is always legal (walls, collisions, releasing keys):
        // only flag acceleration/turning that keeps or gains speed.
        if(dv>radius+0.04&&horiz>prevHoriz*frictionDecay-0.02)
            return new Result(1,"sim accel dv="+fmt(dv)+" max "+fmt(radius)
                +(in.onGround()?" ground":" air"));
        return OK;
    }
    private static String fmt(double v){return String.format(Locale.ROOT,"%.3f",v);}
}
