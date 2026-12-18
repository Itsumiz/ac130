package dev.ac130.core;
import java.util.*;
/**
 * Click-interval statistics. Human clicking is heavy-tailed and irregular;
 * naive autoclickers produce a bounded, near-uniform interval band.
 * We never flag on CPS alone (crystal/anchor legit burst CPS is very high);
 * only on distributional shape over a decent window at sustained rate.
 */
public final class ClickStats {
    private final ArrayDeque<Long> intervalsMs=new ArrayDeque<>();
    private long lastClickMs=-1;
    private final int window;
    public ClickStats(int window){this.window=window;}
    public synchronized void click(long nowMs){
        if(lastClickMs>=0){
            long iv=nowMs-lastClickMs;
            if(iv>=0&&iv<2000){intervalsMs.addLast(iv);while(intervalsMs.size()>window)intervalsMs.pollFirst();}
        }
        lastClickMs=nowMs;
    }
    public synchronized int samples(){return intervalsMs.size();}
    public synchronized double mean(){return intervalsMs.stream().mapToLong(Long::longValue).average().orElse(0);}
    public synchronized double cps(){double m=mean();return m<=0?0:1000.0/m;}
    /** Coefficient of variation (std/mean). Metronome clickers approach 0. */
    public synchronized double cv(){
        double m=mean(); if(m<=0||intervalsMs.size()<2)return 1;
        double var=0; for(long iv:intervalsMs)var+=(iv-m)*(iv-m);
        return Math.sqrt(var/intervalsMs.size())/m;
    }
    /** Excess kurtosis. Uniform band ~ -1.2; human heavy tail is positive. */
    public synchronized double excessKurtosis(){
        double m=mean(); int n=intervalsMs.size(); if(n<4)return 0;
        double m2=0,m4=0;
        for(long iv:intervalsMs){double d=iv-m;m2+=d*d;m4+=d*d*d*d;}
        m2/=n;m4/=n;
        if(m2<1e-9)return -1.2;
        return m4/(m2*m2)-3.0;
    }
    /** Fraction of intervals within +-5ms of the median (pattern repetition). */
    public synchronized double nearMedianFraction(){
        if(intervalsMs.isEmpty())return 0;
        long[] a=intervalsMs.stream().mapToLong(Long::longValue).sorted().toArray();
        long med=a[a.length/2]; int c=0;
        for(long iv:a)if(Math.abs(iv-med)<=5)c++;
        return (double)c/a.length;
    }
}
