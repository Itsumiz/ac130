package dev.ac130.menu;
import dev.ac130.Ac130Plugin;
import dev.ac130.state.PlayerState;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.PaneSize;
import net.momirealms.sparrow.ui.window.NormalWindow;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import java.util.*;
/**
 * Staff GUI (Sparrow UI, same library as Riptide): players by VL, per-player
 * check detail, check toggles, recent alerts. Commands stay primary; this is
 * the at-a-glance triage surface. Dark-gray titles, aqua accent, gray body —
 * same design language as Riptide menus, ac130 red for danger.
 */
public final class StaffMenu {
    private final Ac130Plugin plugin;
    public StaffMenu(Ac130Plugin plugin){this.plugin=plugin;}

    public void open(Player viewer){
        NormalPane pane=frame(6);
        List<PlayerState> states=new ArrayList<>(plugin.states());
        states.sort(Comparator.comparingDouble((PlayerState s)->s.violations.totalVl()).reversed());
        int slot=10;
        for(PlayerState s:states){
            if(slot>43)break;
            if(slot%9==8)slot+=2;
            ItemStack head=new ItemStack(Material.PLAYER_HEAD);
            if(head.getItemMeta() instanceof SkullMeta meta){
                meta.setOwningPlayer(org.bukkit.Bukkit.getOfflinePlayer(s.uuid));
                head.setItemMeta(meta);
            }
            double vl=s.violations.totalVl();
            ItemStack icon=named(head,s.name,vl>0?NamedTextColor.RED:NamedTextColor.WHITE,List.of(
                line("Total VL ",String.format("%.1f",vl)),
                line("Trust ",String.format("%.0f",plugin.trust(s))+"/100"),
                line("Ping ",(s.measuredRttMs>=0?s.measuredRttMs:s.pingMs)+"ms"),
                Component.text("Click for check detail",NamedTextColor.YELLOW)));
            pane.setItem(slot,Item.builder().setItemProviderConstant(icon)
                .addClickHandler(click->openDetail(viewer,s)).build());
            slot++;
        }
        pane.setItem(48,button(Material.COMPARATOR,"Checks","Toggle checks on/off (runtime)",
            ()->openChecks(viewer)));
        pane.setItem(50,button(Material.PAPER,"Recent alerts","Last evidence lines",
            ()->openAlerts(viewer)));
        openWindow(viewer,"ac130 - Players",pane);
    }
    private void openDetail(Player viewer,PlayerState s){
        NormalPane pane=frame(6);
        int slot=10;
        for(var e:s.violations.all().entrySet()){
            if(slot>43)break;
            if(slot%9==8)slot+=2;
            var v=e.getValue();
            Material mat=v.vl>=4?Material.RED_CONCRETE:v.vl>0?Material.ORANGE_CONCRETE:Material.LIME_CONCRETE;
            pane.setItem(slot,Item.simple(named(new ItemStack(mat),e.getKey(),NamedTextColor.WHITE,List.of(
                line("VL ",String.format("%.1f",v.vl)),
                line("Buffer ",String.format("%.2f",v.buffer)),
                line("Flags ",String.valueOf(v.totalFlags))))));
            slot++;
        }
        pane.setItem(49,button(Material.ARROW,"Back","",()->open(viewer)));
        openWindow(viewer,"ac130 - "+s.name,pane);
    }
    private void openChecks(Player viewer){
        NormalPane pane=frame(6);
        int slot=10;
        for(var e:plugin.config().checks.entrySet()){
            if(slot>43)break;
            if(slot%9==8)slot+=2;
            String id=e.getKey();
            boolean on=e.getValue().enabled()&&plugin.checkEnabled(id);
            ItemStack icon=named(new ItemStack(on?Material.LIME_DYE:Material.GRAY_DYE),id,
                on?NamedTextColor.GREEN:NamedTextColor.GRAY,List.of(
                    line("State ",on?"enabled":"disabled"),
                    line("Action ",e.getValue().action()+" @ VL "+e.getValue().punishVl()),
                    Component.text("Click to toggle (runtime only)",NamedTextColor.YELLOW)));
            pane.setItem(slot,Item.builder().setItemProviderConstant(icon)
                .addClickHandler(click->{
                    if(viewer.hasPermission("ac130.admin")){
                        plugin.setCheckEnabled(id,!plugin.checkEnabled(id));
                        openChecks(viewer);
                    }
                }).build());
            slot++;
        }
        pane.setItem(49,button(Material.ARROW,"Back","",()->open(viewer)));
        openWindow(viewer,"ac130 - Checks",pane);
    }
    private void openAlerts(Player viewer){
        NormalPane pane=frame(6);
        int slot=10;
        for(var r:plugin.alerts().recent()){
            if(slot>43)break;
            if(slot%9==8)slot+=2;
            String txt=r.line();
            pane.setItem(slot,Item.simple(named(new ItemStack(Material.PAPER),
                txt.length()>42?txt.substring(0,42):txt,NamedTextColor.GRAY,
                List.of(Component.text(new java.util.Date(r.ms()).toString(),NamedTextColor.DARK_GRAY)))));
            slot++;
        }
        pane.setItem(49,button(Material.ARROW,"Back","",()->open(viewer)));
        openWindow(viewer,"ac130 - Recent alerts",pane);
    }
    private NormalPane frame(int rows){
        NormalPane pane=NormalPane.empty(PaneSize.of(9,rows));
        Item filler=Item.simple(named(new ItemStack(Material.GRAY_STAINED_GLASS_PANE)," ",NamedTextColor.GRAY,List.of()));
        for(int i=0;i<9;i++){pane.setItem(i,filler);pane.setItem((rows-1)*9+i,filler);}
        for(int r=0;r<rows;r++){pane.setItem(r*9,filler);pane.setItem(r*9+8,filler);}
        return pane;
    }
    private Item button(Material mat,String name,String lore,Runnable onClick){
        return Item.builder().setItemProviderConstant(
            named(new ItemStack(mat),name,NamedTextColor.AQUA,
                lore.isEmpty()?List.of():List.of(Component.text(lore,NamedTextColor.GRAY))))
            .addClickHandler(click->onClick.run()).build();
    }
    private static Component line(String label,String value){
        return Component.text(label,NamedTextColor.GRAY).append(Component.text(value,NamedTextColor.WHITE));
    }
    private static ItemStack named(ItemStack stack,String name,NamedTextColor color,List<Component> lore){
        ItemMeta meta=stack.getItemMeta();
        if(meta!=null){
            meta.displayName(Component.text(name,color).decoration(TextDecoration.ITALIC,false));
            if(!lore.isEmpty())meta.lore(lore.stream()
                .map(c->c.decoration(TextDecoration.ITALIC,false)).toList());
            stack.setItemMeta(meta);
        }
        return stack;
    }
    private void openWindow(Player viewer,String title,NormalPane pane){
        NormalWindow.builder().setViewer(viewer)
            .setTitle(Component.text(title,NamedTextColor.DARK_GRAY))
            .setUpperPane(pane).build().open();
    }
}
