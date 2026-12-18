package dev.ac130.core;
import java.util.*;
/**
 * Mouse-sensitivity GCD analysis. Vanilla rotation steps are integer
 * multiples of a quantum q = (sens*0.6+0.2)^3 * 1.2 degrees. The GCD of
 * many small pitch deltas recovers q; synthetic aim often lands off-grid.
 * Alert-only: cinematic camera, sensitivity changes and protocol
 * quantisation all produce legit off-grid deltas.
 */
public final class GcdMath {
    private GcdMath(){}
    /** Estimated quantum from deltas (degrees), or 0 if not enough data. */
    public static double estimateQuantum(Collection<Double> deltasDeg){
        double g=0; int used=0;
        for(double d:deltasDeg){
            double a=Math.abs(d);
            if(a<0.005||a>3.0)continue;
            // scale to micro-degrees for integer gcd stability
            long v=Math.round(a*100000);
            if(v<=0)continue;
            g=(g==0)?v:gcd((long)g,v);
            used++;
        }
        if(used<12||g<=0)return 0;
        return g/100000.0;
    }
    /** Invert quantum to sensitivity 0..1, or -1 if implausible. */
    public static double sensitivityFromQuantum(double q){
        if(q<=0)return -1;
        double f=Math.cbrt(q/1.2);
        double sens=(f-0.2)/0.6;
        return (sens<0.0||sens>1.0)?-1:sens;
    }
    /** Fraction of deltas that are (near) integer multiples of q. */
    public static double onGridFraction(Collection<Double> deltasDeg,double q){
        if(q<=0)return 1;
        int total=0,on=0;
        for(double d:deltasDeg){
            double a=Math.abs(d);
            if(a<0.005||a>3.0)continue;
            total++;
            double k=a/q, frac=Math.abs(k-Math.round(k));
            if(frac<0.08)on++;
        }
        return total==0?1:(double)on/total;
    }
    /** Best fit over the whole sensitivity range: {onGridFraction, sensitivity}.
     *  The GCD-of-deltas estimate alone can never flag: the GCD of a set is
     *  on-grid for that set by construction, and random deltas collapse it
     *  to an implausible quantum. Searching every legal sensitivity grid is
     *  the actual test — legit mouse deltas fit some grid ~perfectly,
     *  synthetic rotations fit none. */
    public static double[] bestGridFit(Collection<Double> deltasDeg){
        double bestOn=-1,bestSens=-1;
        for(int i=0;i<=500;i++){
            double sens=i/500.0;
            double q=Math.pow(sens*0.6+0.2,3)*1.2;
            double on=onGridFraction(deltasDeg,q);
            if(on>bestOn){bestOn=on;bestSens=sens;}
        }
        return new double[]{bestOn,bestSens};
    }
    private static long gcd(long a,long b){while(b!=0){long t=a%b;a=b;b=t;}return a;}
}
