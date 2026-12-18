package dev.ac130.core;
/** Axis-aligned bounding box; player box is 0.6 wide, 1.8 tall (standing). */
public record Aabb(Vec3 min, Vec3 max) {
    public static Aabb playerAt(Vec3 feet,double height){
        return new Aabb(new Vec3(feet.x()-0.3,feet.y(),feet.z()-0.3),
                        new Vec3(feet.x()+0.3,feet.y()+height,feet.z()+0.3));
    }
    public Aabb expand(double e){return new Aabb(new Vec3(min.x()-e,min.y()-e,min.z()-e),new Vec3(max.x()+e,max.y()+e,max.z()+e));}
    public Vec3 center(){return min.add(max).scale(0.5);}
    public Vec3 closestPoint(Vec3 p){
        return new Vec3(clamp(p.x(),min.x(),max.x()),clamp(p.y(),min.y(),max.y()),clamp(p.z(),min.z(),max.z()));
    }
    public double distanceTo(Vec3 p){return closestPoint(p).distanceTo(p);}
    /**
     * Slab ray intersection. Returns entry distance along {@code dir}
     * (dir need not be unit length, result scales accordingly) or -1 on miss.
     */
    public double rayEntry(Vec3 origin,Vec3 dir){
        double tmin=0.0,tmax=Double.POSITIVE_INFINITY;
        double[] o={origin.x(),origin.y(),origin.z()};
        double[] d={dir.x(),dir.y(),dir.z()};
        double[] lo={min.x(),min.y(),min.z()};
        double[] hi={max.x(),max.y(),max.z()};
        for(int i=0;i<3;i++){
            if(Math.abs(d[i])<1e-9){ if(o[i]<lo[i]||o[i]>hi[i]) return -1; }
            else{
                double t1=(lo[i]-o[i])/d[i], t2=(hi[i]-o[i])/d[i];
                if(t1>t2){double t=t1;t1=t2;t2=t;}
                tmin=Math.max(tmin,t1); tmax=Math.min(tmax,t2);
                if(tmin>tmax) return -1;
            }
        }
        return tmin;
    }
    private static double clamp(double v,double a,double b){return Math.max(a,Math.min(b,v));}
}
