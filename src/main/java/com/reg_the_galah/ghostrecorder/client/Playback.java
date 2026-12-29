package com.reg_the_galah.ghostrecorder.client;

import com.reg_the_galah.ghostrecorder.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.nbt.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

public final class Playback {
    private static Playback current;
    private final ClipIndex index = new ClipIndex(GhostClipStorage.clipsDir().toAbsolutePath());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"Echos playback index"); t.setDaemon(true); return t;
    });
    private record Result(ClipIndex.Entry entry,CompoundTag tag,GhostClip clip){}
    private final BlockingQueue<Result> ready=new ArrayBlockingQueue<>(3);
    private final Map<List<?>,Path> playing=new IdentityHashMap<>();
    private final LinkedHashMap<ClipIndex.Entry,GhostClip> cache=new LinkedHashMap<>(16,.75f,true);
    private volatile boolean loading,scanning;
    private boolean rescan;
    private Playback(){ scan(true); }
    private void scan(boolean first){
        if(scanning){rescan=true;return;}
        scanning=true;
        worker.execute(()->{
            try{index.scan(first);}
            catch(Exception ex){System.out.println("[Ghost] Index refresh failed: "+ex);}
            finally{scanning=false;}
        });
    }
    public static void saved(Path path){
        Playback s=current;
        if(s!=null)s.worker.execute(()->s.index.saved(path.toAbsolutePath()));
    }
    static void afterSave(){
        if(GhostConfig.MAX_SAVED_CLIPS.get()<=1000)refresh();
    }
    static void refresh(){ if(current!=null)current.scan(false); }
    static void close(){
        if(current!=null)current.worker.shutdownNow();
        current=null;
    }
    static void tick(Minecraft mc){
        if(current==null)current=new Playback();
        if(current.rescan&&!current.scanning){current.rescan=false;current.scan(false);}
        Result r=current.ready.poll();
        if(r!=null)current.accept(mc,r);
    }
    static void request(Minecraft mc,LocalPlayer p){
        Playback s=current;
        if(s==null||s.loading||!s.ready.isEmpty())return;
        int slots=GhostConfig.MAX_GHOSTS.get()-ClientHandler.activeGhosts.size();
        if(slots<=0)return;
        Set<List<?>> active=Collections.newSetFromMap(new IdentityHashMap<>());
        for(var ghost:ClientHandler.activeGhosts)active.add(ghost.frames);
        s.playing.keySet().retainAll(active);
        Set<Path> exclude=new HashSet<>(s.playing.values());
        var view=new ClipIndex.View(p.level().dimension().location().toString(),p.getX(),p.getY(),p.getZ(),
                GhostConfig.SPAWN_RADIUS.get(),System.currentTimeMillis());
        var provider=mc.level.registryAccess();
        s.loading=true;
        s.worker.execute(()->{
            try{
                for(var e:s.index.pick(view,exclude,slots)){
                    if(Thread.currentThread().isInterrupted())return;
                    try{
                        var attrs=Files.readAttributes(e.path(),java.nio.file.attribute.BasicFileAttributes.class);
                        if(attrs.size()!=e.size()||attrs.lastModifiedTime().toMillis()!=e.modified())continue;
                        GhostClip c=s.cache.get(e);
                        CompoundTag tag=null;
                        if(c==null){
                            if(e.path().toString().endsWith(".dat"))c=GhostClipStorage.load(e.path(),provider);
                            else tag=NbtIo.readCompressed(e.path(),NbtAccounter.unlimitedHeap());
                        }
                        s.ready.put(new Result(e,tag,c));
                    }catch(InterruptedException ex){Thread.currentThread().interrupt();return;}
                    catch(Exception ex){s.failed(e,ex);}
                }
            }catch(Exception ex){System.out.println("[Ghost] Selection failed: "+ex);}
            finally{s.loading=false;}
        });
    }
    private void failed(ClipIndex.Entry e,Exception ex){
        index.failed.add(e.path());
        System.out.println("[Ghost] Playback skipped "+e.path()+": "+ex);
    }
    private void accept(Minecraft mc,Result r){
        try{
            GhostClip c=r.clip!=null?r.clip:GhostClip.read(r.tag,mc.level.registryAccess());
            if(c==null||c.frames().isEmpty())throw new IllegalArgumentException("Empty recording");
            int before=ClientHandler.activeGhosts.size();
            ClientHandler.clipPool.add(c);
            try{ClientHandler.spawnSelected(mc,mc.player);}
            finally{ClientHandler.clipPool.clear();}
            if(ClientHandler.activeGhosts.size()>before){
                playing.put(c.frames(),r.entry.path());
                worker.execute(()->{
                    index.mark(r.entry.path());
                    cache.put(r.entry,c);
                    if(cache.size()>8)cache.pollFirstEntry();
                });
            }
        }catch(Exception ex){worker.execute(()->failed(r.entry,ex));}
    }
}
