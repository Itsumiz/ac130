package dev.ac130.core;
import java.util.*;
/**
 * Per-player, per-check violation state: a short-term buffer that absorbs
 * one-off lag/desync and decays with time, plus a long-term VL that only
 * rises when the buffer crosses its threshold and decays slowly.
 */
public final class ViolationTracker {
    public static final class Entry {
        public double buffer; public double vl; public long lastFlagMs; public long lastDecayMs;
        public int totalFlags;
    }
    private final Map<String,Entry> entries=new HashMap<>();
    /**
     * Register a flag. Returns true when buffer crossed threshold (i.e. this
     * flag should alert / count toward VL). Buffer keeps half its value after
     * crossing so sustained cheating re-crosses quickly.
     */
    public synchronized boolean flag(String check,double weight,double bufferThreshold,long nowMs){
        Entry e=entries.computeIfAbsent(check,k->new Entry());
        decayEntry(e,nowMs,0.0);
        e.buffer+=weight; e.totalFlags++; e.lastFlagMs=nowMs;
        if(e.buffer>=bufferThreshold){
            e.buffer=bufferThreshold*0.5;
            e.vl+=1;
            return true;
        }
        return false;
    }
    /** Time-based decay: buffer -decayPerSec/s, VL -vlDecayPerMin/min. */
    public synchronized void decayAll(long nowMs,double decayPerSec,double vlDecayPerMin){
        decayAll(nowMs,check->decayPerSec,vlDecayPerMin);
    }
    public synchronized void decayAll(long nowMs,java.util.function.ToDoubleFunction<String> decayFor,double vlDecayPerMin){
        for(var en:entries.entrySet()){
            Entry e=en.getValue(); double decayPerSec=decayFor.applyAsDouble(en.getKey());
            if(e.lastDecayMs==0){e.lastDecayMs=nowMs;continue;}
            double sec=(nowMs-e.lastDecayMs)/1000.0;
            if(sec<=0)continue;
            e.lastDecayMs=nowMs;
            e.buffer=Math.max(0,e.buffer-decayPerSec*sec);
            e.vl=Math.max(0,e.vl-vlDecayPerMin*sec/60.0);
        }
    }
    private void decayEntry(Entry e,long nowMs,double unused){
        if(e.lastDecayMs==0)e.lastDecayMs=nowMs;
    }
    public synchronized Entry get(String check){return entries.get(check);}
    public synchronized Map<String,Entry> all(){return new HashMap<>(entries);}
    public synchronized double vl(String check){Entry e=entries.get(check);return e==null?0:e.vl;}
    public synchronized double totalVl(){double s=0;for(Entry e:entries.values())s+=e.vl;return s;}
}
