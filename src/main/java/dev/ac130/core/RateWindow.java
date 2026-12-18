package dev.ac130.core;
import java.util.*;
/** Sliding-window event rate with distinct-key counting (fastplace,
 *  nuker distinct blocks, chest-stealer distinct slots). */
public final class RateWindow {
    private record Event(long ms,String key){}
    private final ArrayDeque<Event> events=new ArrayDeque<>();
    public synchronized void add(long nowMs,String key,long windowMs){
        events.addLast(new Event(nowMs,key));
        prune(nowMs,windowMs);
    }
    public synchronized int count(long nowMs,long windowMs){prune(nowMs,windowMs);return events.size();}
    public synchronized int distinct(long nowMs,long windowMs){
        prune(nowMs,windowMs);
        Set<String> keys=new HashSet<>();
        for(Event e:events)keys.add(e.key());
        return keys.size();
    }
    public synchronized void clear(){events.clear();}
    private void prune(long nowMs,long windowMs){
        while(!events.isEmpty()&&nowMs-events.peekFirst().ms()>windowMs)events.pollFirst();
    }
}
