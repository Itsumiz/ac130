package dev.ac130.core;
import java.util.*;
/**
 * Auto-totem reaction statistics. A single fast refill proves nothing:
 * totem refill is a trained crystal skill and reaction is observed on a
 * 50ms server tick. Only repeated, consistently inhuman reactions score.
 * Alert-only evidence, never a verdict on its own.
 */
public final class TotemStats {
    public record Assessment(double weight,String reason){}
    private TotemStats(){}
    public static Assessment assess(List<Long> reactionsMs){
        if(reactionsMs==null||reactionsMs.isEmpty())return new Assessment(0,"");
        int n=reactionsMs.size();
        List<Long> last3=reactionsMs.subList(Math.max(0,n-3),n);
        long sub70=last3.stream().filter(r->r<70).count();
        if(last3.size()==3&&sub70>=2)
            return new Assessment(1.5,"refill reactions "+last3+"ms (repeated sub-70ms)");
        if(last3.size()==3&&last3.stream().allMatch(r->r<140))
            return new Assessment(1.0,"refill reactions "+last3+"ms (all sub-140ms)");
        if(n>=5){
            List<Long> last5=new ArrayList<>(reactionsMs.subList(n-5,n));
            List<Long> sorted=new ArrayList<>(last5); Collections.sort(sorted);
            long median=sorted.get(2);
            double mean=last5.stream().mapToLong(Long::longValue).average().orElse(0);
            double var=0; for(long r:last5)var+=(r-mean)*(r-mean);
            double cv=mean<=0?1:Math.sqrt(var/last5.size())/mean;
            if(median<200&&cv<0.22)
                return new Assessment(1.0,"refill reactions "+last5+"ms median="+median+" cv="+String.format(Locale.ROOT,"%.2f",cv));
        }
        return new Assessment(0,"");
    }
}
