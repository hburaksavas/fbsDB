package fbsdb;

import com.google.gson.*;
import java.io.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import static fbsdb.Contract.*;

final class SourceFiles {
    static final int MAX_BYTES=8*1024*1024;
    private static final Map<Path,Object> GATES=new java.util.concurrent.ConcurrentHashMap<>();
    private static final Set<SourceFiles> OWNERS=java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<String,Path> active=new java.util.concurrent.ConcurrentHashMap<>();
    private final Path historyDirectory;
    private final Workspace workspace;
    SourceFiles(Path directory,Workspace workspace){historyDirectory=directory.resolve("file-history");this.workspace=workspace;OWNERS.add(this);}
    void dispose(){active.clear();OWNERS.remove(this);}
    static synchronized boolean openedUnder(Path path){for(var owner:OWNERS)for(Path file:owner.active.values())if(file.startsWith(path))return true;return false;}
    static synchronized void remapAll(JsonArray moves){for(var owner:OWNERS)owner.active.replaceAll((tab,path)->{for(var value:moves){var move=value.getAsJsonObject();Path source=Path.of(text(move,"source",""));if(path.startsWith(source))return Path.of(text(move,"destination","")).resolve(source.relativize(path));}return path;});}
    Path activePath(String tab){return active.get(tab);}
    void transferTo(String tab,SourceFiles destination){
        // A recycle check must not scan the destination before the move and the source after.
        synchronized(SourceFiles.class){
            Path path=active.get(tab);
            if(path!=null){
                destination.active.put(tab,path);
                active.remove(tab);
            }
        }
    }
    void closed(String tab){active.remove(tab);}
    static String version(byte[] bytes) {
        try{return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    static String decode(byte[] bytes)throws IOException {
        int start=0;Charset charset=StandardCharsets.UTF_8;
        if(bytes.length>=4&&bytes[0]==-1&&bytes[1]==-2&&bytes[2]==0&&bytes[3]==0){charset=Charset.forName("UTF-32LE");start=4;}
        else if(bytes.length>=4&&bytes[0]==0&&bytes[1]==0&&bytes[2]==-2&&bytes[3]==-1){charset=Charset.forName("UTF-32BE");start=4;}
        else if(bytes.length>=3&&bytes[0]==-17&&bytes[1]==-69&&bytes[2]==-65)start=3;
        else if(bytes.length>=2&&bytes[0]==-1&&bytes[1]==-2){charset=StandardCharsets.UTF_16LE;start=2;}
        else if(bytes.length>=2&&bytes[0]==-2&&bytes[1]==-1){charset=StandardCharsets.UTF_16BE;start=2;}
        return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes,start,bytes.length-start)).toString();
    }
    static JsonObject read(Path path) {
        path=path.toAbsolutePath().normalize();
        try(var input=Files.newInputStream(path)) {
            byte[] bytes=input.readNBytes(MAX_BYTES+1);
            if(bytes.length>MAX_BYTES)throw new IOException("SQL file exceeds the 8 MB editor limit.");
            return object("path",path.toString(),"version",version(bytes),"content",decode(bytes),"missing",false);
        }catch(NoSuchFileException e){return object("path",path.toString(),"version","missing","content",null,"missing",true);}
        catch(IOException e){return object("path",path.toString(),"version","unavailable","content",null,"error",e.getMessage());}
    }
    JsonObject dispatch(String tab,String command,JsonObject data)throws Exception {
        if(command.equals("file.activate")){String value=text(data,"path","");if(value.isBlank())active.remove(tab);else active.put(tab,Path.of(value).toAbsolutePath().normalize());return null;}
        if(command.equals("file.new")){active.remove(tab);return null;}
        if(command.equals("file.open")||command.equals("file.openPath")) {
            Path path=command.equals("file.open")?WindowsDesktop.pickSql(false,null):Path.of(text(data,"path","")).toAbsolutePath().normalize();
            if(path==null)return null;
            var snapshot=read(path);requireReadable(snapshot);
            return object("type","file.opened","path",path.toString(),"fileName",path.getFileName().toString(),"content",snapshot.get("content"),"diskVersion",snapshot.get("version"),"profileId",workspace.connection(path),"forceNew",data.has("forceNew")&&data.get("forceNew").getAsBoolean());
        }
        // The command window reads scripts and writes spool files without opening them in an editor tab.
        if(command.equals("file.readScript")) {
            try {
                String name=text(data,"path",""),base=text(data,"base",""),folder=text(data,"folder","");Path path=Path.of(name);
                if(!path.getFileName().toString().contains("."))path=path.resolveSibling(path.getFileName()+".sql");
                if(!path.isAbsolute()) {
                    if(!base.isBlank())path=Path.of(base).resolveSibling(path);
                    else if(!folder.isBlank())path=Path.of(folder).resolve(path);
                    else throw new IOException("Open a folder first, or give the full path of "+name+".");
                }
                path=path.toAbsolutePath().normalize();var script=read(path);
                if(script.get("missing")!=null&&script.get("missing").getAsBoolean())throw new IOException(path+" was not found.");
                if(script.has("error"))throw new IOException(path+": "+text(script,"error",""));
                return object("type","file.script","path",path.toString(),"content",script.get("content"));
            }catch(IOException|InvalidPathException|NullPointerException e){return object("type","file.script","error",e instanceof NullPointerException?"Give the name of a script file.":e.getMessage());}
        }
        if(command.equals("file.saveText")) {
            Path path=WindowsDesktop.pickSql(true,text(data,"fileName","spool.lst"));
            if(path!=null)synchronized(GATES.computeIfAbsent(path,p->new Object())){save(path,text(data,"content",""),null);}
            return object("type","file.textSaved","path",path==null?null:path.toString());
        }
        if(command.equals("file.save")) {
            String original=text(data,"path","");Path path;
            boolean picked=original.isBlank()||!Files.exists(Path.of(original));
            path=picked?WindowsDesktop.pickSql(true,text(data,"fileName","query.sql")):Path.of(original).toAbsolutePath().normalize();
            if(path==null)return object("type","file.saveCancelled");
            String expected=path.toString().equalsIgnoreCase(original)?text(data,"diskVersion",null):null;
            synchronized(GATES.computeIfAbsent(path,p->new Object())) {
                if(!picked&&expected==null){var snapshot=read(path);if(!text(snapshot,"content","").equals(text(data,"content",""))||snapshot.has("error"))return object("type","file.conflict","path",path.toString(),"snapshot",snapshot,"baselineUnknown",true);expected=text(snapshot,"version",null);}
                var saved=save(path,text(data,"content",""),expected);
                if(saved.has("conflict"))return object("type","file.conflict","path",path.toString(),"snapshot",saved);
                active.put(tab,path);return object("type","file.saved","path",path.toString(),"fileName",path.getFileName().toString(),"diskVersion",saved.get("version"));
            }
        }
        if(command.equals("file.poll")) {
            var changes=new JsonArray();int count=0;long size=0;
            for(var value:data.getAsJsonArray("files")) {
                var watch=value.getAsJsonObject();Path path=Path.of(text(watch,"path","")).toAbsolutePath().normalize();
                if(!active.containsValue(path))continue;
                // Saving opens the file without sharing, so a read at the same moment would make the save fail.
                JsonObject snapshot;synchronized(GATES.computeIfAbsent(path,p->new Object())){snapshot=read(path);}count++;size+=text(snapshot,"content","").length()*2L;
                if(!text(snapshot,"version","").equals(text(watch,"version",""))||snapshot.has("error")||watch.has("hasError")&&watch.get("hasError").getAsBoolean())changes.add(object("path",path.toString(),"expectedVersion",watch.get("version"),"snapshot",snapshot));
                if(count>=100||size>32*1024*1024)break;
            }
            return object("type","file.changes","changes",changes,"processed",count);
        }
        if(command.startsWith("file.history.")) {
            Path path=Path.of(text(data,"path","")).toAbsolutePath().normalize();if(!active.containsValue(path))throw new IOException("Open this file before inspecting its history.");
            Path folder=historyDirectory.resolve(version(path.toString().toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)));
            if(command.equals("file.history.list")) {
                var entries=new JsonArray();if(Files.isDirectory(folder))try(var paths=Files.list(folder)){for(Path file:paths.filter(f->f.toString().endsWith(".json")).sorted(Comparator.reverseOrder()).toList())entries.add(JsonParser.parseString(Files.readString(file)));}
                return object("type","file.history","operation","list","path",path.toString(),"entries",entries);
            }
            String id=text(data,"id","");if(!id.matches("[0-9A-F-]+"))throw new IOException("Invalid history entry.");
            return object("type","file.history","operation","read","path",path.toString(),"id",id,"content",Files.readString(folder.resolve(id+".sql")));
        }
        throw new IllegalArgumentException(command+" is unavailable in the Java preview.");
    }
    private static void requireReadable(JsonObject snapshot)throws IOException {
        if(snapshot.has("error")||snapshot.get("missing").getAsBoolean())throw new IOException(text(snapshot,"error","SQL file no longer exists."));
    }
    JsonObject save(Path path,String content,String expected)throws IOException {
        path=path.toAbsolutePath().normalize();byte[] bytes=content.getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_BYTES)throw new IOException("SQL file exceeds the 8 MB editor limit.");
        Set<OpenOption> options=new HashSet<>(List.of(StandardOpenOption.READ,StandardOpenOption.WRITE));
        if(expected==null)options.add(StandardOpenOption.CREATE);
        if(System.getProperty("os.name").startsWith("Windows"))options.addAll(List.of(com.sun.nio.file.ExtendedOpenOption.NOSHARE_READ,com.sun.nio.file.ExtendedOpenOption.NOSHARE_WRITE,com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE));
        try(var file=openExclusively(path,options)) {
            if(file.size()>MAX_BYTES)throw new IOException("SQL file exceeds the 8 MB editor limit.");
            byte[] previous=new byte[(int)file.size()];ByteBuffer old=ByteBuffer.wrap(previous);while(old.hasRemaining()&&file.read(old)!=-1){}
            if(expected!=null&&!version(previous).equals(expected))return object("path",path.toString(),"version",version(previous),"content",decode(previous),"conflict",true,"missing",false);
            file.position(0);ByteBuffer next=ByteBuffer.wrap(bytes);while(next.hasRemaining())file.write(next);file.truncate(bytes.length);file.force(true);
            if(expected!=null&&!Arrays.equals(previous,bytes))try{capture(path,previous);}catch(IOException ignored){/* A history failure must not report a completed disk write as failed. */}
            return object("path",path.toString(),"version",version(bytes),"content",content);
        }catch(NoSuchFileException e){return object("path",path.toString(),"version","missing","content",null,"missing",true,"conflict",true);}
    }
    /** Another program, such as a virus scanner, may be reading the file for a moment. Nothing has been written while this waits. */
    private static FileChannel openExclusively(Path path,Set<OpenOption> options)throws IOException {
        long end=System.nanoTime()+2_000_000_000L;
        while(true)try{return FileChannel.open(path,options);}
        catch(FileSystemException e) {
            // Windows reports a sharing violation as a plain FileSystemException; the subclasses are lasting failures.
            if(e.getClass()!=FileSystemException.class||System.nanoTime()>end)throw e;
            try{Thread.sleep(50);}catch(InterruptedException stopped){Thread.currentThread().interrupt();throw e;}
        }
    }
    private void capture(Path path,byte[] bytes)throws IOException {
        if(bytes.length==0||bytes.length>2*1024*1024)return;
        Path folder=historyDirectory.resolve(version(path.toString().toUpperCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8)));Files.createDirectories(folder);
        String id=String.format("%019d",System.currentTimeMillis())+"-"+UUID.randomUUID().toString().toUpperCase(Locale.ROOT);
        ConnectionStore.atomicWrite(folder.resolve(id+".sql"),decode(bytes).getBytes(StandardCharsets.UTF_8));
        ConnectionStore.atomicWrite(folder.resolve(id+".json"),object("id",id,"savedAt",java.time.Instant.now().toString(),"bytes",bytes.length).toString().getBytes(StandardCharsets.UTF_8));
        try(var files=Files.list(folder)){var entries=files.filter(f->f.toString().endsWith(".json")).sorted(Comparator.reverseOrder()).toList();long total=0;int count=0;for(Path extra:entries){Path sql=Path.of(extra.toString().replaceAll("\\.json$",".sql"));total+=Files.size(sql);if(++count>50||total>20L*1024*1024){Files.deleteIfExists(sql);Files.deleteIfExists(extra);}}}
    }
}
