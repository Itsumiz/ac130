#!/usr/bin/env python3
"""Minimal Maven resolver via curl (sandbox Java cannot use the egress proxy).
Resolves compile/runtime deps for the coordinates in ROOTS into build/deps and
writes build/classpath.txt. Not a general Maven replacement."""
import os, re, subprocess, sys
import xml.etree.ElementTree as ET

REPOS = ["https://repo.maven.apache.org/maven2",
         "https://repo.papermc.io/repository/maven-public",
         "https://repo.codemc.io/repository/maven-public",
         "https://oss.sonatype.org/content/repositories/snapshots",
         "https://repo.momirealms.net/snapshots"]
ROOTS = [("io.papermc.paper","paper-api","1.21.11-R0.1-SNAPSHOT"),
         ("com.github.retrooper","packetevents-spigot","2.15.1"),
         ("org.junit.jupiter","junit-jupiter","5.11.4"),
         ("org.junit.platform","junit-platform-console-standalone","1.11.4"),
         ("org.ow2.asm","asm","9.7.1"),
         ("org.ow2.asm","asm-commons","9.7.1"),
         ("org.ow2.asm","asm-tree","9.7.1"),
         ("net.momirealms","sparrow-ui","beta.39")]
OUT = os.path.join(os.path.dirname(__file__),"..","build","deps")
os.makedirs(OUT, exist_ok=True)
NS = {}

def fetch(url):
    r = subprocess.run(["curl","-sfL",url],capture_output=True,timeout=120)
    return r.stdout if r.returncode==0 and r.stdout else None

def path(g,a): return g.replace(".","/")+"/"+a

def snapshot_file(g,a,v,ext):
    for repo in REPOS:
        meta = fetch(f"{repo}/{path(g,a)}/{v}/maven-metadata.xml")
        if not meta: continue
        root = ET.fromstring(re.sub(rb' xmlns="[^"]+"',b"",meta))
        for sv in root.findall(".//snapshotVersion",NS):
            if sv.findtext("extension")==ext and not sv.findtext("classifier"):
                return repo, sv.findtext("value")
    return None,None

def artifact(g,a,v,ext="jar"):
    fn = f"{a}-{v}.{ext}"
    dest = os.path.join(OUT,fn)
    if os.path.exists(dest) and os.path.getsize(dest)>0: return dest
    if v.endswith("SNAPSHOT"):
        repo,sv = snapshot_file(g,a,v,ext)
        if repo:
            data = fetch(f"{repo}/{path(g,a)}/{v}/{a}-{sv}.{ext}")
            if data:
                open(dest,"wb").write(data); return dest
        return None
    for repo in REPOS:
        data = fetch(f"{repo}/{path(g,a)}/{v}/{fn}")
        if data:
            open(dest,"wb").write(data); return dest
    return None

def pom(g,a,v):
    f = artifact(g,a,v,"pom")
    if not f: return None
    try:
        root = ET.parse(f).getroot()
        for el in root.iter():
            if "}" in el.tag: el.tag = el.tag.split("}",1)[1]
        return root
    except Exception: return None

def text(el,tag):
    x = el.find(f"{tag}",NS) if el is not None else None
    return x.text.strip() if x is not None and x.text else None

def collect(g,a,v,depth=0):
    """Return (props, managed, deps) merging parent chain."""
    root = pom(g,a,v)
    if root is None: return {},{},[]
    props = {"project.version":v,"project.groupId":g,"project.artifactId":a,
             "pom.version":v,"project.parent.version":v}
    parent = root.find("parent",NS)
    managed, deps = {}, []
    if parent is not None and depth<6:
        pg,pa,pv = text(parent,"groupId"),text(parent,"artifactId"),text(parent,"version")
        props["project.parent.version"]=pv
        pp,pm,pd = collect(pg,pa,pv,depth+1)
        props.update(pp); managed.update(pm)
    pel = root.find("properties",NS)
    if pel is not None:
        for c in pel: props[c.tag.split("}")[-1]] = (c.text or "").strip()
    def sub(s):
        if not s: return s
        for _ in range(5):
            s2 = re.sub(r"\$\{([^}]+)\}", lambda m: props.get(m.group(1),m.group(0)), s)
            if s2==s: break
            s=s2
        return s
    dm = root.find("dependencyManagement/dependencies",NS)
    if dm is not None:
        for d in dm.findall("dependency",NS):
            dg,da = sub(text(d,"groupId")),sub(text(d,"artifactId"))
            dv,ds,dt = sub(text(d,"version")),text(d,"scope"),text(d,"type")
            if ds=="import" and dt=="pom" and dv and "${" not in dv:
                _,im,_ = collect(dg,da,dv,depth+1); managed.update(im)
            elif dv: managed[(dg,da)] = dv
    dl = root.find("dependencies",NS)
    if dl is not None:
        for d in dl.findall("dependency",NS):
            dg,da = sub(text(d,"groupId")),sub(text(d,"artifactId"))
            dv = sub(text(d,"version")) or managed.get((dg,da))
            scope = text(d,"scope") or "compile"
            typ = text(d,"type") or "jar"
            opt = text(d,"optional")=="true"
            if scope in ("compile","runtime") and typ=="jar" and not opt and dv and "${" not in dv and not dv.startswith("["):
                deps.append((dg,da,dv))
    return props,managed,deps

if __name__=="__main__":
 seen, jars, queue = {}, [], list(ROOTS)
 while queue:
     g,a,v = queue.pop(0)
     if (g,a) in seen: continue
     seen[(g,a)] = v
     jar = artifact(g,a,v)
     if not jar:
         print("MISSING",g,a,v,file=sys.stderr); continue
     jars.append(os.path.abspath(jar))
     _,_,deps = collect(g,a,v)
     queue.extend(deps)
 cp = os.path.join(os.path.dirname(OUT),"classpath.txt")
 open(cp,"w").write("\n".join(jars)+"\n")
 print(f"resolved {len(jars)} jars -> {cp}")
