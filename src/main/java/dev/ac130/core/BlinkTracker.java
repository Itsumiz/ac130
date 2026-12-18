package dev.ac130.core;
/**
 * Blink / fakelag cycle detection: flying packets stop for a while, then
 * arrive as a tight burst while the player has moved. One cycle is just
 * lag — the check that consumes this is buffer-gated, so only repeated
 * cycles alert. Clean-room from vanilla packet cadence (one flying packet
 * per client tick); no third-party code.
 */
public final class BlinkTracker {
    private long lastMs=-1;
    private long pendingGapMs;
    private long burstStartMs;
    private int burstCount;
    private double burstDistance;
    public synchronized void reset(){lastMs=-1;pendingGapMs=0;burstCount=0;burstDistance=0;}
    /**
     * Feed one flying packet. distanceFromPrev is how far the reported
     * position moved since the previous flying packet (0 if rotation-only).
     * Returns a detail string when a suspicious gap+burst cycle completes.
     */
    public synchronized String onPacket(long nowMs,double distanceFromPrev,long minGapMs){
        if(lastMs<0){lastMs=nowMs;return null;}
        long gap=nowMs-lastMs;
        lastMs=nowMs;
        if(gap>=minGapMs){
            pendingGapMs=gap;burstStartMs=nowMs;burstCount=1;burstDistance=distanceFromPrev;
            return null;
        }
        if(pendingGapMs>0){
            if(nowMs-burstStartMs<=180){
                burstCount++;burstDistance+=distanceFromPrev;
                if(burstCount>=6&&(burstDistance>1.0||pendingGapMs>=800)){
                    String detail="gap "+pendingGapMs+"ms then "+burstCount
                        +" packets/180ms moved "+String.format(java.util.Locale.ROOT,"%.2f",burstDistance)+" blocks";
                    pendingGapMs=0;burstCount=0;burstDistance=0;
                    return detail;
                }
            }else{pendingGapMs=0;burstCount=0;burstDistance=0;}
        }
        return null;
    }
}
