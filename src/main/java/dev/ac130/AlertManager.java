package dev.ac130;
import dev.ac130.state.PlayerState;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
/** Staff alerts + evidence log. Alerts throttled per player/check. */
public final class AlertManager {
    private final Ac130Plugin plugin;
    public record Recent(long ms,String line){}
    private final java.util.ArrayDeque<Recent> recent=new java.util.ArrayDeque<>();
    public java.util.List<Recent> recent(){synchronized(recent){return new java.util.ArrayList<>(recent);}}
    public AlertManager(Ac130Plugin plugin){this.plugin=plugin;}
    public void alert(PlayerState s,String check,double vl,String detail){
        long now=System.currentTimeMillis();
        Ac130Config cfg=plugin.config();
        int ping=s.measuredRttMs>=0?(int)s.measuredRttMs:s.pingMs;
        String line=String.format("%s failed %s VL %.0f [%s] ping %dms tps %.1f",
            s.name,check,vl,detail,ping,plugin.tps());
        // Evidence logs EVERY buffer crossing; only the staff chat is throttled.
        // (Cooldown-first hid repeat crossings: Ghast legit run total VL 4.8
        // with one evidence line, 2026-12-18.)
        if(cfg.evidenceLog)plugin.getLogger().info("[evidence] "+line);
        Long last=s.alertCooldown.get(check);
        if(last!=null&&now-last<cfg.alertCooldownMs&&!s.debug)return;
        s.alertCooldown.put(check,now);
        synchronized(recent){recent.addFirst(new Recent(now,line));while(recent.size()>50)recent.pollLast();}
        Component msg=Component.text("[ac130] ",NamedTextColor.RED)
            .append(Component.text(line,NamedTextColor.GRAY));
        Runnable send=()->{
            for(Player p:Bukkit.getOnlinePlayers()){
                PlayerState ps=plugin.state(p.getUniqueId());
                if(p.hasPermission("ac130.alerts")&&(ps==null||ps.alertsEnabled||p.hasPermission("ac130.admin")))
                    p.sendMessage(msg);
            }
            Bukkit.getConsoleSender().sendMessage(msg);
        };
        if(Bukkit.isPrimaryThread())send.run();
        else Bukkit.getScheduler().runTask(plugin,send);
    }
}
