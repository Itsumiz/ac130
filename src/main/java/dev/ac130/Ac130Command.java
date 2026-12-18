package dev.ac130;
import dev.ac130.state.PlayerState;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import java.util.*;
/** /ac130 alerts|vl <player>|checks|reload|debug */
public final class Ac130Command implements CommandExecutor {
    private final Ac130Plugin plugin;
    public Ac130Command(Ac130Plugin plugin){this.plugin=plugin;}
    @Override public boolean onCommand(CommandSender sender,Command cmd,String label,String[] args){
        if(args.length==0){sender.sendMessage("Usage: /ac130 <alerts|vl <player>|checks|reload|debug|gui>");return true;}
        switch(args[0].toLowerCase(Locale.ROOT)){
            case "alerts"->{
                if(!(sender instanceof Player p)){sender.sendMessage("Players only.");return true;}
                PlayerState s=plugin.state(p.getUniqueId());
                if(s!=null){s.alertsEnabled=!s.alertsEnabled;
                    p.sendMessage("[ac130] Alerts "+(s.alertsEnabled?"on":"off"));}
            }
            case "vl"->{
                if(args.length<2){sender.sendMessage("Usage: /ac130 vl <player>");return true;}
                Player target=Bukkit.getPlayerExact(args[1]);
                PlayerState s=target==null?null:plugin.state(target.getUniqueId());
                if(s==null){sender.sendMessage("Player not found / no state.");return true;}
                sender.sendMessage("[ac130] "+s.name+" total VL "+String.format("%.1f",s.violations.totalVl())
                    +" ping "+(s.measuredRttMs>=0?s.measuredRttMs:s.pingMs)+"ms");
                sender.sendMessage("  clicks L samples="+s.leftClicks.samples()+" cps="+String.format("%.1f",s.leftClicks.cps())
                    +" cv="+String.format("%.3f",s.leftClicks.cv())+" kurt="+String.format("%.2f",s.leftClicks.excessKurtosis())
                    +" | R samples="+s.rightClicks.samples());
                s.violations.all().forEach((check,e)->{
                    if(e.vl>0||e.buffer>0.1)sender.sendMessage("  "+check+" VL "+String.format("%.1f",e.vl)
                        +" buffer "+String.format("%.2f",e.buffer)+" flags "+e.totalFlags);
                });
            }
            case "checks"->{
                sender.sendMessage("[ac130] checks:");
                plugin.config().checks.forEach((id,c)->sender.sendMessage("  "+id
                    +(c.enabled()?" enabled":" DISABLED")+" buffer="+c.buffer()
                    +" alertVL="+c.alertVl()+" punishVL="+c.punishVl()+" action="+c.action()));
            }
            case "reload"->{
                if(!sender.hasPermission("ac130.admin")){sender.sendMessage("No permission.");return true;}
                plugin.reload(); sender.sendMessage("[ac130] Config reloaded.");
            }
            case "gui"->{
                if(!(sender instanceof Player p)){sender.sendMessage("Players only.");return true;}
                if(!p.hasPermission("ac130.alerts")){p.sendMessage("No permission.");return true;}
                new dev.ac130.menu.StaffMenu(plugin).open(p);
            }
            case "debug"->{
                if(!(sender instanceof Player p)){sender.sendMessage("Players only.");return true;}
                PlayerState s=plugin.state(p.getUniqueId());
                if(s!=null){s.debug=!s.debug;p.sendMessage("[ac130] Debug "+(s.debug?"on (own flags logged)":"off"));}
            }
            default->sender.sendMessage("Usage: /ac130 <alerts|vl <player>|checks|reload|debug|gui>");
        }
        return true;
    }
}
