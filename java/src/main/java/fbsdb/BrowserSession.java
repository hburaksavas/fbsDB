package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import static fbsdb.Contract.*;

final class BrowserSession {
    private final ConnectionStore store;
    private final SourceFiles files;
    private final Workspace workspace;
    BrowserSession(){this(new ConnectionStore());}
    final String windowToken;
    final UUID clientId;
    BrowserSession(ConnectionStore store){this(store,null,UUID.randomUUID());}
    BrowserSession(ConnectionStore store,String token,UUID client){this.clientId=client;this.windowToken=token;this.store=store;this.workspace=new Workspace(store);this.files=new SourceFiles(store.path.getParent(),workspace);}
    private final Map<String,Integer> inFlight=new HashMap<>();
    private final Map<String,Integer> reads=new HashMap<>();
    private final Set<String> movedAway=new HashSet<>();
    private final Map<String, SqlTab> tabs = new ConcurrentHashMap<>();
    private final Map<String,OracleMetadata.Operation> metadataRequests=new ConcurrentHashMap<>();
    private volatile boolean closed;
    private long lastSeen = System.nanoTime();

    synchronized boolean touch(long now) {
        if (closed) return false;
        lastSeen = now;
        return true;
    }

    synchronized boolean expire(long now, long timeoutNanos) {
        if (closed || now - lastSeen < timeoutNanos) return false;
        closed = true;
        return true;
    }

    JsonArray handle(JsonObject message) {var collected=new JsonArray();var result=handle(message,collected::add);collected.addAll(result);return collected;}

    JsonArray handle(JsonObject message,java.util.function.Consumer<JsonObject> progress) {
        if(windowToken==null||!(message.get("tabId") instanceof JsonPrimitive tabId)||
            !(message.get("command") instanceof JsonPrimitive command)||command.getAsString().startsWith("window."))
            return dispatch(message,progress);
        String id=tabId.getAsString();
        var activity=isBackgroundRead(command.getAsString())?reads:inFlight;
        synchronized(this){
            if(movedAway.contains(id)){
                var replies=new JsonArray();
                var error=object("type","host.error","message","This tab has moved to another window.");
                tag(message,error);replies.add(error);return replies;
            }
            activity.merge(id,1,Integer::sum);
        }
        try{return dispatch(message,progress);}
        finally{synchronized(this){
            activity.compute(id,(k,n)->n==1?null:n-1);
            if(activity==reads)notifyAll();
        }}
    }

    // Reads the editor starts by itself: suggestions, the file change check, and the Git status and bind form of an opened file.
    private static boolean isBackgroundRead(String command) {
        return command.startsWith("completion.")||Set.of("workspace.git","workspace.binds.load","file.poll").contains(command);
    }

    // Background reads can still be running after SQL has completed.
    // Wait only for those reads, never for writes and never on the SWT thread.
    synchronized void awaitReads(List<String> ids) {
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        while(!closed&&ids.stream().noneMatch(inFlight::containsKey)&&ids.stream().anyMatch(reads::containsKey)){
            long remaining=deadline-System.nanoTime();
            if(remaining<=0)break;
            try{TimeUnit.NANOSECONDS.timedWait(this,remaining);}
            catch(InterruptedException interrupted){
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Tab transfer interrupted.");
            }
        }
    }

    // Moves are serialized by the SWT thread. Prevent commands and expiry from
    // acquiring either session until the destination accepts the documents.
    void transferTo(BrowserSession destination,List<String> ids,java.util.function.BooleanSupplier accept) {
        if(destination==this)throw new IllegalStateException("Choose another window.");
        synchronized(this){synchronized(destination){
            if(closed||destination.closed)throw new IllegalStateException("A window session has closed.");
            for(String id:ids){
                if(movedAway.contains(id))throw new IllegalStateException("This tab has already moved.");
                if(inFlight.containsKey(id)||destination.inFlight.containsKey(id)||
                    reads.containsKey(id)||destination.reads.containsKey(id))
                    throw new IllegalStateException("Wait for the tab's current operation to finish.");
                if(destination.tabs.containsKey(id)||destination.files.activePath(id)!=null)
                    throw new IllegalStateException("A tab with this ID already exists in the destination.");
            }
            if(!accept.getAsBoolean())throw new IllegalStateException("The destination could not accept the tabs.");
            for(String id:ids){
                SqlTab tab=tabs.remove(id);
                if(tab!=null)destination.tabs.put(id,tab);
                files.transferTo(id,destination.files);
                movedAway.add(id);
                destination.movedAway.remove(id);
            }
        }}
    }

