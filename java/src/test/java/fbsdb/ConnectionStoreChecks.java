package fbsdb;

import com.google.gson.*;
import java.nio.file.*;
import java.util.*;
import static fbsdb.Contract.*;

public final class ConnectionStoreChecks {
    private static void expect(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static void rejects(Checked action) throws Exception {try{action.run();throw new AssertionError("Expected refusal");}catch(IllegalArgumentException|java.io.IOException expected){}}
    interface Checked{void run()throws Exception;}
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("fbsdb-profile-checks-");Path settings=root.resolve("settings.json");
        Path legacy=root.resolve("legacy.json"),copy=root.resolve("java/settings.json");
        String legacyText="\uFEFF"+object("fbsdbSettingsVersion",1,"lastWorkspace",root.toString(),"recentWorkspaces",List.of(root.toString()),"unknown",object("extra","İş"));
        Files.writeString(legacy,legacyText);
        var migrated=new ConnectionStore(copy,legacy);
        expect(text(migrated.state(),"lastWorkspace","").equals(root.toString())&&!Files.exists(copy),"read legacy settings without writing");
        migrated.updateState(state->state.addProperty("lastWorkspace","new"));
        expect(Files.readString(legacy).equals(legacyText)&&text(migrated.state(),"lastWorkspace","").equals("new")&&
            text(migrated.state().getAsJsonObject("unknown"),"extra","").equals("İş"),"preserve legacy and unknown keys");
        Files.writeString(copy,"{\"fbsdbSettingsVersion\":99}");
        rejects(()->migrated.updateState(state->state.addProperty("lastWorkspace","wrong")));
        expect(Files.readString(copy).equals("{\"fbsdbSettingsVersion\":99}"),"future settings preserved");
        var store=new ConnectionStore(settings);
        expect(store.interfaceTheme().equals("default")&&!Files.exists(settings),"default theme without writing");
        store.saveInterfaceTheme("light");expect(new ConnectionStore(settings).interfaceTheme().equals("light"),"theme for the next splash");
        for(String theme:List.of("default","dark","light"))for(String key:List.of("--bg","--input","--line","--foreground","--muted","--accent","--on-accent"))
            expect(DesktopAppearance.tokens(theme).get(key).getAsString().matches("#[0-9a-fA-F]{6}"),"splash color "+theme+" "+key);
        expect(DesktopAppearance.tokens("unknown")==null,"unknown theme");
        var definition=object("name","Local test","user","TEST_USER","method","basic","host","localhost","port","1521","service","FREEPDB1","targetType","service","environment","TEST");
        String id=store.manage("connection.save",definition);
        var restarted=new ConnectionStore(settings);
        expect(text(restarted.profile(id),"env","").equals("TEST"),"profile survives restart with environment");
        expect(text(restarted.profile(id),"descriptor","").contains("SERVICE_NAME=FREEPDB1"),"service descriptor");
        var sid=definition.deepCopy();sid.addProperty("targetType","sid");expect(text(ConnectionStore.resolve(sid,new JsonArray()),"descriptor","").contains("(SID=FREEPDB1)"),"SID descriptor");
        store.acquire(id);
        rejects(()->store.manage("connection.delete",object("profileId",id)));
        var update=definition.deepCopy();update.addProperty("profileId",id);rejects(()->store.manage("connection.save",update));store.release(id);
        var invalid=definition.deepCopy();invalid.addProperty("name","Bad");invalid.addProperty("host","host)(PASSWORD=secret)");rejects(()->store.manage("connection.save",invalid));
        store.manage("connection.nls.save",object("profileId",id,"overrides",object("NLS_DATE_FORMAT","YYYY-MM-DD","SESSIONTIMEZONE","+03:00")));
        expect(restarted.profile(id).getAsJsonObject("nls").has("NLS_DATE_FORMAT"),"NLS persists");
        rejects(()->Nls.validate(object("NLS_LANGUAGE","AMERICAN'; COMMIT --")));
        rejects(()->Nls.validate(object("SESSIONTIMEZONE","+14:01")));
        rejects(()->Nls.validate(object("NLS_NUMERIC_CHARACTERS","11")));
        rejects(()->Nls.validate(object("UNSAFE_PARAMETER","x")));
        Path lists=root.resolve("lists");var cache=new SchemaCache(lists);var names=new JsonArray();names.add(object("owner","A","name","ŞUBE","type","TABLE"));
        String first="0".repeat(16)+"-a",second="0".repeat(16)+"-b";
        expect(cache.find(first)==null,"no list yet");
        var kept=cache.save(first,names,System.nanoTime());expect(cache.find(first).current()&&cache.find(second)==null,"a list just read is current, for its own connection");
        expect(!cache.save(second,names,System.nanoTime()-java.util.concurrent.TimeUnit.MINUTES.toNanos(6)).version().isEmpty()&&!cache.find(second).current(),"an older reading is shown but read again");
        var reopened=new SchemaCache(lists).find(first);
        expect(reopened!=null&&!reopened.current()&&reopened.version().equals(kept.version())&&reopened.objects().equals(names),"the last list survives a restart and is read again");
        Files.writeString(lists.resolve(first+".json.gz"),"damaged");expect(new SchemaCache(lists).find(first)==null&&!Files.exists(lists.resolve(first+".json.gz")),"a damaged list is dropped");
        Path include=root.resolve("include.ora"),tns=root.resolve("tnsnames.ora");
        Files.writeString(include,"INCLUDED=(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=localhost)(PORT=1521))(CONNECT_DATA=(SERVICE_NAME=FREEPDB1)))\n");
        Files.writeString(tns,"# aliases\nIFILE=include.ora\nFIRST, SECOND = (DESCRIPTION=\n (ADDRESS=(PROTOCOL=TCP)(HOST=\"localhost\")(PORT=1521))\n (CONNECT_DATA=(SERVICE_NAME=FREEPDB1))) # comment\n");
        store.addTns(tns);
        var aliases=store.profiles().getAsJsonArray("aliases");expect(aliases.size()>=3,"TNS includes and multiple aliases");
        var tnsProfile=object("name","TNS test","user","TEST_USER","method","tns","alias","SECOND","source",tns.toAbsolutePath().toString(),"environment","DEV");
        String tnsId=store.manage("connection.save",tnsProfile);
        expect(text(store.profile(tnsId),"host","").equals("localhost"),"quoted TNS host");
        var many=new StringBuilder();for(int i=0;i<10_000;i++)many.append("LOAD_").append(i).append("=(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=h").append(i).append(")(PORT=1521))(CONNECT_DATA=(SERVICE_NAME=S").append(i).append(")))\n");
        Path large=root.resolve("large.ora");Files.writeString(large,many);long began=System.nanoTime();
        var found=TnsAliases.discover(object("tnsPaths",List.of(large.toString()))).asList().stream().filter(a->text(a.getAsJsonObject(),"alias","").startsWith("LOAD_")).toList();
        expect(found.size()==10_000&&text(found.getLast().getAsJsonObject(),"service","").equals("S9999"),"every alias of a large TNS file");
        expect(System.nanoTime()-began<5_000_000_000L,"a large TNS file reads within five seconds");
        Files.delete(tns);rejects(()->store.profile(tnsId));
        var unavailable=store.profiles().getAsJsonArray("profiles");expect(unavailable.asList().stream().anyMatch(p->text(p.getAsJsonObject(),"id","").equals(tnsId)&&!p.getAsJsonObject().get("available").getAsBoolean()),"missing TNS stays visible as unavailable");
        var org=store.organize(object("operation","folder.create","name","Parent"));String parent=text(org.getAsJsonArray("folders").get(0).getAsJsonObject(),"id","");
        org=store.organize(object("operation","folder.create","name","Child","parentId",parent));String child=text(org.getAsJsonArray("folders").get(1).getAsJsonObject(),"id","");
        rejects(()->store.organize(object("operation","folder.move","id",parent,"parentId",child)));
        store.organize(object("operation","profile.assign","profileId",id,"folderId",child,"groupIds",List.of()));
        rejects(()->store.organize(object("operation","folder.delete","id",child)));
        if(System.getProperty("os.name").startsWith("Windows")) {
            store.credentials.save(id,"TEST_USER","test-only-secret");
            expect(Arrays.equals(store.credentials.read(id),new String[]{"TEST_USER","test-only-secret"}),"DPAPI round trip");
            try(var files=Files.list(root.resolve("credentials"))){byte[] bytes=Files.readAllBytes(files.findFirst().orElseThrow());expect(!new String(bytes,java.nio.charset.StandardCharsets.UTF_8).contains("test-only-secret"),"no plaintext password");}
            store.credentials.delete(id);
        }
        String original=Files.readString(settings);Files.writeString(settings,"{\"fbsdbSettingsVersion\":999}");rejects(()->store.profiles());expect(Files.readString(settings).contains("999"),"newer settings preserved");Files.writeString(settings,original);
        Files.writeString(settings,"invalid json");try{store.profiles();throw new AssertionError("corrupt settings accepted");}catch(JsonParseException expected){}expect(Files.readString(settings).equals("invalid json"),"corrupt settings preserved");
        System.out.println("Passed profile persistence, service/SID, live-profile guards, TNS includes/missing sources, NLS validation, organization cycles, DPAPI and settings preservation checks.");
    }
}
