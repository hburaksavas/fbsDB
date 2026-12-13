package fbsdb;

import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.concurrent.*;
import static fbsdb.Contract.*;

/** Independent browser workspaces compete against the same persisted revisions. */
public final class WorkspaceConcurrencyChecks {
    interface Action { void run() throws Exception; }
    static void require(boolean value,String message) { if(!value)throw new AssertionError(message); }
    static void refused(Action action)throws Exception {
        try { action.run();throw new AssertionError("Expected stale operation refusal"); }
        catch(IOException expected) { }
    }
    static void compete(Action first,Action second)throws Exception {
        var ready=new CountDownLatch(2);var start=new CountDownLatch(1);
        var pool=Executors.newFixedThreadPool(2);
        try {
            var futures=new java.util.ArrayList<Future<Boolean>>();
            for(var action:List.of(first,second))futures.add(pool.submit(()->{
                ready.countDown();require(start.await(5,TimeUnit.SECONDS),"race started");
                try { action.run();return true; }catch(IOException stale) { return false; }
            }));
            require(ready.await(5,TimeUnit.SECONDS),"both writers ready");start.countDown();
            int successes=0;for(var future:futures)if(future.get(15,TimeUnit.SECONDS))successes++;
            require(successes==1,"exactly one competing revision may be saved");
        } finally { start.countDown();pool.shutdownNow(); }
    }
    public static void main(String[] args)throws Exception {
        Path directory=Files.createTempDirectory("fbsdb-workspace-races-");
        try {
            Path root=Files.createDirectory(directory.resolve("first")),other=Files.createDirectory(directory.resolve("second"));
            Path settings=directory.resolve("settings.json");
            var store=new ConnectionStore(settings);store.updateState(s->s.addProperty("lastWorkspace",root.toString()));
            var a=new Workspace(store);var b=new Workspace(new ConnectionStore(settings));
            var snapshot=a.dispatch("workspace.projectRules",object("root",root.toString())).getAsJsonObject("snapshot");
            JsonObject left=snapshot.getAsJsonObject("rules").deepCopy(),right=left.deepCopy();
            left.getAsJsonArray("associations").add(object("extension",".left","type","SQL"));
            right.getAsJsonArray("associations").add(object("extension",".right","type","SQL"));
            compete(()->a.dispatch("workspace.projectRules.save",object("root",root.toString(),"revision",snapshot.get("revision"),"rules",left)),
                ()->b.dispatch("workspace.projectRules.save",object("root",root.toString(),"revision",snapshot.get("revision"),"rules",right)));
            var persisted=new Workspace(new ConnectionStore(settings)).dispatch("workspace.projectRules",object("root",root.toString())).getAsJsonObject("snapshot").getAsJsonObject("rules");
            require(persisted.equals(left)||persisted.equals(right),"winning rules survive a fresh store without merging stale edits");

            var initial=RunConfigurations.save(root,object("version",1,"id","","name","Initial","owner","","packageName","","routineName","PING","kind","PROCEDURE","returnBindType","","parameters",List.of()));
            var first=initial.deepCopy();first.addProperty("name","First writer");
            var second=initial.deepCopy();second.addProperty("name","Second writer");
            compete(()->a.dispatch("workspace.runs.save",object("root",root.toString(),"configuration",first)),
                ()->b.dispatch("workspace.runs.save",object("root",root.toString(),"configuration",second)));
            var saved=RunConfigurations.list(root).getAsJsonArray("configurations").get(0).getAsJsonObject();
            require(saved.get("revision").getAsInt()==2,"competing run saves advance revision only once");
            require(List.of("First writer","Second writer").contains(text(saved,"name","")),"winner is persisted");

            Path file=root.resolve("review.sql");Files.writeString(file,"SELECT 'before' FROM dual");
            var preview=a.dispatch("workspace.replacePreview",object("root",root.toString(),"search","before","replacement","after","caseSensitive",true,"excluded",List.of()));
            store.updateState(s->s.addProperty("lastWorkspace",other.toString()));
            refused(()->a.dispatch("workspace.projectRules.save",object("root",root.toString(),"revision",snapshot.get("revision"),"rules",left)));
            refused(()->a.dispatch("workspace.runs.save",object("root",root.toString(),"configuration",saved)));
            refused(()->a.dispatch("workspace.moveEntry",object("root",root.toString(),"path",file.toString(),"destination",root.resolve("moved.sql").toString())));
            refused(()->a.dispatch("workspace.worksetSave",object("root",root.toString(),"name","Stale","files",List.of())));
            var result=a.dispatch("workspace.replaceApply",object("root",root.toString(),"previewId",preview.getAsJsonObject("preview").get("id"),"selected",List.of(file.toString()),"excluded",List.of()));
            require(result.has("error"),"replacement from previous workspace is refused");
            require(Files.readString(file).equals("SELECT 'before' FROM dual"),"stale operations preserve original bytes");
            require(!Files.exists(root.resolve("moved.sql"))&&!Files.exists(other.resolve(".fbsdb")),"stale operations create nothing in either workspace");
            System.out.println("Passed competing project-rule/run revisions and stale-root save/move/workset/replacement checks.");
        } finally {
            try(var paths=Files.walk(directory)) { for(Path item:paths.sorted(java.util.Comparator.reverseOrder()).toList())Files.delete(item); }
        }
    }
}
