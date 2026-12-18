package dev.ac130.core;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.util.*;
class CoreTest {
    @Test void reachGeometry(){
        Aabb box=Aabb.playerAt(new Vec3(3,0,0),1.8);
        Vec3 eye=new Vec3(0,1.62,0);
        assertEquals(2.7,box.distanceTo(eye),0.001); // 3 - 0.3 half width
        assertTrue(box.rayEntry(eye,Vec3.look(-90,0))>2.6); // looking +x
        assertEquals(-1,box.rayEntry(eye,Vec3.look(90,0))); // looking -x
    }
    @Test void angleMath(){
        Vec3 eye=new Vec3(0,1.62,0);
        assertEquals(0,Angles.angleTo(eye,-90,0,new Vec3(5,1.62,0)),0.01);
        assertEquals(90,Angles.angleTo(eye,0,0,new Vec3(5,1.62,0)),0.01);
        assertEquals(20,Angles.yawDelta(170,-170),0.001);
    }
    @Test void timerLegitVsFast(){
        TimerBalance legit=new TimerBalance(120);
        long t=0; double excess=0;
        for(int i=0;i<400;i++){excess+=legit.onPacket(t);t+=50_000_000L;}
        assertEquals(0,excess,0.001);
        TimerBalance fast=new TimerBalance(120); // 1.25x timer: packet every 40ms
        t=0; excess=0;
        for(int i=0;i<400;i++){excess+=fast.onPacket(t);t+=40_000_000L;}
        assertTrue(excess>500,"1.25x timer must accumulate excess, got "+excess);
        // lag burst: 10 packets flushed at once after silence must not flag hard
        TimerBalance burst=new TimerBalance(120);
        burst.onPacket(0);
        double e=0; for(int i=0;i<10;i++)e+=burst.onPacket(600_000_000L);
        assertTrue(e<=50,"single burst excess bounded, got "+e);
    }
    @Test void violationBufferDecay(){
        ViolationTracker vt=new ViolationTracker();
        assertFalse(vt.flag("reach",1,3,1000));
        assertFalse(vt.flag("reach",1,3,1100));
        assertTrue(vt.flag("reach",1,3,1200)); // buffer crosses -> VL 1
        assertEquals(1,vt.vl("reach"));
        vt.decayAll(1200+60_000,check->0.2,0.5); // 60s: buffer gone, VL -0.5
        assertEquals(0,vt.get("reach").buffer,0.001);
        assertEquals(0.5,vt.vl("reach"),0.01);
    }
    @Test void clickerStats(){
        ClickStats human=new ClickStats(80);
        Random r=new Random(42); long t=0;
        for(int i=0;i<120;i++){t+=60+r.nextInt(90)+(r.nextInt(10)==0?180:0);human.click(t);}
        ClickStats bot=new ClickStats(80); t=0;
        for(int i=0;i<120;i++){t+=83+r.nextInt(5)-2;bot.click(t);} // ~12cps uniform band
        assertTrue(bot.cv()<human.cv(),"bot cv "+bot.cv()+" human "+human.cv());
        assertTrue(bot.cv()<0.12);
        assertTrue(bot.excessKurtosis()<0);
    }
    @Test void totemStats(){
        // human crystal player: fast but variable, sometimes slow
        assertEquals(0,TotemStats.assess(List.of(180L,240L,150L,320L,210L)).weight());
        assertEquals(0,TotemStats.assess(List.of(90L)).weight()); // one fast refill proves nothing
        assertEquals(0,TotemStats.assess(List.of(120L,400L,110L)).weight());
        // auto-totem: consistently sub-140
        assertTrue(TotemStats.assess(List.of(120L,110L,130L)).weight()>0);
        // repeated sub-70 is stronger
        assertTrue(TotemStats.assess(List.of(50L,120L,60L)).weight()>=1.5);
        // consistent ~180ms metronome over 5 pops
        assertTrue(TotemStats.assess(List.of(175L,185L,180L,178L,182L)).weight()>0);
        // fast median but human variance over 5 pops: no flag
        assertEquals(0,TotemStats.assess(List.of(120L,260L,150L,300L,170L)).weight());
    }
    @Test void blinkTracker(){
        BlinkTracker legit=new BlinkTracker();
        long t=0; String detail=null;
        for(int i=0;i<200;i++){detail=legit.onPacket(t,0.28,400);t+=50;}
        assertNull(detail);
        // single lag spike: gap then burst once (tracker reports the cycle;
        // the check buffer is what keeps one cycle from alerting)
        BlinkTracker lag=new BlinkTracker(); t=0;
        for(int i=0;i<20;i++){lag.onPacket(t,0.28,400);t+=50;}
        t+=600; int cycles=0;
        for(int i=0;i<10;i++){if(lag.onPacket(t,0.28,400)!=null)cycles++;t+=5;}
        assertEquals(1,cycles);
        // blink pattern repeats: each gap+burst is a cycle
        BlinkTracker blink=new BlinkTracker(); t=0; cycles=0;
        for(int i=0;i<20;i++){blink.onPacket(t,0.28,400);t+=50;}
        for(int c=0;c<4;c++){
            t+=500;
            for(int i=0;i<8;i++){if(blink.onPacket(t,0.30,400)!=null)cycles++;t+=5;}
            for(int i=0;i<10;i++){blink.onPacket(t,0.28,400);t+=50;}
        }
        assertEquals(4,cycles);
        // gap while standing still with a short burst: no cycle
        BlinkTracker idle=new BlinkTracker(); t=0;
        for(int i=0;i<20;i++){idle.onPacket(t,0,400);t+=50;}
        t+=500; detail=null;
        for(int i=0;i<8;i++){String d=idle.onPacket(t,0,400);if(d!=null)detail=d;t+=5;}
        assertNull(detail);
    }
    @Test void rateWindow(){
        RateWindow w=new RateWindow();
        for(int i=0;i<10;i++)w.add(i*50L,"slot"+i,1000);
        assertEquals(10,w.count(450,1000));
        assertEquals(10,w.distinct(450,1000));
        w.add(500,"slot0",1000);
        assertEquals(11,w.count(500,1000));
        assertEquals(10,w.distinct(500,1000));
        assertEquals(0,w.count(5000,1000)); // window slides out
    }
    private MovementSim.Input sim(Vec3 prev,Vec3 d,boolean pg,boolean g,boolean sprint){
        return new MovementSim.Input(prev,d,pg,g,sprint,false,false,-1,-1,false,false,1.12);
    }
    @Test void movementSimLegit(){
        // sprint steady state on ground
        assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.281,0,0),new Vec3(0.281,0,0),true,true,true)).weight());
        // walk steady, sneak steady
        assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.216,0,0),new Vec3(0.216,0,0),true,true,false)).weight());
        // jump initiation + vanilla jump arc
        assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.281,0,0),new Vec3(0.32,0.42,0),true,false,true)).weight());
        double vy=0.42;
        for(int i=0;i<12;i++){
            double next=(vy-0.08)*0.98;
            assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.34,vy,0),new Vec3(0.34,next,0),false,false,true)).weight(),
                "jump arc vy "+vy+" -> "+next);
            vy=next;
        }
        // long fall approaching terminal velocity
        vy=-1.0;
        for(int i=0;i<30;i++){
            double next=(vy-0.08)*0.98;
            assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.1,vy,0),new Vec3(0.1,next,0),false,false,false)).weight());
            vy=next;
        }
        // head-bump: upward vy truncated by ceiling
        assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.2,0.33,0),new Vec3(0.2,0,0),false,false,true)).weight());
        // wall collision: sprint into wall, horizontal delta collapses
        assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.34,-0.2,0),new Vec3(0,-0.27,0),false,false,true)).weight());
        assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.281,0,0),new Vec3(0,0,0),true,true,true)).weight());
        // ground direction change over ticks (decelerate then accelerate)
        assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.281,0,0),new Vec3(0.15,0,0.1),true,true,true)).weight());
        // knockback decay in air (caller exempts the impulse tick itself)
        assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.8,0.3,0),new Vec3(0.72,0.21,0),false,false,true)).weight());
        // landing transition
        assertEquals(0,MovementSim.evaluate(sim(new Vec3(0.34,-0.5,0),new Vec3(0.281,0,0),false,true,true)).weight());
    }
    @Test void movementSimCheats(){
        // fly hover after falling
        assertTrue(MovementSim.evaluate(sim(new Vec3(0.1,-0.8,0),new Vec3(0.1,0,0),false,false,false)).weight()>0);
        // fly rising in mid-air
        assertTrue(MovementSim.evaluate(sim(new Vec3(0.1,-0.1,0),new Vec3(0.1,0.3,0),false,false,false)).weight()>0);
        // super jump
        assertTrue(MovementSim.evaluate(sim(new Vec3(0.2,0,0),new Vec3(0.2,0.8,0),true,false,true)).weight()>0);
        // ground speed hack
        assertTrue(MovementSim.evaluate(sim(new Vec3(0.45,0,0),new Vec3(0.45,0,0),true,true,true)).weight()>0);
        // instant air turn at full speed (90 degrees in one tick)
        assertTrue(MovementSim.evaluate(sim(new Vec3(0.34,-0.2,0),new Vec3(0,-0.27,0.34),false,false,true)).weight()>0);
        // instant ground reverse at full sprint
        assertTrue(MovementSim.evaluate(sim(new Vec3(0.281,0,0),new Vec3(-0.281,0,0),true,true,true)).weight()>0);
        // air acceleration from nothing
        assertTrue(MovementSim.evaluate(sim(new Vec3(0,-0.5,0),new Vec3(0.3,-0.57,0),false,false,true)).weight()>0);
    }
    @Test void gcdRecovery(){
        // sensitivity 0.5 -> q=(0.5*0.6+0.2)^3*1.2 = 0.15 deg/count
        double q=Math.pow(0.5*0.6+0.2,3)*1.2;
        List<Double> deltas=new ArrayList<>();
        Random r=new Random(7);
        for(int i=0;i<50;i++)deltas.add(q*(1+r.nextInt(8)));
        double est=GcdMath.estimateQuantum(deltas);
        assertTrue(est>0);
        assertEquals(0.5,GcdMath.sensitivityFromQuantum(est),0.08);
        assertTrue(GcdMath.onGridFraction(deltas,est)>0.9);
        // synthetic off-grid deltas: no legal sensitivity grid fits them,
        // while the legit set above fits its grid ~perfectly. This is the
        // property the aim check flags on (bestGridFit onGrid < 0.55).
        List<Double> synth=new ArrayList<>();
        for(int i=0;i<50;i++)synth.add(0.11+r.nextDouble()*1.7);
        assertTrue(GcdMath.bestGridFit(deltas)[0]>0.9);
        assertTrue(GcdMath.bestGridFit(synth)[0]<0.55);
        // legit at another sensitivity also fits
        double q3=Math.pow(0.23*0.6+0.2,3)*1.2;
        List<Double> legit2=new ArrayList<>();
        for(int i=0;i<50;i++)legit2.add(q3*(1+r.nextInt(12)));
        assertTrue(GcdMath.bestGridFit(legit2)[0]>0.9);
    }
}
