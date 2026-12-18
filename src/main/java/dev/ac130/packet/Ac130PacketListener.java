package dev.ac130.packet;
import com.github.retrooper.packetevents.event.*;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.world.BlockFace;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.*;
import com.github.retrooper.packetevents.wrapper.play.server.*;
import dev.ac130.Ac130Plugin;
import dev.ac130.core.Vec3;
import dev.ac130.state.PlayerState;
import java.util.UUID;
/** PacketEvents listener: detection inputs in wire order, Netty threads. */
public final class Ac130PacketListener extends PacketListenerAbstract {
    private final Ac130Plugin plugin;
    public Ac130PacketListener(Ac130Plugin plugin){
        super(PacketListenerPriority.NORMAL);
        this.plugin=plugin;
    }
    private PlayerState state(PacketReceiveEvent e){
        UUID id=e.getUser().getUUID();
        return id==null?null:plugin.state(id);
    }
    private PlayerState state(PacketSendEvent e){
        UUID id=e.getUser().getUUID();
        return id==null?null:plugin.state(id);
    }
    @Override public void onPacketReceive(PacketReceiveEvent e){
        try{
            PlayerState s=state(e); if(s==null)return;
            long now=System.currentTimeMillis(); long nanos=System.nanoTime();
            var type=e.getPacketType();
            if(WrapperPlayClientPlayerFlying.isFlying(type)){
                var w=new WrapperPlayClientPlayerFlying(e);
                var loc=w.getLocation();
                plugin.engine().onFlying(s,new Vec3(loc.getX(),loc.getY(),loc.getZ()),
                    loc.getYaw(),loc.getPitch(),w.isOnGround(),
                    w.hasPositionChanged(),w.hasRotationChanged(),now,nanos);
            } else if(type==PacketType.Play.Client.ATTACK){
                if(plugin.engine().onAttack(s,new WrapperPlayClientAttack(e).getEntityId(),now))e.setCancelled(true);
            } else if(type==PacketType.Play.Client.INTERACT_ENTITY){
                var w=new WrapperPlayClientInteractEntity(e);
                if(w.getAction()==WrapperPlayClientInteractEntity.InteractAction.ATTACK){
                    if(plugin.engine().onAttack(s,w.getEntityId(),now))e.setCancelled(true);
                }
                else if(plugin.isCrystal(w.getEntityId()))
                    plugin.engine().onAttack(s,w.getEntityId(),now);
            } else if(type==PacketType.Play.Client.ANIMATION||type==PacketType.Play.Client.PUNCH){
                plugin.engine().onSwing(s,now);
            } else if(type==PacketType.Play.Client.USE_ITEM){
                plugin.engine().onUseItem(s,now);
            } else if(type==PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT){
                var w=new WrapperPlayClientPlayerBlockPlacement(e);
                Vector3i p=w.getBlockPosition(); BlockFace f=w.getFace();
                if(f==BlockFace.OTHER)plugin.engine().flag(s,"badpackets",1,"place face OTHER");
                else plugin.engine().onPlace(s,p.x,p.y,p.z,f.getModX(),f.getModY(),f.getModZ(),now);
            } else if(type==PacketType.Play.Client.CLICK_WINDOW){
                var w=new WrapperPlayClientClickWindow(e);
                plugin.engine().onClickWindow(s,w.getSlot(),w.getWindowId(),
                    w.getWindowClickType()==WrapperPlayClientClickWindow.WindowClickType.QUICK_MOVE,now);
            } else if(type==PacketType.Play.Client.CLOSE_WINDOW){
                plugin.engine().onCloseWindow(s,now);
            } else if(type==PacketType.Play.Client.PLAYER_DIGGING){
                var w=new WrapperPlayClientPlayerDigging(e);
                Vector3i p=w.getBlockPosition();
                switch(w.getAction()){
                    case SWAP_ITEM_WITH_OFFHAND -> plugin.engine().onSwapOffhand(s,now);
                    case START_DIGGING,FINISHED_DIGGING,CANCELLED_DIGGING,CHANGE_DESTROY_DIRECTION ->
                        plugin.engine().onDigging(s,w.getAction().name(),p.x,p.y,p.z,now);
                    default -> {}
                }
            } else if(type==PacketType.Play.Client.VEHICLE_MOVE){
                var w=new WrapperPlayClientVehicleMove(e);
                var loc=w.getPosition();
                plugin.engine().onVehicleMove(s,new Vec3(loc.getX(),loc.getY(),loc.getZ()),now);
            } else if(type==PacketType.Play.Client.HELD_ITEM_CHANGE){
                int slot=new WrapperPlayClientHeldItemChange(e).getSlot();
                if(slot<0||slot>8)plugin.engine().flag(s,"badpackets",2,"held slot "+slot);
            } else if(type==PacketType.Play.Client.ENTITY_ACTION){
                var a=new WrapperPlayClientEntityAction(e).getAction();
                if(a==WrapperPlayClientEntityAction.Action.START_SPRINTING)s.sprinting=1;
                else if(a==WrapperPlayClientEntityAction.Action.STOP_SPRINTING)s.sprinting=0;
                else if(a==WrapperPlayClientEntityAction.Action.START_SNEAKING)s.sneaking=true;
                else if(a==WrapperPlayClientEntityAction.Action.STOP_SNEAKING)s.sneaking=false;
            } else if(type==PacketType.Play.Client.PONG){
                int id=new WrapperPlayClientPong(e).getId();
                Long sent=s.pingSent.remove(id);
                if(sent!=null){
                    s.measuredRttMs=now-sent;
                    if(s.velocitySentMs>0&&s.velocityAckMs==0&&sent>=s.velocitySentMs)s.velocityAckMs=now;
                }
                if(id<s.lastPongId)s.pongOutOfOrder++;
                s.lastPongId=Math.max(s.lastPongId,id);
            }
        }catch(Throwable t){
            plugin.getLogger().warning("packet listener error: "+t);
        }
    }
    @Override public void onPacketSend(PacketSendEvent e){
        try{
            PlayerState s=state(e); if(s==null)return;
            long now=System.currentTimeMillis();
            var type=e.getPacketType();
            if(type==PacketType.Play.Server.ENTITY_VELOCITY){
                var w=new WrapperPlayServerEntityVelocity(e);
                if(w.getEntityId()==e.getUser().getEntityId()){
                    Vector3d v=w.getVelocity();
                    plugin.engine().onVelocitySent(s,new Vec3(v.x,v.y,v.z),now);
                }
            } else if(type==PacketType.Play.Server.EXPLOSION){
                var w=new WrapperPlayServerExplosion(e);
                Vector3d kb=w.getKnockback();
                s.lastExplosionMs=now;
                if(kb!=null&&(Math.abs(kb.x)>0.01||Math.abs(kb.z)>0.01))
                    plugin.engine().onVelocitySent(s,new Vec3(kb.x,kb.y,kb.z),now);
            } else if(type==PacketType.Play.Server.PLAYER_POSITION_AND_LOOK){
                s.graceUntilMs=now+plugin.config().teleportGraceMs;
                s.timer.reset(); s.airTicks=0; s.expectedVelocity=null; s.blink.reset(); s.prevDelta=null;
                synchronized(s.pendingAttacks){s.pendingAttacks.clear();}
            }
        }catch(Throwable t){
            plugin.getLogger().warning("packet send listener error: "+t);
        }
    }
}