    private JsonArray dispatch(JsonObject message,java.util.function.Consumer<JsonObject> progress) {
        java.util.function.Consumer<JsonObject> publish=reply->{tag(message,reply);progress.accept(reply);};
        var replies = new JsonArray();
        try {
            if (!touch(System.nanoTime())) throw new SQLException("The Java host session has closed. Reload and reconnect.");
            identity(message,"tabId");
            if ("ui.ready".equals(text(message,"type",""))) {
                replies.add(object("type","host.ready"));
                replies.add(profiles());
                replies.add(workspace.state());
            } else {
                command(message);
                String cmd = message.get("command").getAsString();
                String tabId = message.get("tabId").getAsString();
                JsonObject payload = message.getAsJsonObject("payload");
                JsonObject result;
                noteChange(message);
                if(cmd.equals("file.bindConnection")) {
                    var tab=tabs.get(tabId);var path=files.activePath(tabId);
                    if(tab==null||tab.connection==null||path==null)throw new IllegalArgumentException("Save and connect this workspace file before linking a profile.");
                    workspace.bind(path,tab.profileId);result=object("type","file.connectionBound","path",path.toString(),"profileId",tab.profileId);
                }else if(cmd.startsWith("file."))result=files.dispatch(tabId,cmd,payload);
                else if(cmd.startsWith("workspace.")) {
                    try{result=workspace.dispatch(cmd,payload);}catch(Exception e){result=object("type","workspace.error","message",e.getMessage());}
                }else result=switch (cmd) {
                    case "connection.list" -> profiles();
                    case "result.openUrl" -> {ResultLinks.open(text(payload,"url",""));yield null;}
                    case "window.close" -> {WindowsDesktop.closeWindow(windowToken);yield null;}
                    case "window.focus" -> {WindowsDesktop.focusWindow(windowToken,text(payload,"target",""));yield null;}
                    case "window.state" -> WindowsDesktop.windowList(this);
                    case "window.moveTab" -> WindowsDesktop.move(this,tabId,identity(message,"id"),payload);
                    case "window.closeCancelled" -> null;
                    case "system.locale" -> DesktopAppearance.locale();
                    case "ui.setTheme" -> {
                        var theme=WindowsDesktop.appearance(windowToken,cmd,payload);
                        // The next splash uses it; without it the splash keeps the previous colors.
                        if(!theme.has("error"))try{store.saveInterfaceTheme(text(theme,"theme","default"));}
                        catch(java.io.IOException e){DiagnosticLog.info("ui/theme","The theme for the next start was not saved: "+e.getMessage());}
                        yield theme;
                    }
                    case "ui.setZoom","ui.setTaskbarProgress","ui.requestAttention" ->
                        WindowsDesktop.appearance(windowToken,cmd,payload);
                    case "ui.logError" -> {DiagnosticLog.ui(payload);yield null;}
                    case "ui.openLogFolder" -> {java.nio.file.Files.createDirectories(DiagnosticLog.directory());new ProcessBuilder("explorer.exe",DiagnosticLog.directory().toString()).start();yield null;}
                    case "schema.cancel","completion.cancel" -> {var operation=metadataRequests.get(tabId+":"+text(payload,"requestId",""));if(operation!=null)operation.cancel();yield null;}
                    case "connection.test" -> testConnection(payload);
                    case "connection.save","connection.delete","connection.rename","connection.setGroup" -> {
                        JsonObject managed;
                        try {String profileId=store.manage(cmd,payload);replies.add(profiles());managed=object("type","connection.managed","operation",cmd,"profileId",profileId,"success",true);}
                        catch(Exception e){managed=object("type","connection.managed","operation",cmd,"success",false,"message",e.getMessage());}
                        yield managed;
                    }
                    case "connection.nls.save","connection.nls.test" -> {
                        try {
                            if(cmd.endsWith(".save")){String profileId=store.manage(cmd,payload);replies.add(profiles());yield object("type",cmd,"profileId",profileId,"success",true);}
                            var profile=store.profile(text(payload,"profileId",""));profile.add("nls",Nls.validate(payload.getAsJsonObject("overrides")));
                            var initial=new JsonObject();try(var db=store.connect(profile,payload,initial)){yield object("type",cmd,"profileId",profile.get("id"),"report",Nls.report(text(profile,"id",""),profile.getAsJsonObject("nls"),initial,db,true));}
                        }catch(Exception e){yield object("type",cmd,"error",e.getMessage());}
                    }
                    case "tns.add" -> {var file=WindowsDesktop.pickTns();if(file!=null)store.addTns(file);yield profiles();}
                    case "connection.organization" -> {
                        try{var organization=store.organize(payload);replies.add(profiles());yield object("type",cmd,"success",true,"organization",organization);}
                        catch(Exception e){yield object("type",cmd,"success",false,"message",e.getMessage());}
                    }
                    default -> {
                        SqlTab tab;
                        synchronized (this) {
                            if (closed) throw new SQLException("The Java host session has closed.");
                            tab = tabs.computeIfAbsent(tabId, ignored -> new SqlTab());
                        }
                        if (cmd.equals("sql.cancel")) {tab.tableImport.cancel();yield tab.cancel();}
                        // These read through their own session, so they work while the tab's session is busy or blocked.
                        if(cmd.startsWith("db."))yield tab.database.dispatch(cmd,payload,publish);
                        if(cmd.equals("import.cancel")){tab.tableImport.cancel();yield null;}
                        if(Set.of("import.open","import.preview","import.close").contains(cmd))yield tab.tableImport.prepare(cmd,payload);
                        if(Set.of("debug.continue","debug.stop","debug.values","debug.source","debug.evaluate","debug.setValue").contains(cmd))
                            yield tab.debugger.command(cmd,payload);
                        if(tab.debugger.armed()&&(cmd.startsWith("profile.")||cmd.equals("script.execute")))
                            throw new SQLException("Stop debugging first.");
                        if(cmd.equals("sql.stopApplyDml")){tab.stopApply=true;yield null;}
                        if(cmd.equals("result.cancelExport")){tab.export.cancel(tab);yield null;}
                        if(cmd.equals("script.sourceReviewed"))yield object("type","script.reviewAccepted","accepted",tab.script.approve(tab,payload));
                        if(cmd.equals("script.execute"))yield tab.script.run(tab,text(message,"id",""),payload,publish,()->!closed);
                        if(tab.script.running()&&cmd.equals("tab.close"))yield object("type","tab.closeFailed","message","Cancel the running script before closing this tab.","transactionPending",tab.pending);
                        guardScriptOperation(tab,cmd);
                        if(cmd.equals("schema.refresh"))yield objectList(tab,tabId+":"+text(message,"id",""),publish,false);
                        if(cmd.startsWith("schema.")||cmd.startsWith("completion.")) {
                            var operation=new OracleMetadata.Operation();String key=tabId+":"+text(message,"id","");metadataRequests.put(key,operation);
                            try {
                                synchronized(tab){if(closed)throw new SQLException("The Java host session has closed.");yield new OracleMetadata(tab,operation).dispatch(cmd,payload);}
                            }catch(SQLException e){
                                if(cmd.startsWith("completion."))yield object("type","completion.reply","epoch",payload.has("epoch")?payload.get("epoch"):0,"cancelled",operation.cancelled,"error",e.getMessage());
                                yield operation.cancelled?object("type","schema.cancelled"):object("type","schema.error","owner",payload.get("owner"),"tableName",payload.get("tableName"),"message",e.getMessage());
                            }finally{metadataRequests.remove(key,operation);}
                        }
                        synchronized (tab) {
                            if (closed) throw new SQLException("The browser session has closed.");
                            guardScriptOperation(tab,cmd);
                            if (cmd.equals("connection.connect")) {
                                tab.requireClean();
                                String profileId=text(payload,"profileId","");
                                var profile=store.acquire(profileId);var initial=new JsonObject();Connection next=null;
                                try {
                                    next=store.connect(profile,payload,initial);
                                    if(closed)throw new SQLException("The Java host session has closed.");
                                    store.remember(profile,payload);tab.close();cancelReads(tabId);
                                }catch(Exception e){if(next!=null)next.close();store.release(profileId);throw e;}
                                tab.connection=next;tab.profileId=profileId;tab.production="PROD".equals(text(profile,"environment","UNKNOWN"));tab.initialNls=initial;tab.configuredNls=profile.getAsJsonObject("nls").deepCopy();tab.releaseProfile=()->store.release(profileId);
                                tab.debugger.configure(store,profile,payload);
                                replies.add(profiles());
                                yield object("type","connection.connected","profile",profile);
                            }
                            if (cmd.equals("tab.close") || cmd.equals("connection.disconnect")) {
                                if (cmd.equals("tab.close") && tab.pending) yield object("type","tab.closeFailed",
                                        "message","Commit or roll back before closing.","transactionPending",true);
                                tab.requireClean();
                                tab.close();cancelReads(tabId);
                                if(cmd.equals("tab.close"))files.closed(tabId);
                                yield object("type",cmd.equals("tab.close") ? "tab.closed" : "connection.disconnected");
                            }
                            yield tab.dispatch(cmd,payload,publish);
                        }
                    }
                };
                if(result!=null&&cmd.equals("sql.execute")&&text(result,"type","").equals("sql.result"))result.addProperty("sqlVersion",SourceFiles.version(text(payload,"sql","").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                if(result!=null&&result.get("moves") instanceof JsonArray moves)SourceFiles.remapAll(moves);
                if (result != null) replies.add(result);
                if(result!=null&&Set.of("workspace.changed","workspace.operation").contains(text(result,"type","")))replies.add(workspace.state());
                if(result!=null&&"file.saved".equals(text(result,"type",""))) {
                    var tab=tabs.get(tabId);if(tab!=null&&tab.connection!=null){result.addProperty("profileId",tab.profileId);try{workspace.bind(java.nio.file.Path.of(text(result,"path","")),tab.profileId);}catch(Exception ignored){/* Saving outside a workspace is allowed; a mapping failure cannot undo a completed file write. */}}
                    try{replies.add(workspace.state());}catch(Exception e){replies.add(object("type","workspace.error","message",e.getMessage()));}
                }
                if(result!=null&&"connection.connected".equals(text(result,"type",""))) {
                    // The tab is usable from here on; the object list follows when Oracle has sent it.
                    var connected=tabs.get(tabId);
                    for(var ready:replies)publish.accept(ready.getAsJsonObject());
                    replies=new JsonArray();
                    publish.accept(object("type","schema.loading"));
                    if(connected!=null)replies.add(objectList(connected,tabId+":"+text(message,"id",""),publish,true));
                }
            }
        } catch (Exception e) {
            // Refused actions, missing files and Oracle errors are normal work and may name the user's objects; programming errors are not.
            if(e instanceof NullPointerException||e instanceof ClassCastException||e instanceof IndexOutOfBoundsException) {
                var stack=new java.io.StringWriter();e.printStackTrace(new java.io.PrintWriter(stack));
                DiagnosticLog.error(DiagnosticLog.directory(),"host/"+text(message,"command","message"),e.getClass().getName(),stack.toString());
            }
            var error = object("type","host.error","message",Objects.toString(e.getMessage(),"Command failed."));
            if (message.get("tabId") instanceof JsonPrimitive id && id.isString()) {
                var tab = tabs.get(id.getAsString());
                if (tab != null) {
                    if (e instanceof SQLException sql && tab.connectionLost(sql)) {
                        tab.discardConnection();
                        error.addProperty("connected",false);
                        error.addProperty("message","Connection lost; the operation and transaction outcome could not be confirmed. Reconnect before continuing. " + e.getMessage());
                    }
                    error.addProperty("transactionPending",e instanceof CommitOutcomeUnknownException?null:(Boolean)tab.pending);
                }
            }
            replies.add(error);
        }
        noteChange(message);
        for (var item : replies) {
            var reply = item.getAsJsonObject();
            tag(message,reply);
        }
        return replies;
    }

    private void cancelReads(String tabId) {
        metadataRequests.forEach((key,operation)->{if(key.startsWith(tabId+":"))try{operation.cancel();}catch(SQLException ignored){/* The read ends with its session. */}});
    }

    /**
     * Reading the names can take a minute on a large database, so it runs in a session of its own and does not hold the tab.
     * A connecting tab gets the last known list at once, and a new one only when that is older than a few minutes or DDL ran since.
     */
    private JsonObject objectList(SqlTab tab,String request,java.util.function.Consumer<JsonObject> publish,boolean reuse) {
        var operation=new OracleMetadata.Operation();metadataRequests.put(request,operation);
        java.util.concurrent.locks.ReentrantLock reading=null;
        try {
            Connection owner=tab.connection;String schema,list;
            if(owner==null)throw new SQLException("Connect this tab before loading Oracle metadata.");
            synchronized(tab){
                if(closed||tab.connection!=owner)return object("type","schema.cancelled");
                schema=new OracleMetadata(tab,operation).currentSchema();list=SchemaCache.key(tab);
            }
            if(reuse) {
                var known=store.schemas.find(list);
                if(known!=null){var reply=listed(known,list,schema,!known.current());if(known.current())return reply;publish.accept(reply);}
                var lock=store.schemas.reader(list);
                while(!lock.tryLock(200,TimeUnit.MILLISECONDS)){operation.check();if(closed||tab.connection!=owner)return object("type","schema.cancelled");}
                reading=lock;
                known=store.schemas.find(list);
                if(known!=null&&known.current())return listed(known,list,schema,false);
            }
            long readFrom=System.nanoTime();JsonObject result;Connection other=null;
            try{other=tab.debugger.openAnother();}
            catch(SQLException e){/* A session limit or a one-time password: read in the tab's session. */}
            if(other==null)synchronized(tab){
                if(tab.connection!=owner)return object("type","schema.cancelled");
                result=new OracleMetadata(tab,operation).schema();
            }else try(var own=other) {
                var reader=new SqlTab();reader.connection=own;reader.profileId=tab.profileId;
                result=new OracleMetadata(reader,operation).schema();
            }
            result.addProperty("schema",schema);
            // An incomplete list is shown but never replaces a complete one.
            if(result.get("message").isJsonNull()) {
                var saved=store.schemas.save(list,result.getAsJsonArray("objects"),readFrom);
                result.addProperty("listKey",list);result.addProperty("listVersion",saved.version());result.addProperty("listedAt",saved.listedAt());
            }
            return closed||tab.connection!=owner?object("type","schema.cancelled"):result;
        }catch(SQLException|java.io.IOException e){
            return operation.cancelled?object("type","schema.cancelled"):object("type","schema.error","message",e.getMessage());
        }catch(InterruptedException e){
            Thread.currentThread().interrupt();return object("type","schema.cancelled");
        }finally{if(reading!=null)reading.unlock();metadataRequests.remove(request,operation);}
    }
    private static JsonObject listed(SchemaCache.Entry known,String key,String schema,boolean refreshing)throws java.io.IOException {
        return object("type","schema.loaded","schema",schema,"objects",known.objects(),"listKey",key,"listVersion",known.version(),"listedAt",known.listedAt(),"refreshing",refreshing);
    }
    /** Called before and after a command: before for a session that is lost on the way, after for a list read meanwhile. */
    private void noteChange(JsonObject message) {
        String command=text(message,"command","");
        boolean mayChange=command.equals("sql.execute")?message.get("payload") instanceof JsonObject payload&&DDL.matcher(text(payload,"sql","")).find():Set.of("script.execute","import.run","debug.start").contains(command);
        var tab=mayChange?tabs.get(text(message,"tabId","")):null;
        if(tab!=null)store.schemas.changed(tab);
    }
    private static final java.util.regex.Pattern DDL=java.util.regex.Pattern.compile("\\b(?:CREATE|DROP|RENAME|ALTER)\\b",java.util.regex.Pattern.CASE_INSENSITIVE);

    private static void guardScriptOperation(SqlTab tab,String cmd)throws SQLException {
if(tab.script.running()&&!cmd.startsWith("schema.")&&!cmd.startsWith("completion.")&&!Set.of("source.review","session.context","session.nls","sql.readLob","sql.fetchNext","sql.closeResult").contains(cmd)&&!(tab.script.waiting()&&Set.of("transaction.commit","transaction.rollback").contains(cmd)))throw new SQLException("A script owns this SQL tab. Cancel it before starting another operation.");
    }

    private void tag(JsonObject message,JsonObject reply) {
        var owner=tabs.get(text(message,"tabId",""));if(owner!=null)reply.addProperty("autoCommit",owner.autoCommit);
        if(message.has("id"))reply.add("requestId",message.get("id"));
        if(message.has("tabId"))reply.add("tabId",message.get("tabId"));
    }

    private JsonObject profiles() throws java.io.IOException {return store.profiles();}

    private JsonObject testConnection(JsonObject data) {
        try {
            var profile=(!text(data,"method","").isEmpty()||!text(data,"alias","").isEmpty())?ConnectionStore.resolve(data,store.profiles().getAsJsonArray("aliases")):store.profile(text(data,"profileId",""));
            try(var db=store.connect(profile,data)) {
            return object("type","connection.managed","operation","connection.test","profileId",text(profile,"id",text(data,"profileId","")),"success",true);
            }
        } catch (Exception e) {
            return object("type","connection.managed","operation","connection.test","profileId","jdbc","success",false,"message",e.getMessage());
        }
    }

    void close() {
        if(windowToken!=null)WindowsDesktop.detach(this);
        List<SqlTab> owned;
        synchronized (this) {
            closed = true;
            owned = List.copyOf(tabs.values());
            tabs.clear();
        }
        files.dispose();
        for(String tabId:metadataRequests.keySet().stream().map(key->key.substring(0,key.lastIndexOf(':'))).distinct().toList())cancelReads(tabId);
        // Abort before taking the execution lock so a blocked JDBC call cannot hold up expiry.
        for (var tab : owned) {tab.script.cancel();tab.export.cancel(tab);tab.abort();}
        for (var tab : owned) synchronized (tab) {
            try { tab.close(); } catch (SQLException ignored) { }
        }
    }
}
