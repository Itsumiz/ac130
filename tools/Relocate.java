import org.objectweb.asm.*;
import org.objectweb.asm.commons.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
/** Minimal shade-relocator: copies jars into an output dir, rewriting
 *  PacketEvents packages (bytecode + string constants + service files). */
public class Relocate {
    static final String[][] MAP={
        {"com/github/retrooper/packetevents","dev/ac130/libs/packetevents"},
        {"io/github/retrooper/packetevents","dev/ac130/libs/packetevents/bukkit"},
        {"net/momirealms/sparrow/ui","dev/ac130/libs/sparrow/ui"}};
    static String mapName(String internal){
        for(String[] m:MAP){
            if(internal.equals(m[0])||internal.startsWith(m[0]+"/"))
                return m[1]+internal.substring(m[0].length());
        }
        return internal;
    }
    static Object mapValue(Object v){
        if(v instanceof String s){
            for(String[] m:MAP){
                s=s.replace(m[0],m[1]).replace(m[0].replace('/','.'),m[1].replace('/','.'));
            }
            return s;
        }
        return v;
    }
    public static void main(String[] args)throws Exception{
        Path out=Path.of(args[0]); Files.createDirectories(out);
        Remapper remapper=new Remapper(){
            @Override public String map(String internal){return mapName(internal);}
            @Override public Object mapValue(Object v){
                if(v instanceof String)return Relocate.mapValue(v);
                return super.mapValue(v); // Handles/Types (lambda bootstraps)
            }
        };
        Set<String> seen=new HashSet<>();
        for(int i=1;i<args.length;i++){
            try(JarFile jar=new JarFile(args[i])){
                var entries=jar.entries();
                while(entries.hasMoreElements()){
                    JarEntry e=entries.nextElement();
                    String name=e.getName();
                    if(e.isDirectory()||name.equals("plugin.yml")||name.startsWith("META-INF/versions")
                        ||name.endsWith(".SF")||name.endsWith(".DSA")||name.endsWith(".RSA"))continue;
                    String outName=name;
                    if(name.endsWith(".class"))outName=mapName(name.substring(0,name.length()-6))+".class";
                    else if(name.startsWith("META-INF/services/")){
                        String svc=name.substring("META-INF/services/".length());
                        outName="META-INF/services/"+mapName(svc.replace('.','/')).replace('/','.');
                    }
                    if(!seen.add(outName))continue;
                    byte[] data=jar.getInputStream(e).readAllBytes();
                    if(name.endsWith(".class")){
                        ClassReader cr=new ClassReader(data);
                        ClassWriter cw=new ClassWriter(0);
                        cr.accept(new ClassRemapper(cw,remapper),0);
                        data=cw.toByteArray();
                    } else if(name.startsWith("META-INF/services/")){
                        String txt=new String(data);
                        for(String[] m:MAP)txt=txt.replace(m[0].replace('/','.'),m[1].replace('/','.'));
                        data=txt.getBytes();
                    }
                    Path dest=out.resolve(outName);
                    Files.createDirectories(dest.getParent());
                    Files.write(dest,data);
                }
            }
        }
        System.out.println("relocated "+seen.size()+" entries -> "+out);
    }
}
