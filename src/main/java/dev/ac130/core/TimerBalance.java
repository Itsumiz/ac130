package dev.ac130.core;
/**
 * Timer check by packet balance: a legit client sends one flying packet per
 * 50ms tick. Each packet adds 50ms of "client time"; wall time drains it.
 * Balance drifting positive means the client ticks faster than real time.
 * Lag bursts (held packets flushed at once) spike balance briefly, so the
 * balance is capped and only sustained excess beyond the cap flags.
 */
public final class TimerBalance {
    private double balanceMs;
    private long lastNanos=-1;
    private final double capMs;
    public TimerBalance(double capMs){this.capMs=capMs;}
    /** Feed one flying packet; returns excess ms beyond cap (0 = clean). */
    public synchronized double onPacket(long nowNanos){
        if(lastNanos<0){lastNanos=nowNanos;return 0;}
        double elapsedMs=(nowNanos-lastNanos)/1_000_000.0;
        lastNanos=nowNanos;
        balanceMs+=50.0-elapsedMs;
        // Debt forgiveness: a client that froze does not earn credit to burst later.
        if(balanceMs<-500)balanceMs=-500;
        if(balanceMs>capMs){
            double excess=balanceMs-capMs;
            balanceMs=capMs; // consume excess so one burst flags once, sustained timer re-flags
            return excess;
        }
        return 0;
    }
    public synchronized void reset(){balanceMs=0;lastNanos=-1;}
    public synchronized double balanceMs(){return balanceMs;}
}
