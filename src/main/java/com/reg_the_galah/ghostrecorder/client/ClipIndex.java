package com.reg_the_galah.ghostrecorder.client;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.zip.GZIPInputStream;

// Confined to the playback worker. No Minecraft objects in the index.
final class ClipIndex {
    record Cell(String dimension, int x, int z) {}
    record Entry(Path path,long size,long modified,String dim,double x,double y,double z,long time) {
        Cell cell(){ return new Cell(dim,grid(x),grid(z)); }
    }
    record View(String dim,double x,double y,double z,double radius,long now) {
        boolean accepts(Entry e) {
            double a=e.x-x,b=e.y-y,c=e.z-z;
            return dim.equals(e.dim) && e.time<=now-120000 && a*a+b*b+c*c<=radius*radius;
        }
    }
    static int grid(double x){ return (int)Math.floor(x/64); }
    final Path dir, cache;
    Map<Path,Entry> entries = new HashMap<>();
    final Map<Cell,List<Entry>> cells = new HashMap<>();
    final Set<Path> played = new HashSet<>(), failed = new HashSet<>();
    Path last;
    ClipIndex(Path dir){
        this.dir=dir;
        cache=dir.resolveSibling("playback-index-v1.bin");
    }
    void readCache(){
        try(var in=new DataInputStream(new BufferedInputStream(Files.newInputStream(cache)))){
            if(in.readInt()!=0x45435031) return;
            int count=in.readInt();
            for(int i=0;i<count;i++){
                Path p=dir.resolve(in.readUTF());
                entries.put(p,new Entry(p,in.readLong(),in.readLong(),in.readUTF(),in.readDouble(),in.readDouble(),in.readDouble(),in.readLong()));
            }
        } catch(IOException|RuntimeException ignored){ entries.clear(); }
    }
    void saveCache(){
        Path tmp=null;
        try{
            tmp=Files.createTempFile(cache.getParent(),"echo-index-",".tmp");
            try(var out=new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))){
                out.writeInt(0x45435031); out.writeInt(entries.size());
                for(Entry e:entries.values()){
                    out.writeUTF(e.path.getFileName().toString()); out.writeLong(e.size);
                    out.writeLong(e.modified); out.writeUTF(e.dim); out.writeDouble(e.x);
                    out.writeDouble(e.y); out.writeDouble(e.z); out.writeLong(e.time);
                }
            }
            Files.move(tmp,cache,StandardCopyOption.REPLACE_EXISTING);
        }catch(IOException ex){ System.out.println("[Ghost] Index cache unavailable: "+ex); }
        finally{ if(tmp!=null)try{Files.deleteIfExists(tmp);}catch(IOException ignored){} }
    }
    void saved(Path p){
        try{
            var e=metadata(p,Files.readAttributes(p,BasicFileAttributes.class));
            Entry prior=entries.put(p,e);
            if(prior!=null)cells.get(prior.cell()).remove(prior);
            cells.computeIfAbsent(e.cell(),k->new ArrayList<>()).add(e);
            failed.remove(p);
        }catch(IOException ex){System.out.println("[Ghost] Could not index "+p+": "+ex);}
    }
    void scan(boolean first) throws IOException {
        if(first) readCache();
        Map<Path,Entry> next=new HashMap<>();
        int skipped=0,parsed=0;
        if(Files.isDirectory(dir)) try(var files=Files.newDirectoryStream(dir)){
            for(Path p:files){
                if(Thread.currentThread().isInterrupted())return;
                String name=p.getFileName().toString();
                if(!name.endsWith(".nbt")&&!name.endsWith(".dat"))continue;
                try{
                    var a=Files.readAttributes(p,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                    if(!a.isRegularFile())continue;
                    Entry e=entries.get(p);
                    if(e==null||e.size!=a.size()||e.modified!=a.lastModifiedTime().toMillis()){
                        e=metadata(p,a); parsed++;
                    }
                    next.put(p,e);
                }catch(Exception ex){ if(++skipped<=3)System.out.println("[Ghost] Skipping "+p+": "+ex); }
            }
        }
        boolean changed=!first||parsed>0||entries.size()!=next.size();
        entries=next; cells.clear(); failed.clear(); played.retainAll(next.keySet());
        for(Entry e:next.values())cells.computeIfAbsent(e.cell(),k->new ArrayList<>()).add(e);
        if(changed && !Thread.currentThread().isInterrupted())saveCache();
        if(first||changed||skipped>0)System.out.println("[Ghost] Playback index ready: "+next.size()+" clips, "+parsed+" read, "+skipped+" skipped");
    }
    List<Entry> pick(View v,Set<Path> active,int limit){
        List<Entry> fresh=new ArrayList<>(),old=new ArrayList<>();
        for(int x=grid(v.x-v.radius);x<=grid(v.x+v.radius);x++)
            for(int z=grid(v.z-v.radius);z<=grid(v.z+v.radius);z++)
                for(Entry e:cells.getOrDefault(new Cell(v.dim,x,z),List.of())){
                    if(!v.accepts(e)||failed.contains(e.path)||active.contains(e.path))continue;
                    (played.contains(e.path)?old:fresh).add(e);
                }
        Collections.shuffle(fresh);
        if(fresh.size()<limit && !old.isEmpty()){
            for(Entry e:old)played.remove(e.path);
            Collections.shuffle(old);
            if(fresh.isEmpty()&&old.size()>1&&old.getFirst().path.equals(last))
                Collections.swap(old,0,java.util.concurrent.ThreadLocalRandom.current().nextInt(1,old.size()));
            fresh.addAll(old);
        }
        return List.copyOf(fresh.subList(0,Math.min(limit,fresh.size())));
    }
    void mark(Path p){ played.add(p); last=p; }

    // Read root tags only. Compound order varies, so skip frame payloads if encountered first.
    static Entry metadata(Path p,BasicFileAttributes a)throws IOException{
        boolean dat=p.toString().endsWith(".dat");
        try(var raw=Files.newInputStream(p);
            var in=new DataInputStream(new BufferedInputStream(dat?raw:new GZIPInputStream(raw,16384),32768))){
            if(in.readUnsignedByte()!=10)throw new IOException("Missing NBT compound");
            in.readUTF();
            String dim=dat?"minecraft:overworld":null;
            double x=0,y=0,z=0; long time=0; int mask=0;
            while(mask!=31){
                int t=in.readUnsignedByte(); if(t==0)break;
                String key=in.readUTF().toLowerCase(Locale.ROOT);
                if(t==8&&key.equals("dimension")){ dim=in.readUTF();mask|=1; }
                else if(t==4&&key.equals("timestamp")){ time=in.readLong();mask|=2; }
                else if(t==6&&key.equals("startx")){ x=in.readDouble();mask|=4; }
                else if(t==6&&key.equals("starty")){ y=in.readDouble();mask|=8; }
                else if(t==6&&key.equals("startz")){ z=in.readDouble();mask|=16; }
                else skip(in,t,0);
            }
            if(!dat&&mask!=31)throw new IOException("Incomplete clip header");
            return new Entry(p,a.size(),a.lastModifiedTime().toMillis(),dim,x,y,z,time);
        }
    }
    static void skip(DataInputStream in,int t,int depth)throws IOException{
        if(depth>512)throw new IOException("NBT nesting");
        switch(t){
            case 1,2,3,4 -> in.skipNBytes(1L<<(t-1));
            case 5,6 -> in.skipNBytes(t==5?4:8);
            case 7,11,12 -> {
                int n=in.readInt(); if(n<0)throw new IOException("Array length");
                in.skipNBytes((long)n*(t==7?1:t==11?4:8));
            }
            case 8 -> in.skipNBytes(in.readUnsignedShort());
            case 9 -> {
                int type=in.readUnsignedByte(), n=in.readInt();
                if(n<0||n>16777216)throw new IOException("List length");
                for(int i=0;i<n;i++)skip(in,type,depth+1);
            }
            case 10 -> {
                for(int id;(id=in.readUnsignedByte())!=0;){
                    in.skipNBytes(in.readUnsignedShort()); skip(in,id,depth+1);
                }
            }
            default -> throw new IOException("Unexpected tag "+t);
        }
    }
}
