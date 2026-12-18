package dev.ac130.core;
public final class Angles {
    private Angles(){}
    /** Wrap degrees to [-180,180). */
    public static double wrap(double deg){
        double d=deg%360.0;
        if(d>=180)d-=360; if(d<-180)d+=360;
        return d;
    }
    public static double yawDelta(double a,double b){return Math.abs(wrap(a-b));}
    /** Angle in degrees between look direction and eye->target. */
    public static double angleTo(Vec3 eye,double yaw,double pitch,Vec3 target){
        Vec3 look=Vec3.look(yaw,pitch), to=target.sub(eye).normalized();
        double c=Math.max(-1,Math.min(1,look.dot(to)));
        return Math.toDegrees(Math.acos(c));
    }
}
