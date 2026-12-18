package dev.ac130.core;
/** Immutable 3-vector in block units. */
public record Vec3(double x, double y, double z) {
    public static final Vec3 ZERO = new Vec3(0,0,0);
    public Vec3 add(Vec3 o){return new Vec3(x+o.x,y+o.y,z+o.z);}
    public Vec3 sub(Vec3 o){return new Vec3(x-o.x,y-o.y,z-o.z);}
    public Vec3 scale(double s){return new Vec3(x*s,y*s,z*s);}
    public double dot(Vec3 o){return x*o.x+y*o.y+z*o.z;}
    public double length(){return Math.sqrt(dot(this));}
    public double lengthSq(){return dot(this);}
    public double horizontalLength(){return Math.sqrt(x*x+z*z);}
    public Vec3 normalized(){double l=length();return l<1e-9?ZERO:scale(1.0/l);}
    public double distanceTo(Vec3 o){return sub(o).length();}
    /** Vanilla look vector for yaw/pitch in degrees. */
    public static Vec3 look(double yawDeg,double pitchDeg){
        double yaw=Math.toRadians(yawDeg), pitch=Math.toRadians(pitchDeg);
        return new Vec3(-Math.sin(yaw)*Math.cos(pitch),-Math.sin(pitch),Math.cos(yaw)*Math.cos(pitch));
    }
}
