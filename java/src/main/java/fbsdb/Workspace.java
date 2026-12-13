package fbsdb;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import static fbsdb.Contract.*;

final class Workspace {
    private final ConnectionStore store;
    private Path root;
    private record Replacement(Path path,byte[] original,byte[] updated,String before,String after){}
    private record ReplacePlan(Path root,long created,List<Replacement> files){}
    private final Map<String,ReplacePlan> replacements=new HashMap<>();
    private JsonObject cachedRules;
    private static final Set<String> EXCLUDED=Set.of("bin","obj","node_modules");
    private static final Map<Path,Object> CONFIG_GATES=new java.util.concurrent.ConcurrentHashMap<>();
    interface CreationDialogs {
        Path parent(String title)throws Exception;
        String name(Path selectedParent)throws Exception;
    }
    private final CreationDialogs creationDialogs;
    Workspace(ConnectionStore store){
        this(store,new CreationDialogs(){
            public Path parent(String title)throws Exception{return WindowsDesktop.pickDirectory(title);}
            public String name(Path selectedParent)throws Exception{return WindowsDesktop.workspaceName(selectedParent);}
        });
    }
    Workspace(ConnectionStore store,CreationDialogs dialogs){this.store=store;this.creationDialogs=dialogs;}
    private void load()throws IOException {cachedRules=null;String path=text(store.state(),"lastWorkspace","");root=path.isBlank()?null:Path.of(path).toAbsolutePath().normalize();}
    private JsonObject config()throws IOException {
        if(root==null)return new JsonObject();Path file=settingsPath();
        if(!Files.exists(file))return new JsonObject();
        if(Files.size(file)>2*1024*1024)throw new IOException("Workspace settings exceed the 2 MB limit.");
        var config=JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        if(config.has("fbsdbSettingsVersion")&&(config.get("fbsdbSettingsVersion").getAsInt()<1||config.get("fbsdbSettingsVersion").getAsInt()>2))throw new IOException("Unsupported workspace settings version; the existing file was preserved.");
        return config;
    }
    private Path settingsPath()throws IOException {
        if(root==null)throw new IOException("Open a workspace first.");
        Path file=root.resolve(".fbsdb/workspace.json");
        for(Path item:List.of(file.getParent(),file))if(Files.exists(item,LinkOption.NOFOLLOW_LINKS)&&(Files.isSymbolicLink(item)||!item.toRealPath().startsWith(root.toRealPath())))throw new IOException("Linked workspace settings are not supported.");
        return file;
    }
    private JsonObject rules()throws IOException {
        if(cachedRules!=null)return cachedRules;
        var config=config();if(config.get("projectRules") instanceof JsonObject r){Contract.validateModel(r,"ProjectRules");if(r.get("version").getAsInt()!=1)throw new IOException("Unsupported project rules version.");cachedRules=r;return r;}
        cachedRules=defaultRules();return cachedRules;
    }
    static JsonObject defaultRules() {
        var associations=new JsonArray();String[] types={"SQL","PACKAGE","PACKAGE BODY","PROCEDURE","FUNCTION","TRIGGER"},extensions={".sql",".pks",".pkb",".prc",".fnc",".trg"};
        for(int i=0;i<types.length;i++)associations.add(object("extension",extensions[i],"type",types[i]));
        return object("version",1,"associations",associations,"packagePairs",List.of(),"testPatterns",List.of("tests/test_{name}.sql","tests/{name}.test.sql"),"project",object("areas",object("packages","packages","migrations","migrations","scripts","scripts","tests","tests"),"connectionIds",List.of(),"defaultConnectionId",null,"variables",List.of(),"run",object("timeoutSeconds",0,"pageSize",1000,"continueOnError",false)));
    }
    Path safe(Path path,boolean allowRoot)throws IOException {
        if(root==null||!Files.isDirectory(root))throw new IOException("Open an available workspace first.");
        path=path.toAbsolutePath().normalize();
        if(!path.startsWith(root)||!allowRoot&&path.equals(root))throw new IOException("The path is outside the active workspace.");
        Path existing=path;while(existing!=null&&!Files.exists(existing,LinkOption.NOFOLLOW_LINKS))existing=existing.getParent();
        if(existing==null||!existing.toRealPath().startsWith(root.toRealPath()))throw new IOException("Workspace links cannot leave the selected root.");
        for(Path ancestor=path;ancestor!=null&&!ancestor.equals(root);ancestor=ancestor.getParent())if(Files.exists(ancestor,LinkOption.NOFOLLOW_LINKS)&&(Files.isSymbolicLink(ancestor)||!ancestor.toRealPath().equals(root.toRealPath().resolve(root.relativize(ancestor)))))throw new IOException("Linked workspace paths are not supported.");
        Path relative=root.relativize(path);for(Path part:relative)if(part.toString().startsWith(".")||EXCLUDED.contains(part.toString()))throw new IOException("Hidden and generated workspace paths are excluded.");
        return path;
    }
    private boolean source(Path path)throws IOException {
        String name=path.getFileName().toString().toLowerCase(Locale.ROOT);
        for(var association:rules().getAsJsonArray("associations"))if(name.endsWith(text(association.getAsJsonObject(),"extension","").toLowerCase(Locale.ROOT)))return true;
        return false;
    }
    private JsonObject entry(Path path) {return object("path",path.toString(),"relativePath",root.relativize(path).toString().replace('\\','/'),"name",path.getFileName().toString(),"isDirectory",Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS));}
    private JsonArray children(Path path)throws IOException {
        var result=new JsonArray();path=safe(path,true);
        try(var stream=Files.list(path)) {
            for(Path file:stream.sorted(Comparator.<Path,Boolean>comparing(p->!Files.isDirectory(p,LinkOption.NOFOLLOW_LINKS)).thenComparing(p->p.getFileName().toString().toLowerCase(Locale.ROOT))).toList()) {
                try{safe(file,false);}catch(IOException ignored){continue;}
                if(Files.isSymbolicLink(file)||!Files.isDirectory(file,LinkOption.NOFOLLOW_LINKS)&&!source(file))continue;
                result.add(entry(file));
            }
        }
        return result;
    }
    private List<Path> sourcePaths()throws IOException {
        var result=new ArrayList<Path>();if(root==null||!Files.isDirectory(root))return result;
        var pending=new ArrayDeque<Path>();pending.add(root);var seen=new HashSet<Path>();
        while(!pending.isEmpty()&&result.size()<10000) {
            Path directory=pending.remove();if(!seen.add(directory.toRealPath()))continue;
            for(var value:children(directory)){var item=value.getAsJsonObject();Path path=Path.of(text(item,"path",""));if(item.get("isDirectory").getAsBoolean())pending.add(path);else result.add(path);}
        }
        result.sort(Comparator.comparing(Path::toString));return result;
    }
    synchronized JsonObject state()throws IOException {
        load();var entries=new JsonArray();var files=new JsonArray();String error=null;
        try{if(root!=null){entries=children(root);for(Path path:sourcePaths())files.add(entry(path));}}catch(IOException e){error=e.getMessage();}
        var app=store.state();var cfg=config();var catalog=new JsonArray();String displayName=root==null?"No workspace":root.getFileName().toString();
        if(app.get("workspaceCatalog") instanceof JsonArray registrations) {
            var sorted=new ArrayList<JsonObject>();for(var value:registrations)sorted.add(value.getAsJsonObject().deepCopy());
            sorted.sort(Comparator.<JsonObject,Boolean>comparing(v->!v.has("pinned")||!v.get("pinned").getAsBoolean()).thenComparing(v->text(v,"lastOpened",""),Comparator.reverseOrder()));
            for(var item:sorted){Path path=Path.of(text(item,"path",""));boolean active=root!=null&&root.equals(path.toAbsolutePath().normalize());item.addProperty("available",Files.isDirectory(path));item.addProperty("active",active);if(active)displayName=text(item,"name",displayName);catalog.add(item);}
        }
        return object("type","workspace.state","root",root==null?null:root.toString(),"name",displayName,"files",files,"entries",entries,"recent",app.has("recentWorkspaces")?app.get("recentWorkspaces"):new JsonArray(),"catalog",catalog,"projectRules",rules(),"fileConnections",cfg.get("fileConnections") instanceof JsonObject a?a:new JsonObject(),"error",error);
    }
    private void setRoot(Path selected)throws IOException {
        selected=selected.toAbsolutePath().normalize();if(!Files.isDirectory(selected))throw new IOException("Workspace folder unavailable.");
        String path=selected.toString();store.updateState(app->{
            var recent=app.get("recentWorkspaces") instanceof JsonArray a?a:new JsonArray();var next=new JsonArray();next.add(path);for(var item:recent)if(!item.getAsString().equalsIgnoreCase(path)&&next.size()<20)next.add(item);app.add("recentWorkspaces",next);
            var catalog=app.get("workspaceCatalog") instanceof JsonArray a?a:new JsonArray();boolean found=false;for(var item:catalog)if(text(item.getAsJsonObject(),"path","").equalsIgnoreCase(path)){item.getAsJsonObject().addProperty("lastOpened",java.time.Instant.now().toString());found=true;}
            if(!found)catalog.add(object("id",UUID.randomUUID().toString(),"path",path,"name",Path.of(path).getFileName().toString(),"description","","pinned",false,"lastOpened",java.time.Instant.now().toString()));app.add("workspaceCatalog",catalog);app.addProperty("lastWorkspace",path);
        });root=selected;
    }
    synchronized String connection(Path path)throws IOException {
        load();if(root==null)return null;
        try{safe(path,false);}catch(IOException e){return null;}
        var config=config();return config.get("fileConnections") instanceof JsonObject map?text(map,path.toAbsolutePath().normalize().toString(),null):null;
    }
    synchronized void bind(Path path,String profileId)throws IOException {
        load();safe(path,false);synchronized(CONFIG_GATES.computeIfAbsent(settingsPath(),p->new Object())){var config=config();var mappings=config.get("fileConnections") instanceof JsonObject a?a:new JsonObject();mappings.addProperty(path.toAbsolutePath().normalize().toString(),profileId);config.add("fileConnections",mappings);ConnectionStore.atomicWrite(settingsPath(),config.toString().getBytes(StandardCharsets.UTF_8));}
    }
    synchronized JsonObject dispatch(String command,JsonObject data)throws Exception {
        load();
        if(command.startsWith("workspace.git")) {
            try {
                if(root==null)throw new IOException("Open a workspace first.");
                if(data.has("root")&&!root.equals(Path.of(text(data,"root","")).toAbsolutePath().normalize()))throw new IOException("Workspace changed; refresh Git before continuing.");
                synchronized(CONFIG_GATES.computeIfAbsent(root.resolve(".git"),p->new Object())) {
                    if(command.equals("workspace.git"))return object("type",command,"state",gitState());
                    if(command.equals("workspace.gitDiff")) {
                        Path file=safe(Path.of(text(data,"path","")),false);if(!source(file))throw new IOException("Choose a workspace source file.");
                        var staged=git(15,"diff","--cached","--no-ext-diff","--no-textconv","--",root.relativize(file).toString());var unstaged=git(15,"diff","--no-ext-diff","--no-textconv","--",root.relativize(file).toString());
                        var combined=git(15,"diff","--no-ext-diff","--no-textconv","HEAD","--",root.relativize(file).toString());String all=combined.code==0?combined.text:staged.text+unstaged.text;
                        if(all.isBlank()&&Files.exists(file)&&git(15,"ls-files","--error-unmatch","--",root.relativize(file).toString()).code!=0){if(Files.size(file)>2*1024*1024)throw new IOException("SQL file exceeds the diff limit.");String content=text(SourceFiles.read(file),"content","");all="@@ untracked source @@\n+"+content.replace("\n","\n+");unstaged=new GitResult(0,all);}
                        var log=git(15,"log","-1","--format=%h%n%an%n%aI%n%s","--",root.relativize(file).toString());
                        return object("type",command,"diff",object("path",file.toString(),"diff",all,"staged",staged.code==0?staged.text:"","unstaged",unstaged.code==0?unstaged.text:"","commit",log.code==0?log.text:"No commit for this SQL file."));
                    }
                    if(command.equals("workspace.gitStage")||command.equals("workspace.gitUnstage")) {
                        var paths=data.getAsJsonArray("paths");if(paths.isEmpty())throw new IOException("Choose at least one source file.");var args=new ArrayList<String>();
                        boolean stage=command.equals("workspace.gitStage"),head=git(15,"rev-parse","--verify","HEAD").code==0;
                        args.add(stage?"add":head?"reset":"rm");if(stage)args.add("-A");else if(head)args.add("HEAD");else{args.add("--cached");args.add("--ignore-unmatch");}args.add("--");
                        for(var value:paths){Path path=safe(Path.of(value.getAsString()),false);if(!source(path))throw new IOException("Only workspace source files can be staged here.");args.add(root.relativize(path).toString());}
                        var result=git(15,args.toArray(String[]::new));if(result.code!=0)throw new IOException(result.text);
                        return object("type",command,"state",gitState());
                    }
                    if(command.equals("workspace.gitCommit")) {
                        String message=text(data,"message","").strip();if(message.isEmpty()||message.length()>16000||message.indexOf('\0')>=0)throw new IOException("Enter a valid commit message.");
                        if(git(15,"diff","--cached","--quiet").code==0)throw new IOException("Nothing is staged to commit.");
                        var committed=git(120,"commit","-m",message);if(committed.code!=0)throw new IOException(committed.text);
                        var log=git(15,"log","-1","--format=%h%n%s");String[] lines=log.text.strip().split("\\R",2);
                        return object("type",command,"commit",object("hash",lines[0],"subject",lines.length>1?lines[1]:""),"state",gitState());
                    }
                    throw new IOException("Unsupported Git operation.");
                }
            }catch(Exception e){return object("type",command,"error",e.getMessage());}
        }
        switch(command) {
            case "workspace.update","workspace.forget","workspace.relocate" -> {
                String id=text(data,"id","");
                if(command.equals("workspace.update")&&(text(data,"name","").isBlank()||text(data,"name","").length()>100||text(data,"description","").length()>1000))throw new IOException("Enter a name up to 100 characters and a description up to 1000 characters.");
                if(command.equals("workspace.relocate")&&(!data.has("confirmed")||!data.get("confirmed").getAsBoolean()))throw new IOException("Confirm the workspace location first.");
                Path target=command.equals("workspace.relocate")?Path.of(text(data,"path","")).toAbsolutePath().normalize():null;
                if(target!=null&&!Files.isDirectory(target))throw new IOException("The selected folder is unavailable.");
                synchronized(store.gate) {
                    var app=store.state();var catalog=app.get("workspaceCatalog") instanceof JsonArray a?a.deepCopy():new JsonArray();JsonObject selected=null;
                    for(var value:catalog)if(text(value.getAsJsonObject(),"id","").equals(id))selected=value.getAsJsonObject();
                    if(selected==null)throw new IOException("Workspace registration no longer exists.");
                    if(target!=null)for(var value:catalog)if(value!=selected&&text(value.getAsJsonObject(),"path","").equalsIgnoreCase(target.toString()))throw new IOException("This folder is already registered.");
                    String oldPath=text(selected,"path","");
                    boolean active=root!=null&&root.toString().equalsIgnoreCase(oldPath);
                    if(command.equals("workspace.update")){selected.addProperty("name",text(data,"name","").strip());selected.addProperty("description",text(data,"description","").strip());selected.addProperty("pinned",data.get("pinned").getAsBoolean());}
                    else if(target!=null)selected.addProperty("path",target.toString());else catalog.remove(selected);
                    var recent=new JsonArray();var sorted=new ArrayList<JsonObject>();for(var value:catalog)sorted.add(value.getAsJsonObject());sorted.sort(Comparator.comparing(v->text(v,"lastOpened",""),Comparator.reverseOrder()));for(var item:sorted)if(recent.size()<10)recent.add(item.get("path"));
                    store.updateState(settings->{settings.add("workspaceCatalog",catalog);settings.add("recentWorkspaces",recent);if(active&&!command.equals("workspace.update")){if(target==null)settings.remove("lastWorkspace");else settings.addProperty("lastWorkspace",target.toString());}});
                }
                return object("type","workspace.operation");
            }
            case "workspace.replacePreview","workspace.replaceApply" -> {
                try {
                    ensureRoot(data);var excluded=new HashSet<Path>();for(var value:data.getAsJsonArray("excluded"))excluded.add(Path.of(value.getAsString()).toAbsolutePath().normalize());
                    if(command.equals("workspace.replacePreview")) {
                        String search=text(data,"search",""),replacement=text(data,"replacement","");if(search.isEmpty())throw new IOException("Enter literal text to find.");if(search.length()>200000||replacement.length()>200000)throw new IOException("Replacement text exceeds the preview limit.");
                        var pattern=java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(search),data.get("caseSensitive").getAsBoolean()?0:java.util.regex.Pattern.CASE_INSENSITIVE|java.util.regex.Pattern.UNICODE_CASE);var files=new ArrayList<Replacement>();var preview=new JsonArray();var skipped=new JsonArray();long scanned=0;String scope=text(data,"scope","");Path folder=scope.isBlank()?root:safe(Path.of(scope).isAbsolute()?Path.of(scope):root.resolve(scope),true);
                        for(Path path:sourcePaths()) {
                            if(!path.startsWith(folder))continue;String relative=root.relativize(path).toString().replace('\\','/');
                            if(excluded.contains(path)){skipped.add(relative+": unsaved editor changes");continue;}
                            try{long size=Files.size(path);if(size>2*1024*1024||scanned+size>20*1024*1024||preview.size()>=100){skipped.add(relative+": preview size limit");continue;}scanned+=size;byte[] original=Files.readAllBytes(path);String before=SourceFiles.decode(original);var matcher=pattern.matcher(before);var after=new StringBuilder();while(matcher.find()){matcher.appendReplacement(after,java.util.regex.Matcher.quoteReplacement(replacement));if(after.length()>2*1024*1024)throw new IOException("Replacement exceeds the file size limit.");}matcher.appendTail(after);if(after.length()>2*1024*1024)throw new IOException("Replacement exceeds the file size limit.");String updated=after.toString();if(updated.equals(before))continue;byte[] encoded=encodeLike(original,updated);if(encoded.length>2*1024*1024)throw new IOException("Replacement exceeds the file size limit.");files.add(new Replacement(path,original,encoded,before,updated));preview.add(object("path",path.toString(),"relativePath",relative,"before",before,"after",updated));}catch(IOException e){skipped.add(relative+": "+e.getMessage());}
                        }
                        replacements.clear();String id=UUID.randomUUID().toString().replace("-","");replacements.put(id,new ReplacePlan(root,System.nanoTime(),files));return object("type",command,"preview",object("id",id,"files",preview,"skipped",skipped));
                    }
                    var plan=replacements.remove(text(data,"previewId",""));if(plan==null||!plan.root.equals(root)||System.nanoTime()-plan.created>java.util.concurrent.TimeUnit.MINUTES.toNanos(10))throw new IOException("Replace preview expired; preview again.");
                    var selected=new HashSet<Path>();for(var value:data.getAsJsonArray("selected"))selected.add(Path.of(value.getAsString()).toAbsolutePath().normalize());var applied=new JsonArray();var skipped=new JsonArray();
                    for(var file:plan.files)if(selected.contains(file.path))try {
                        safe(file.path,false);if(excluded.contains(file.path))throw new IOException("File now has unsaved editor changes.");
                        ReviewedReplacement.apply(file.path,file.original,file.updated);
                        applied.add(object("path",file.path.toString(),"content",file.after,"diskVersion",SourceFiles.version(file.updated)));
                    }catch(IOException e){skipped.add(file.path+": "+e.getMessage());}
                    return object("type",command,"result",object("applied",applied,"skipped",skipped));
                }catch(Exception e){return object("type",command,"error",e.getMessage());}
            }
            case "workspace.moveEntry","workspace.moveEntries" -> {
                ensureRoot(data);var moves=new JsonArray();
                if(command.equals("workspace.moveEntry")){Path from=safe(Path.of(text(data,"path","")),false),to=safe(Path.of(text(data,"destination","")),false);moves.add(object("source",from.toString(),"destination",to.toString()));}
                else {var selection=selection(data.getAsJsonArray("paths"));Path folder=safe(Path.of(text(data,"destination","")),true);if(!Files.isDirectory(folder))throw new IOException("The destination folder is unavailable.");for(Path from:selection)moves.add(object("source",from.toString(),"destination",safe(folder.resolve(from.getFileName()),false).toString()));}
                synchronized(CONFIG_GATES.computeIfAbsent(settingsPath(),p->new Object())) {
                    var cfg=config();var destinations=new HashSet<Path>();
                    for(var value:moves){var move=value.getAsJsonObject();Path from=Path.of(text(move,"source","")),to=Path.of(text(move,"destination",""));if(!Files.exists(from)||to.startsWith(from)||!Files.isDirectory(to.getParent())||Files.exists(to)||!destinations.add(to)||!Files.isDirectory(from)&&!source(to))throw new IOException("Choose an available source and a new, supported destination outside the selected items. Nothing was moved.");}
                    remapReferences(cfg,moves);var completed=new ArrayList<JsonObject>();
                    try{for(var value:moves){var move=value.getAsJsonObject();Files.move(Path.of(text(move,"source","")),Path.of(text(move,"destination","")));completed.add(move);}if(cfg.has("fileConnections")||cfg.has("worksets"))ConnectionStore.atomicWrite(settingsPath(),cfg.toString().getBytes(StandardCharsets.UTF_8));}
                    catch(Exception failure){Collections.reverse(completed);for(var move:completed)try{Files.move(Path.of(text(move,"destination","")),Path.of(text(move,"source","")));}catch(Exception rollback){failure.addSuppressed(rollback);}throw failure;}
                }
                return object("type","workspace.changed","root",root.toString(),"moves",moves);
            }
            case "workspace.duplicateEntry" -> {
                ensureRoot(data);Path from=safe(Path.of(text(data,"path","")),false);String name=text(data,"name","");validateName(name);Path to=safe(from.getParent().resolve(name),false);
                if(!source(from)||!source(to)||!Files.isRegularFile(from)||Files.size(from)>SourceFiles.MAX_BYTES)throw new IOException("Choose a supported source file within the editor size limit.");Files.copy(from,to);return object("type","workspace.changed","root",root.toString(),"entry",entry(to));
            }
            case "workspace.recycleEntry","workspace.recycleEntries" -> {
                ensureRoot(data);if(!data.has("confirmed")||!data.get("confirmed").getAsBoolean())throw new IOException("Confirm moving selected items to the Recycle Bin first.");
                var paths=command.equals("workspace.recycleEntry")?selection(new Gson().toJsonTree(List.of(text(data,"path",""))).getAsJsonArray()):selection(data.getAsJsonArray("paths"));
                synchronized(CONFIG_GATES.computeIfAbsent(settingsPath(),p->new Object())) {
                    var cfg=config();if(cfg.has("fileConnections")&&!cfg.get("fileConnections").isJsonObject())throw new IOException("Invalid workspace connection references. Nothing was recycled.");
                    for(Path path:paths){if(SourceFiles.openedUnder(path))throw new IOException("Close all SQL tabs in the selected items first. Nothing was recycled.");try(var walk=Files.walk(path)){for(Path nested:walk.toList())if(Files.isSymbolicLink(nested)||!nested.toRealPath().equals(root.toRealPath().resolve(root.relativize(nested))))throw new IOException("Linked items cannot be recycled here.");}}
                    var removed=new JsonArray();String error=null;
                    for(Path path:paths)try{com.sun.jna.platform.FileUtils.getInstance().moveToTrash(new File[]{path.toFile()});removed.add(path.toString());if(cfg.get("fileConnections") instanceof JsonObject mappings){for(String key:new ArrayList<>(mappings.keySet()))if(Path.of(key).startsWith(path))mappings.remove(key);ConnectionStore.atomicWrite(settingsPath(),cfg.toString().getBytes(StandardCharsets.UTF_8));}}catch(Exception e){error=e.getMessage();break;}
                    return object("type","workspace.changed","root",root.toString(),"removedPaths",removed,"error",error);
                }
            }
            case "workspace.reveal" -> {
                Path path=Path.of(text(data,"path","")).toAbsolutePath().normalize();boolean registered=false;var app=store.state();if(app.get("workspaceCatalog") instanceof JsonArray catalog)for(var value:catalog)if(text(value.getAsJsonObject(),"path","").equalsIgnoreCase(path.toString()))registered=true;
                if(!registered)safe(path,true);if(!Files.exists(path))throw new IOException("The location is unavailable.");if(!System.getProperty("os.name").startsWith("Windows"))throw new IOException("Reveal requires Windows.");new ProcessBuilder("explorer.exe",Files.isDirectory(path)?path.toString():"/select,"+path).start();return object("type","workspace.operation");
            }
            case "workspace.runs.list","workspace.runs.save" -> {
                if(root==null||!root.equals(Path.of(text(data,"root","")).toAbsolutePath().normalize()))throw new IOException("The workspace changed. Reopen run configurations.");
                if(command.endsWith(".list"))return object("type",command,"root",root.toString(),"catalog",RunConfigurations.list(root));
                return object("type","workspace.runs.saved","root",root.toString(),"configuration",RunConfigurations.save(root,data.getAsJsonObject("configuration")));
            }
            case "workspace.worksets","workspace.worksetSave","workspace.worksetDelete","workspace.worksetOpen" -> {
                if(root!=null)ensureRoot(data);
                if(root==null){if(command.equals("workspace.worksets"))return object("type","workspace.worksets","root",null,"worksets",List.of());throw new IOException("Open a workspace first.");}
                synchronized(CONFIG_GATES.computeIfAbsent(settingsPath(),p->new Object())) {
                    var cfg=config();var sets=cfg.get("worksets") instanceof JsonArray a?a:new JsonArray();String id=text(data,"id",null);JsonObject existing=null;
                    for(var value:sets)if(text(value.getAsJsonObject(),"id","").equals(id))existing=value.getAsJsonObject();
                    if(command.equals("workspace.worksetSave")) {
                        String name=text(data,"name","").strip();if(name.isBlank()||name.length()>80)throw new IOException("Enter a workset name up to 80 characters.");
                        if(id!=null&&existing==null)throw new IOException("The workset no longer exists.");
                        for(var value:sets)if(value!=existing&&text(value.getAsJsonObject(),"name","").equalsIgnoreCase(name))throw new IOException("A workset with this name already exists.");
                        if(existing==null&&sets.size()>=50)throw new IOException("A workspace supports up to 50 worksets.");
                        var selected=data.get("files") instanceof JsonArray a?a:existing==null?new JsonArray():existing.getAsJsonArray("files");
                        if(selected.isEmpty()||selected.size()>100)throw new IOException("Save between 1 and 100 SQL files in a workset.");
                        var normalized=new JsonArray();var seen=new HashSet<String>();
                        for(var value:selected){var item=value.getAsJsonObject();String relative=relativeSource(text(item,"path",""));if(seen.add(relative.toLowerCase(Locale.ROOT)))normalized.add(object("path",relative,"line",Math.clamp(item.get("line").getAsInt(),1,1000000),"column",Math.clamp(item.get("column").getAsInt(),1,1000000)));}
                        String active=text(data.has("files")?data:existing==null?new JsonObject():existing,"activePath",null);if(active!=null){active=relativeSource(active);if(!seen.contains(active.toLowerCase(Locale.ROOT)))active=null;}
                        if(existing!=null)sets.remove(existing);sets.add(object("id",id==null?UUID.randomUUID().toString().replace("-",""):id,"name",name,"files",normalized,"activePath",active));
                        cfg.add("worksets",sets);ConnectionStore.atomicWrite(settingsPath(),cfg.toString().getBytes(StandardCharsets.UTF_8));
                    } else if(command.equals("workspace.worksetDelete")){if(existing!=null)sets.remove(existing);cfg.add("worksets",sets);ConnectionStore.atomicWrite(settingsPath(),cfg.toString().getBytes(StandardCharsets.UTF_8));}
                    else if(command.equals("workspace.worksetOpen")) {
                        if(existing==null)throw new IOException("The workset no longer exists.");var opened=new JsonArray();var skipped=new JsonArray();long size=0;
                        for(var value:existing.getAsJsonArray("files")){var item=value.getAsJsonObject();String relative=text(item,"path","");Path path=root.resolve(relativeSource(relative));var snapshot=SourceFiles.read(path);size+=text(snapshot,"content","").length()*2L;if(snapshot.has("error")||snapshot.get("missing").getAsBoolean()||size>20*1024*1024){skipped.add(relative+": "+text(snapshot,"error",snapshot.get("missing").getAsBoolean()?"File missing":"Workset size limit"));continue;}opened.add(object("path",path.toString(),"content",snapshot.get("content"),"diskVersion",snapshot.get("version"),"fileName",path.getFileName().toString(),"profileId",connection(path),"line",item.get("line"),"column",item.get("column")));}
                        return object("type","workspace.worksetOpened","root",root.toString(),"workset",existing,"files",opened,"skipped",skipped);
                    }
                    return object("type","workspace.worksets","root",root.toString(),"worksets",sets);
                }
            }
            case "workspace.create" -> {
                String template=text(data,"template","blank");if(!Set.of("blank","oracle-package","migrations").contains(template))throw new IOException("Unknown workspace template.");
                Path parent=creationDialogs.parent("Choose parent folder for new workspace");if(parent==null)return state();
                String name=creationDialogs.name(parent);if(name==null)return state();
                String error=WorkspaceTemplates.folderNameError(name);
                if(!error.isEmpty())throw new IOException(error);
                Path target=parent.resolve(name);WorkspaceTemplates.create(target,template,defaultRules());setRoot(target);return state();
            }
            case "workspace.open" -> {Path selected=WindowsDesktop.pickDirectory("Open Oracle workspace");if(selected!=null)setRoot(selected);return state();}
            case "workspace.openRecent" -> {String path=text(data,"path","");boolean known=false;var app=store.state();if(app.get("recentWorkspaces") instanceof JsonArray a)for(var value:a)if(value.getAsString().equalsIgnoreCase(path))known=true;if(!known)throw new IOException("Choose a registered recent workspace.");setRoot(Path.of(path));return state();}
            case "workspace.close" -> {store.updateState(app->app.remove("lastWorkspace"));root=null;return state();}
            case "workspace.refresh" -> {return state();}
            case "workspace.pickLocation" -> {Path path=WindowsDesktop.pickDirectory("Choose workspace location");return object("type","workspace.location","path",path==null?null:path.toString());}
            case "workspace.children" -> {Path path=safe(Path.of(text(data,"path","")),true);return object("type","workspace.children","root",root.toString(),"path",path.toString(),"entries",children(path));}
            case "workspace.createEntry","workspace.createFile" -> {
                if(root==null)throw new IOException("Open a workspace before creating source files.");
                boolean directory=command.equals("workspace.createEntry")&&data.get("directory").getAsBoolean();
                Path path;
                if(command.equals("workspace.createFile")){String relative=text(data,"relativePath","").replace('\\','/');if(relative.isBlank()||Path.of(relative).isAbsolute()||Arrays.stream(relative.split("/",-1)).anyMatch(p->p.isEmpty()||p.equals(".")||p.equals("..")))throw new IOException("Use a path relative to the workspace.");path=safe(root.resolve(relative),false);}
                else {String name=text(data,"name","");if(name.isBlank()||name.matches(".*[<>:\"/\\\\|?*\\p{Cntrl}].*")||name.endsWith(".")||name.endsWith(" ")||name.equals(".."))throw new IOException("Invalid file or directory name.");path=safe(safe(Path.of(text(data,"parent","")),true).resolve(name),false);}
                if(Files.exists(path))throw new IOException("An item with this name already exists.");
                if(directory)Files.createDirectory(path);else{if(!source(path))throw new IOException("Use an extension associated in Project rules.");String content=text(data,"content","");if(content.length()>200000)throw new IOException("Generated content exceeds the discovery limit.");Files.createDirectories(path.getParent());Files.writeString(path,content,StandardOpenOption.CREATE_NEW);}
                return object("type","workspace.changed","root",root.toString(),"entry",entry(path));
            }
            case "workspace.search" -> {
                String query=text(data,"query","");var matches=new JsonArray();boolean truncated=false;long bytes=0;int count=0;
                if(!query.isBlank())for(Path path:sourcePaths()) {
                    String scope=text(data,"scope","");if(!scope.isBlank()){Path scoped=safe(Path.of(scope).isAbsolute()?Path.of(scope):root.resolve(scope),true);if(!path.startsWith(scoped))continue;}
                    if(++count>5000){truncated=true;break;}if(Files.size(path)>2*1024*1024){truncated=true;continue;}var snapshot=SourceFiles.read(path);if(snapshot.has("error")){truncated=true;continue;}String content=text(snapshot,"content","");bytes+=content.length()*2L;if(bytes>256L*1024*1024){truncated=true;break;}
                    String[] lines=content.split("\\R",-1);for(int i=0;i<lines.length;i++)if(lines[i].toLowerCase(Locale.ROOT).contains(query.toLowerCase(Locale.ROOT))){matches.add(object("path",path.toString(),"relativePath",root.relativize(path).toString().replace('\\','/'),"lineNumber",i+1,"lineText",lines[i]));if(matches.size()>=300){truncated=true;break;}}if(truncated)break;
                }
                return object("type","workspace.searchResults","results",matches,"truncated",truncated);
            }
            case "workspace.sources" -> {
                if(root==null||!root.equals(Path.of(text(data,"root","")).toAbsolutePath().normalize()))throw new IOException("Workspace changed; reload source discovery.");
                var files=new JsonArray();var skipped=new JsonArray();var paths=sourcePaths();boolean truncated=paths.size()>300;long bytes=0;
                for(Path file:paths.subList(0,Math.min(300,paths.size()))) {
                    if(Files.size(file)>1024*1024){skipped.add(root.relativize(file)+": exceeds the 1 MB discovery limit.");continue;}
                    var snapshot=SourceFiles.read(file);if(snapshot.has("error")||snapshot.get("missing").getAsBoolean()){skipped.add(file.getFileName()+": unavailable.");continue;}
                    String content=text(snapshot,"content","");bytes+=content.getBytes(StandardCharsets.UTF_8).length;if(bytes>8*1024*1024){truncated=true;break;}
                    files.add(object("path",file.toString(),"name",file.getFileName().toString(),"content",content,"connectionProfileId",connection(file)));
                }
                return object("type","workspace.sources","sources",object("root",root.toString(),"files",files,"skipped",skipped,"truncated",truncated));
            }
            case "workspace.projectRules","workspace.projectRules.save" -> {
                if(root==null||!root.equals(Path.of(text(data,"root","")).toAbsolutePath().normalize()))throw new IOException("Workspace changed; reopen project rules.");
                synchronized(CONFIG_GATES.computeIfAbsent(settingsPath(),p->new Object())) {
                    cachedRules=null;var current=rules();String revision=SourceFiles.version(current.toString().getBytes(StandardCharsets.UTF_8));
                    if(command.endsWith(".save")) {
                        if(!revision.equals(text(data,"revision","")))throw new IOException("Project rules changed on disk. Reopen the dialog before saving.");
                        var next=data.getAsJsonObject("rules");Contract.validateModel(next,"ProjectRules");
                        if(next.get("version").getAsInt()!=1)throw new IOException("Unsupported project rules version.");
                        for(var association:next.getAsJsonArray("associations"))if(!text(association.getAsJsonObject(),"extension","").matches("\\.[A-Za-z0-9_]{1,16}"))throw new IOException("Invalid source extension.");
                        var config=config();config.add("projectRules",next.deepCopy());ConnectionStore.atomicWrite(settingsPath(),config.toString().getBytes(StandardCharsets.UTF_8));cachedRules=next.deepCopy();current=cachedRules;revision=SourceFiles.version(current.toString().getBytes(StandardCharsets.UTF_8));
                    }
                    return object("type","workspace.projectRules","root",root.toString(),"snapshot",object("rules",current,"revision",revision));
                }
            }
            case "workspace.binds.load","workspace.binds.save" -> {
                Path source=safe(Path.of(text(data,"path","")),false);String key=root.relativize(source).toString().replace('\\','/').toLowerCase(Locale.ROOT);
                Path folder=settingsPath().getParent().resolve("binds");
                if(Files.exists(folder,LinkOption.NOFOLLOW_LINKS)&&(Files.isSymbolicLink(folder)||!folder.toRealPath().startsWith(root.toRealPath())))throw new IOException("Linked bind form folders are not supported.");
                Path file=folder.resolve(SourceFiles.version(key.getBytes(StandardCharsets.UTF_8)).substring(0,32).toLowerCase(Locale.ROOT)+".json");
                if(Files.isSymbolicLink(file))throw new IOException("Linked bind form files are not supported.");
                var definitions=new JsonArray();
                if(command.endsWith(".save"))definitions=normalizeBinds(data.getAsJsonArray("definitions"));
                else if(Files.isRegularFile(file)&&Files.size(file)<=512*1024) {
                    try{var document=JsonParser.parseString(Files.readString(file)).getAsJsonObject();if(document.get("version").getAsInt()==1&&key.equals(text(document,"path","")))definitions=normalizeBinds(document.getAsJsonArray("definitions"));}catch(RuntimeException ignored){/* Invalid shared forms fall back to the renderer's local definitions. */}
                }
                if(command.endsWith(".save")) {
                    if(definitions.isEmpty())Files.deleteIfExists(file);else ConnectionStore.atomicWrite(file,object("version",1,"path",key,"definitions",definitions).toString().getBytes(StandardCharsets.UTF_8));
                }
                return object("type","workspace.binds","path",source.toString(),"operation",command.endsWith(".save")?"save":"load","definitions",definitions);
            }
            default -> throw new IOException(command+" is unavailable in the Java preview.");
        }
    }
    private static byte[] encodeLike(byte[] original,String content) {
        java.nio.charset.Charset charset=StandardCharsets.UTF_8;int bom=0;
        if(original.length>=4&&original[0]==-1&&original[1]==-2&&original[2]==0&&original[3]==0){charset=java.nio.charset.Charset.forName("UTF-32LE");bom=4;}
        else if(original.length>=4&&original[0]==0&&original[1]==0&&original[2]==-2&&original[3]==-1){charset=java.nio.charset.Charset.forName("UTF-32BE");bom=4;}
        else if(original.length>=3&&original[0]==-17&&original[1]==-69&&original[2]==-65)bom=3;
        else if(original.length>=2&&original[0]==-1&&original[1]==-2){charset=java.nio.charset.StandardCharsets.UTF_16LE;bom=2;}
        else if(original.length>=2&&original[0]==-2&&original[1]==-1){charset=java.nio.charset.StandardCharsets.UTF_16BE;bom=2;}
        byte[] text=content.getBytes(charset),result=Arrays.copyOf(original,bom+text.length);System.arraycopy(text,0,result,bom,text.length);return result;
    }
    private void ensureRoot(JsonObject data)throws IOException {if(root==null||data.has("root")&&!root.equals(Path.of(text(data,"root","")).toAbsolutePath().normalize()))throw new IOException("The workspace changed. Refresh before continuing.");}
    private static void validateName(String name)throws IOException {if(name.isBlank()||name.matches(".*[<>:\"/\\\\|?*\\p{Cntrl}].*")||name.endsWith(".")||name.endsWith(" ")||name.equals("..")||name.equals("."))throw new IOException("Enter a valid file or folder name.");}
    private List<Path> selection(JsonArray input)throws IOException {if(input==null||input.isEmpty()||input.size()>200)throw new IOException("Select between 1 and 200 items.");var result=new LinkedHashSet<Path>();for(var item:input){Path path=safe(Path.of(item.getAsString()),false);if(!Files.exists(path))throw new IOException("An item no longer exists.");result.add(path);}return result.stream().filter(path->result.stream().noneMatch(parent->!path.equals(parent)&&path.startsWith(parent))).toList();}
    private Path remap(Path path,JsonArray moves){for(var value:moves){var move=value.getAsJsonObject();Path from=Path.of(text(move,"source",""));if(path.startsWith(from))return Path.of(text(move,"destination","")).resolve(from.relativize(path));}return path;}
    private void remapReferences(JsonObject cfg,JsonArray moves) {
        if(cfg.get("fileConnections") instanceof JsonObject mappings){var next=new JsonObject();for(var item:mappings.entrySet())next.add(remap(Path.of(item.getKey()),moves).toString(),item.getValue());cfg.add("fileConnections",next);}
        if(cfg.get("worksets") instanceof JsonArray sets)for(var value:sets){var set=value.getAsJsonObject();for(var file:set.getAsJsonArray("files")){var item=file.getAsJsonObject();item.addProperty("path",root.relativize(remap(root.resolve(text(item,"path","")),moves)).toString().replace('\\','/'));}String active=text(set,"activePath",null);if(active!=null)set.addProperty("activePath",root.relativize(remap(root.resolve(active),moves)).toString().replace('\\','/'));}
    }
    private String relativeSource(String relative)throws IOException {
        Path path=Path.of(relative.replace('\\','/'));if(relative.isBlank()||path.isAbsolute())throw new IOException("Worksets contain relative workspace source paths.");
        path=safe(root.resolve(path),false);if(!source(path))throw new IOException("Choose a workspace source file.");return root.relativize(path).toString().replace('\\','/');
    }
    private static JsonArray normalizeBinds(JsonArray input) {
        var result=new JsonArray();var seen=new HashSet<String>();
        if(input==null)return result;
        if(input.size()>100)throw new IllegalArgumentException("Too many bind definitions.");
        for(var value:input) {
            var item=value.getAsJsonObject();String name=text(item,"name","").toUpperCase(Locale.ROOT),type=text(item,"type","VARCHAR2");
            if(!name.matches("[A-Z][A-Z0-9_$#]{0,127}")||!seen.add(name))throw new IllegalArgumentException("Invalid or duplicate bind name.");
            if(!Set.of("VARCHAR2","NUMBER","DATE","TIMESTAMP","CLOB").contains(type))type="VARCHAR2";
            String fallback=text(item,"defaultValue",null),label=text(item,"label","").strip(),description=text(item,"description","").strip();
            if(name.matches("(?i).*(pass(word)?|pwd|secret|token|api[_-]?key|credential).*")||type.equals("CLOB")||fallback==null||fallback.isEmpty()||fallback.length()>1000)fallback=null;
            result.add(object("name",name,"type",type,"label",label.substring(0,Math.min(100,label.length())),"description",description.substring(0,Math.min(1000,description.length())),"required",item.has("required")&&item.get("required").getAsBoolean(),"defaultValue",fallback));
        }
        return result;
    }
    private record GitResult(int code,String text){}
    private GitResult git(int timeout,String... arguments)throws Exception {
        var command=new ArrayList<>(List.of("git","-C",root.toString(),"--literal-pathspecs","-c","core.quotepath=false"));command.addAll(List.of(arguments));
        var builder=new ProcessBuilder(command).redirectErrorStream(true);builder.environment().put("GIT_TERMINAL_PROMPT","0");
        var process=builder.start();var output=new java.util.concurrent.CompletableFuture<byte[]>();
        Thread.ofVirtual().start(()->{try(var input=process.getInputStream()){byte[] bytes=input.readNBytes(4*1024*1024+1);if(bytes.length>4*1024*1024){process.destroyForcibly();output.completeExceptionally(new IOException("Git output exceeds the 4 MB limit."));}else output.complete(bytes);}catch(IOException e){output.completeExceptionally(e);}});
        try {
            if(!process.waitFor(timeout,java.util.concurrent.TimeUnit.SECONDS))throw new IOException("Git operation timed out; check its result before retrying.");
            return new GitResult(process.exitValue(),new String(output.get(3,java.util.concurrent.TimeUnit.SECONDS),StandardCharsets.UTF_8));
        }finally{if(process.isAlive()){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();}}
    }
    private JsonObject gitState()throws Exception {
        var repository=git(15,"rev-parse","--show-prefix");if(repository.code!=0)return object("repository",false,"branch","","files",List.of(),"otherStaged",List.of(),"message","Workspace is not in a Git repository.");
        // Git expands Windows short names. Resolve porcelain paths using the workspace spelling.
        Path base=root;
        String prefix=repository.text.stripTrailing();
        if(!prefix.isEmpty())for(int i=0;i<Path.of(prefix).getNameCount();i++)base=base.getParent();
        if(base==null)throw new IOException("Cannot locate the Git working tree.");
        var files=new JsonArray();var listed=new HashSet<Path>();var other=new JsonArray();
        var status=git(15,"status","--porcelain=v1","-z","--untracked-files=all","--",".");if(status.code!=0)throw new IOException(status.text);
        String[] entries=status.text.split("\0");
        for(int i=0;i<entries.length;i++) {
            String line=entries[i];if(line.length()<4||line.charAt(2)!=' ')continue;String code=line.substring(0,2),relative=line.substring(3);if(code.contains("R")||code.contains("C"))i++;
            Path file=base.resolve(relative).toAbsolutePath().normalize();try{safe(file,false);}catch(IOException ignored){continue;}if(!source(file))continue;
            String index=code.charAt(0)==' '||code.charAt(0)=='?'?"":code.substring(0,1),work=code.charAt(1)==' '?"":code.substring(1,2);
            files.add(object("path",file.toString(),"relativePath",root.relativize(file).toString().replace('\\','/'),"status",code.strip(),"index",index,"workTree",work));if(!index.isEmpty())listed.add(file);
        }
        var all=git(15,"status","--porcelain=v1","-z","--untracked-files=no");entries=all.text.split("\0");
        for(int i=0;i<entries.length;i++){String line=entries[i];if(line.length()<4||line.charAt(2)!=' ')continue;if(line.substring(0,2).contains("R")||line.substring(0,2).contains("C"))i++;if(line.charAt(0)==' '||line.charAt(0)=='?')continue;String relative=line.substring(3);if(!listed.contains(base.resolve(relative).toAbsolutePath().normalize()))other.add(relative.replace('\\','/'));}
        return object("repository",true,"branch",git(15,"branch","--show-current").text.strip(),"files",files,"otherStaged",other,"message",null);
    }
}
