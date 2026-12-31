package fbsdb;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.zip.*;

/**
 * The last object list of every connection and Oracle user, in memory for the tabs of this run and on disk for the next one.
 * It holds names only. Losing or failing to write a file costs a wait, never an operation.
 */
final class SchemaCache {
    record Entry(String version,byte[] packed,long listedAt,long readFrom,boolean current) {
        JsonArray objects()throws IOException {return unpack(packed).getAsJsonArray("objects");}
    }
    private static final int FORMAT=1,FILES=40,IN_MEMORY=12;
    private static final long CURRENT_NANOS=TimeUnit.MINUTES.toNanos(5),KEEP_MILLIS=TimeUnit.DAYS.toMillis(90);
    private final Path directory;
    private final Map<String,Entry> memory=new LinkedHashMap<>(16,.75f,true){
        @Override protected boolean removeEldestEntry(Map.Entry<String,Entry> eldest){return size()>IN_MEMORY;}
    };
    private final Map<String,Long> changed=new ConcurrentHashMap<>();
    private final Map<String,ReentrantLock> readers=new ConcurrentHashMap<>();
    SchemaCache(Path directory){this.directory=directory;}

    /** What an Oracle user sees differs from the next one, and a profile can be pointed at another database. */
    static String key(SqlTab tab)throws SQLException {
        var about=tab.connection.getMetaData();
        return hash(Objects.toString(tab.profileId,"")).substring(0,16)+"-"+hash(about.getURL()+"\n"+about.getUserName()).substring(0,32);
    }
    /** Tabs that connect together wait for one reading instead of starting one each. */
    ReentrantLock reader(String key){return readers.computeIfAbsent(key,ignored->new ReentrantLock());}

    synchronized Entry find(String key) {
        var known=memory.get(key);
        if(known==null) {
            Path file=file(key);
            try {
                if(!Files.exists(file))return null;
                long listed=Files.getLastModifiedTime(file).toMillis();byte[] packed=Files.readAllBytes(file);var content=unpack(packed);
                if(content.get("format").getAsInt()!=FORMAT||!content.get("objects").isJsonArray()||System.currentTimeMillis()-listed>KEEP_MILLIS)throw new IOException("Outdated list.");
                memory.put(key,known=new Entry(content.get("version").getAsString(),packed,listed,0,false));
            }catch(IOException|RuntimeException unusable){discard(file);return null;}
        }
        boolean current=known.current&&System.nanoTime()-known.readFrom<CURRENT_NANOS&&(changed.get(key)==null||changed.get(key)-known.readFrom<0);
        return new Entry(known.version,known.packed,known.listedAt,known.readFrom,current);
    }
    Entry save(String key,JsonArray objects,long readFrom)throws IOException {
        String version=hash(objects).substring(0,32);
        var packed=new ByteArrayOutputStream();
        try(var out=new OutputStreamWriter(new GZIPOutputStream(packed),StandardCharsets.UTF_8)){out.write("{\"format\":"+FORMAT+",\"version\":\""+version+"\",\"objects\":");Contract.write(objects,out);out.write('}');}
        var entry=new Entry(version,packed.toByteArray(),System.currentTimeMillis(),readFrom,true);
        synchronized(this) {
            memory.put(key,entry);
            try{ConnectionStore.atomicWrite(file(key),entry.packed);prune();}catch(IOException ignored){/* The next run reads the list again. */}
        }
        return entry;
    }
    /** After DDL a new tab reads the list again instead of trusting the last reading. */
    void changed(SqlTab tab) {
        try{if(tab.connection!=null)changed.put(key(tab),System.nanoTime());}catch(SQLException ignored){/* A lost session reads its list again when it reconnects. */}
    }
    synchronized void forget(String profileId) {
        String prefix=hash(profileId).substring(0,16)+"-";memory.keySet().removeIf(key->key.startsWith(prefix));
        for(var file:files())if(file.getFileName().toString().startsWith(prefix))discard(file);
    }

    private Path file(String key){return directory.resolve(key+".json.gz");}
    private List<Path> files() {
        if(!Files.isDirectory(directory))return List.of();
        try(var found=Files.list(directory)){return found.filter(file->file.getFileName().toString().endsWith(".json.gz")).toList();}catch(IOException e){return List.of();}
    }
    private void prune() {
        var newest=new ArrayList<>(files());if(newest.size()<=FILES)return;
        newest.sort(Comparator.comparingLong((Path file)->file.toFile().lastModified()).reversed());
        newest.subList(FILES,newest.size()).forEach(SchemaCache::discard);
    }
    private static void discard(Path file){try{Files.deleteIfExists(file);}catch(IOException ignored){/* It is replaced by the next reading. */}}
    private static JsonObject unpack(byte[] packed)throws IOException {
        try(var in=new InputStreamReader(new GZIPInputStream(new ByteArrayInputStream(packed)),StandardCharsets.UTF_8)){return JsonParser.parseReader(in).getAsJsonObject();}
        catch(JsonParseException e){throw new IOException(e);}
    }
    private static String hash(JsonArray objects)throws IOException {
        try{
            var digest=MessageDigest.getInstance("SHA-256");
            try(var out=new OutputStreamWriter(new java.security.DigestOutputStream(OutputStream.nullOutputStream(),digest),StandardCharsets.UTF_8)){Contract.write(objects,out);}
            return HexFormat.of().formatHex(digest.digest());
        }catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    private static String hash(String text) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
