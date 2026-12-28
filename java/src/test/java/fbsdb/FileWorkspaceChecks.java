package fbsdb;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import static fbsdb.Contract.*;

public final class FileWorkspaceChecks {
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    private static void projectRules()throws Exception {
        var rules=Workspace.defaultRules();
        rules.getAsJsonArray("associations").add(object("extension",".SPEC","type","PACKAGE"));
        rules.add("packagePairs",new Gson().toJsonTree(List.of(object("specification","spec\\{name}.spec","body","{directory}/{name}.pkb"))));
        rules.getAsJsonArray("testPatterns").add("TESTS/test_{name}.sql");
        rules.getAsJsonObject("project").add("variables",new Gson().toJsonTree(List.of(object("name","customer_id","type","NUMBER","required",true,"description",""))));
        var valid=ProjectRules.validate(rules);
        require(valid.getAsJsonArray("associations").get(6).getAsJsonObject().get("extension").getAsString().equals(".spec")
            &&valid.getAsJsonArray("packagePairs").get(0).getAsJsonObject().get("specification").getAsString().equals("spec/{name}.spec")
            &&valid.getAsJsonArray("testPatterns").size()==2
            &&valid.getAsJsonObject("project").getAsJsonArray("variables").get(0).getAsJsonObject().get("name").getAsString().equals("CUSTOMER_ID"),"project rules are normalized");
        for(String pattern:List.of("../{name}.sql","/abs/{name}.sql","C:/x/{name}.sql",".git/{name}.sql","bin/{name}.sql","tests/{name}.txt","tests/plain.sql","tests/{directory}/{name}.sql")){
            var bad=valid.deepCopy();bad.getAsJsonArray("testPatterns").add(pattern);refuse(()->ProjectRules.validate(bad));
        }
        for(String area:List.of("../out","node_modules","a//b","")){
            var bad=valid.deepCopy();bad.getAsJsonObject("project").getAsJsonObject("areas").addProperty("tests",area);refuse(()->ProjectRules.validate(bad));
        }
        var orphan=valid.deepCopy();orphan.getAsJsonObject("project").addProperty("defaultConnectionId","missing");refuse(()->ProjectRules.validate(orphan));
        var page=valid.deepCopy();page.getAsJsonObject("project").getAsJsonObject("run").addProperty("pageSize",7);refuse(()->ProjectRules.validate(page));
        var noSql=valid.deepCopy();noSql.getAsJsonArray("associations").remove(0);refuse(()->ProjectRules.validate(noSql));
        var words=valid.deepCopy();words.getAsJsonObject("project").add("dictionary",new Gson().toJsonTree(object("style","snake","terms",List.of(object("name","customer","abbreviation","cust","aliases","CUST")))));refuse(()->ProjectRules.validate(words));
    }
    private static void refuse(Checked check)throws Exception{try{check.run();throw new AssertionError("Expected refusal");}catch(java.io.IOException expected){}}
    interface Checked{void run()throws Exception;}
    private static void git(Path root,String... args)throws Exception {
        var command=new ArrayList<>(List.of("git","-C",root.toString()));command.addAll(List.of(args));var process=new ProcessBuilder(command).redirectErrorStream(true).start();String output=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);if(!process.waitFor(15,TimeUnit.SECONDS)||process.exitValue()!=0)throw new AssertionError("Temporary Git fixture failed: "+output);
    }
    private static Path fixtureDirectory()throws Exception {
        Path directory=Files.createTempDirectory("fbsdb-files-");
        if(java.io.File.separatorChar!='\\')return directory;
        // Exercise the whole fixture, including stage/diff/commit, under the runner's 8.3 path form.
        char[] shortPath=new char[32768];
        int length=com.sun.jna.platform.win32.Kernel32.INSTANCE.GetShortPathName(directory.toString(),shortPath,shortPath.length);
        require(length>0&&length<shortPath.length,"Windows workspace path");
        return Path.of(new String(shortPath,0,length));
    }
    public static void main(String[] args)throws Exception {
        Path directory=fixtureDirectory();Path root=Files.createDirectories(directory.resolve("Türkçe çalışma alanı"));
        if(java.io.File.separatorChar!='\\'){
            Path linked=Files.createSymbolicLink(directory.resolve("linked"),root);
            refuse(()->RunConfigurations.list(linked));
        }
        var store=new ConnectionStore(directory.resolve("settings.json"));store.updateState(settings->{settings.addProperty("lastWorkspace",root.toString());settings.add("recentWorkspaces",new Gson().toJsonTree(List.of(root.toString())));});
        var workspace=new Workspace(store);var files=new SourceFiles(directory,workspace);
        Path file=root.resolve("örnek sorgu.sql");Files.writeString(file,"SELECT 'İstanbul' FROM dual");
        Files.createDirectories(root.resolve(".hidden"));Files.writeString(root.resolve(".hidden/secret.sql"),"hidden");
        var state=workspace.state();Contract.reply(state);require(state.getAsJsonArray("files").size()==1,"hidden files excluded");
        var opened=files.dispatch("a","file.openPath",object("path",file.toString()));Contract.reply(opened);require(text(opened,"content","").contains("İstanbul"),"Unicode source open");
        files.dispatch("a","file.activate",object("path",file.toString()));
        var saved=files.dispatch("a","file.save",object("path",file.toString(),"diskVersion",opened.get("diskVersion"),"content","SELECT 2 FROM dual"));Contract.reply(saved);require(text(saved,"type","").equals("file.saved"),"save existing file");
        var history=files.dispatch("a","file.history.list",object("path",file.toString()));Contract.reply(history);require(history.getAsJsonArray("entries").size()==1,"previous disk version captured");
        var entry=history.getAsJsonArray("entries").get(0).getAsJsonObject();require(entry.has("savedAt"),"history timestamp matches UI");
        var previous=files.dispatch("a","file.history.read",object("path",file.toString(),"id",entry.get("id")));require(text(previous,"content","").contains("İstanbul"),"history is the replaced version");
        Files.writeString(file,"SELECT 3 FROM dual");
        var conflict=files.dispatch("a","file.save",object("path",file.toString(),"diskVersion",saved.get("diskVersion"),"content","SELECT 4 FROM dual"));Contract.reply(conflict);require(text(conflict,"type","").equals("file.conflict")&&Files.readString(file).contains("3"),"external edits are not overwritten");
        var unknown=files.dispatch("a","file.save",object("path",file.toString(),"content","SELECT 4 FROM dual"));require(unknown.get("baselineUnknown").getAsBoolean(),"unknown baseline must be reviewed");
        var changes=files.dispatch("a","file.poll",object("files",List.of(object("path",file.toString(),"version",saved.get("diskVersion")),object("path",directory.resolve("unopened.sql").toString(),"version","missing"))));Contract.reply(changes);require(changes.get("processed").getAsInt()==1&&changes.getAsJsonArray("changes").size()==1,"poll only opened files");
        Files.writeString(root.resolve("çağrı.sql"),"PROMPT merhaba");Files.createDirectories(root.resolve("alt"));Files.writeString(root.resolve("alt/iç.sql"),"PROMPT iç");
        var script=files.dispatch("a","file.readScript",object("path","çağrı","folder",root.toString()));Contract.reply(script);require(text(script,"content","").equals("PROMPT merhaba"),"script from the open folder, extension added");
        var nested=files.dispatch("a","file.readScript",object("path","iç.sql","base",root.resolve("alt/dış.sql").toString(),"folder",root.toString()));require(text(nested,"content","").equals("PROMPT iç"),"script beside the running script");
        for(var bad:List.of(object("path","yok.sql","folder",root.toString()),object("path","çağrı.sql"),object("path",""),object("path","a\u0000b"))){var refused=files.dispatch("a","file.readScript",bad);Contract.reply(refused);require(!text(refused,"error","").isBlank()&&!refused.has("content"),"unreadable script is reported "+bad);}
        Files.delete(root.resolve("çağrı.sql"));Files.delete(root.resolve("alt/iç.sql"));Files.delete(root.resolve("alt"));
        workspace.bind(file,"profile-test");require(workspace.connection(file).equals("profile-test"),"workspace profile association persists");
        refuse(()->workspace.safe(directory.resolve("outside.sql"),false));
        refuse(()->workspace.dispatch("workspace.createFile",object("relativePath","../outside.sql","content","bad")));
        var created=workspace.dispatch("workspace.createFile",object("relativePath","scripts/test.sql","content","SELECT 5 FROM dual"));Contract.reply(created);
        refuse(()->workspace.dispatch("workspace.createFile",object("relativePath","scripts/test.sql","content","overwrite")));
        var search=workspace.dispatch("workspace.search",object("query","SELECT 5"));Contract.reply(search);require(search.getAsJsonArray("results").size()==1,"workspace content search");
        var empty=workspace.dispatch("workspace.search",object("query",""));require(empty.getAsJsonArray("results").isEmpty(),"empty search does not read every source");
        var sources=workspace.dispatch("workspace.sources",object("root",root.toString()));sources.addProperty("requestId","sources");Contract.reply(sources);require(sources.getAsJsonObject("sources").getAsJsonArray("files").size()==2,"bounded workspace source discovery");
        var ruleSnapshot=workspace.dispatch("workspace.projectRules",object("root",root.toString()));ruleSnapshot.addProperty("requestId","rules");Contract.reply(ruleSnapshot);
        var snapshot=ruleSnapshot.getAsJsonObject("snapshot");var next=snapshot.getAsJsonObject("rules").deepCopy();next.getAsJsonArray("associations").add(object("extension",".ddl","type","SQL"));
        var changed=workspace.dispatch("workspace.projectRules.save",object("root",root.toString(),"rules",next,"revision",snapshot.get("revision")));changed.addProperty("requestId","save-rules");Contract.reply(changed);
        refuse(()->workspace.dispatch("workspace.projectRules.save",object("root",root.toString(),"rules",next,"revision",snapshot.get("revision"))));
        projectRules();
        require(workspace.connection(file).equals("profile-test"),"project rules save preserves file associations");
        var binds=workspace.dispatch("workspace.binds.save",object("path",file.toString(),"definitions",List.of(object("name","N","type","NUMBER","value","not-stored","defaultValue","7"),object("name","PASSWORD","type","VARCHAR2","defaultValue","not-stored"))));Contract.reply(binds);
        require(binds.getAsJsonArray("definitions").get(1).getAsJsonObject().get("defaultValue").isJsonNull(),"sensitive bind default removed");
        require(!binds.getAsJsonArray("definitions").get(0).getAsJsonObject().has("value"),"execution values never stored");
        var loaded=workspace.dispatch("workspace.binds.load",object("path",file.toString()));require(loaded.getAsJsonArray("definitions").size()==2,"shared bind form reload");
        Path workspaceSettings=root.resolve(".fbsdb/workspace.json");String originalSettings=Files.readString(workspaceSettings);Files.writeString(workspaceSettings,"{\"fbsdbSettingsVersion\":999}");refuse(()->workspace.dispatch("workspace.projectRules",object("root",root.toString())));require(Files.readString(workspaceSettings).contains("999"),"newer workspace settings preserved");Files.writeString(workspaceSettings,originalSettings);
        workspace.dispatch("workspace.openRecent",object("path",root.toString()));
        String registration=text(workspace.state().getAsJsonArray("catalog").get(0).getAsJsonObject(),"id","");
        Contract.reply(workspace.dispatch("workspace.update",object("id",registration,"name","  Test workspace  ","description","  Notes  ","pinned",true)));
        var persisted=new Workspace(new ConnectionStore(directory.resolve("settings.json"))).state();Contract.reply(persisted);
        require(text(persisted,"name","").equals("Test workspace")&&persisted.getAsJsonArray("catalog").get(0).getAsJsonObject().get("active").getAsBoolean(),"catalog display name and active status survive a new store");
        refuse(()->workspace.dispatch("workspace.update",object("id",registration,"name"," ","description","","pinned",false)));
        refuse(()->workspace.dispatch("workspace.forget",object("id","missing")));
        Path relocated=Files.createDirectories(directory.resolve("relocated"));
        refuse(()->workspace.dispatch("workspace.relocate",object("id",registration,"path",relocated.toString(),"confirmed",false)));
        workspace.dispatch("workspace.relocate",object("id",registration,"path",relocated.toString(),"confirmed",true));
        require(text(workspace.state(),"root","").equals(relocated.toString())&&Files.exists(file),"relocation only changes registration and active root");
        workspace.dispatch("workspace.relocate",object("id",registration,"path",root.toString(),"confirmed",true));
        Path second=Files.createDirectories(directory.resolve("second"));store.updateState(settings->settings.getAsJsonArray("workspaceCatalog").add(object("id","second","path",second.toString(),"name","Second","pinned",false)));
        refuse(()->workspace.dispatch("workspace.relocate",object("id",registration,"path",second.toString(),"confirmed",true)));
        workspace.dispatch("workspace.forget",object("id","second"));require(text(workspace.state(),"root","").equals(root.toString()),"forgetting an inactive registration preserves active root");
        workspace.dispatch("workspace.forget",object("id",registration));require(workspace.state().get("root").isJsonNull()&&Files.exists(file),"forgetting active registration closes workspace without deleting files");
        require(workspace.state().getAsJsonArray("recent").isEmpty(),"forgotten registrations leave recent list");
        store.updateState(settings->settings.addProperty("lastWorkspace",root.toString()));
        for(String template:List.of("blank","oracle-package","migrations")) {
            Path target=directory.resolve("template-"+template);WorkspaceTemplates.create(target,template,Workspace.defaultRules());
            require(Files.isDirectory(target),"template creates workspace");refuse(()->WorkspaceTemplates.create(target,template,Workspace.defaultRules()));
            if(!template.equals("blank")){var cfg=JsonParser.parseString(Files.readString(target.resolve(".fbsdb/workspace.json"))).getAsJsonObject();Contract.validateModel(cfg.getAsJsonObject("projectRules"),"ProjectRules");require(Files.exists(target.resolve("scripts/session.sql")),"template session draft");}
            if(template.equals("oracle-package"))require(Files.readString(target.resolve("packages/example_api.pkb")).contains("PROCEDURE ping"),"package template body");
        }
        refuse(()->WorkspaceTemplates.create(directory.resolve("invalid-template"),"unknown",Workspace.defaultRules()));require(!Files.exists(directory.resolve("invalid-template")),"unknown template creates nothing");
        var worksets=workspace.dispatch("workspace.worksetSave",object("name","Review","files",List.of(object("path",file.getFileName().toString(),"line",0,"column",2000000),object("path",file.getFileName().toString(),"line",2,"column",2),object("path","missing.sql","line",1,"column",1)),"activePath",file.getFileName().toString()));worksets.addProperty("requestId","save-set");Contract.reply(worksets);
        var set=worksets.getAsJsonArray("worksets").get(0).getAsJsonObject();String setId=text(set,"id","");require(set.getAsJsonArray("files").size()==2&&set.getAsJsonArray("files").get(0).getAsJsonObject().get("line").getAsInt()==1,"workset deduplication and position bounds");
        var openedSet=workspace.dispatch("workspace.worksetOpen",object("id",setId));openedSet.addProperty("requestId","open-set");Contract.reply(openedSet);require(openedSet.getAsJsonArray("files").size()==1&&openedSet.getAsJsonArray("skipped").size()==1,"workset reads available files and reports missing files");
        require(new Workspace(new ConnectionStore(directory.resolve("settings.json"))).dispatch("workspace.worksets",object()).getAsJsonArray("worksets").size()==1,"workset persists after fresh store");
        refuse(()->workspace.dispatch("workspace.worksetSave",object("name","review","files",List.of(object("path","a.sql","line",1,"column",1)))));
        refuse(()->workspace.dispatch("workspace.worksetSave",object("name","Outside","files",List.of(object("path","../outside.sql","line",1,"column",1)))));
        workspace.dispatch("workspace.worksetSave",object("id",setId,"name","Renamed"));require(workspace.dispatch("workspace.worksets",object()).getAsJsonArray("worksets").get(0).getAsJsonObject().getAsJsonArray("files").size()==2,"rename preserves workset files");
        workspace.dispatch("workspace.worksetDelete",object("id",setId));require(workspace.dispatch("workspace.worksets",object()).getAsJsonArray("worksets").isEmpty(),"workset deletion");
        var configuration=object("version",1,"id","","name","Sample call","owner","","packageName","EXAMPLE_API","routineName","PING","kind","PROCEDURE","returnBindType","","parameters",List.of(object("name","N","oracleType","NUMBER","bindType","NUMBER","mode","IN","value","SECRET","optional",true,"useDefault",true)));
        var runSaved=workspace.dispatch("workspace.runs.save",object("root",root.toString(),"configuration",configuration));runSaved.addProperty("requestId","save-run");Contract.reply(runSaved);var run=runSaved.getAsJsonObject("configuration");require(run.get("revision").getAsInt()==1&&!run.toString().contains("SECRET"),"run configuration metadata only and revision one");
        workspace.dispatch("workspace.runs.save",object("root",root.toString(),"configuration",run));refuse(()->workspace.dispatch("workspace.runs.save",object("root",root.toString(),"configuration",run)));
        var catalog=workspace.dispatch("workspace.runs.list",object("root",root.toString()));catalog.addProperty("requestId","list-runs");Contract.reply(catalog);require(catalog.getAsJsonObject("catalog").getAsJsonArray("configurations").size()==1,"run catalog persists");
        refuse(()->workspace.dispatch("workspace.runs.list",object("root",directory.toString())));
        Files.writeString(root.resolve(".fbsdb/runs/bad.json"),"broken");require(workspace.dispatch("workspace.runs.list",object("root",root.toString())).getAsJsonObject("catalog").getAsJsonArray("errors").size()==1,"bad run definition reported alongside valid catalog");
        Path moveFolder=Files.createDirectories(root.resolve("move-target")),moveFile=root.resolve("move-me.sql");Files.writeString(moveFile,"SELECT 42 FROM dual");workspace.bind(moveFile,"move-profile");
        var moveSet=workspace.dispatch("workspace.worksetSave",object("name","Move set","files",List.of(object("path","move-me.sql","line",1,"column",1)),"activePath","move-me.sql"));String moveSetId=text(moveSet.getAsJsonArray("worksets").get(0).getAsJsonObject(),"id","");
        files.dispatch("move-tab","file.activate",object("path",moveFile.toString()));
        var moved=workspace.dispatch("workspace.moveEntries",object("root",root.toString(),"paths",List.of(moveFile.toString()),"destination",moveFolder.toString()));Contract.reply(moved);SourceFiles.remapAll(moved.getAsJsonArray("moves"));Path movedFile=moveFolder.resolve(moveFile.getFileName());
        require(Files.exists(movedFile)&&!Files.exists(moveFile)&&workspace.connection(movedFile).equals("move-profile"),"move remaps persisted profile association");require(files.activePath("move-tab").equals(movedFile),"move remaps host opened file");
        var moveSetOpened=workspace.dispatch("workspace.worksetOpen",object("id",moveSetId));require(moveSetOpened.getAsJsonArray("files").size()==1&&text(moveSetOpened.getAsJsonObject("workset"),"activePath","").equals("move-target/move-me.sql"),"move remaps workset and active file");
        refuse(()->workspace.dispatch("workspace.moveEntry",object("path",moveFolder.toString(),"destination",moveFolder.resolve("inside").toString())));
        refuse(()->workspace.dispatch("workspace.moveEntries",object("paths",List.of(movedFile.toString()),"destination",moveFolder.toString())));
        refuse(()->workspace.dispatch("workspace.recycleEntry",object("path",movedFile.toString(),"confirmed",true)));
        refuse(()->workspace.dispatch("workspace.recycleEntry",object("path",movedFile.toString(),"confirmed",false)));
        var duplicate=workspace.dispatch("workspace.duplicateEntry",object("root",root.toString(),"path",movedFile.toString(),"name","copy.sql"));Contract.reply(duplicate);require(Files.readString(moveFolder.resolve("copy.sql")).contains("42"),"source duplicate preserves contents");refuse(()->workspace.dispatch("workspace.duplicateEntry",object("path",movedFile.toString(),"name","copy.sql")));
        Path replacementFile=root.resolve("replacement.sql");Files.write(replacementFile,"\uFEFFSELECT 'İstanbul' FROM dual".getBytes(StandardCharsets.UTF_8));
        var preview=workspace.dispatch("workspace.replacePreview",object("search","İstanbul","replacement","Ankara","caseSensitive",true,"excluded",List.of(),"scope",replacementFile.toString()));preview.addProperty("requestId","replace-preview");Contract.reply(preview);require(preview.getAsJsonObject("preview").getAsJsonArray("files").size()==1,"scoped replacement preview");
        var applied=workspace.dispatch("workspace.replaceApply",object("previewId",preview.getAsJsonObject("preview").get("id"),"selected",List.of(replacementFile.toString()),"excluded",List.of()));applied.addProperty("requestId","replace-apply");Contract.reply(applied);require(applied.getAsJsonObject("result").getAsJsonArray("applied").size()==1&&Files.readAllBytes(replacementFile)[0]==-17&&text(SourceFiles.read(replacementFile),"content","").contains("Ankara"),"reviewed replacement preserves UTF-8 BOM: "+applied);
        preview=workspace.dispatch("workspace.replacePreview",object("search","Ankara","replacement","İstanbul","caseSensitive",true,"excluded",List.of(),"scope",replacementFile.toString()));Files.writeString(replacementFile,"external change");
        applied=workspace.dispatch("workspace.replaceApply",object("previewId",preview.getAsJsonObject("preview").get("id"),"selected",List.of(replacementFile.toString()),"excluded",List.of()));require(applied.getAsJsonObject("result").getAsJsonArray("applied").isEmpty()&&Files.readString(replacementFile).equals("external change"),"replacement refuses changed disk bytes");
        preview=workspace.dispatch("workspace.replacePreview",object("search","external","replacement","updated","caseSensitive",false,"excluded",List.of(replacementFile.toString())));require(preview.getAsJsonObject("preview").getAsJsonArray("files").isEmpty(),"dirty editor excluded from replacement preview");
        files.closed("move-tab");
        Path logs=directory.resolve("logs");DiagnosticLog.error(logs,"fixture\nsource","one\nline","details");try(var stream=Files.list(logs)){var log=stream.findFirst().orElseThrow();require(Files.readString(log).contains("fixture source")&&Files.readString(log).contains("one line"),"local diagnostic log neutralizes line breaks");}
        var noGit=workspace.dispatch("workspace.git",object());Contract.reply(noGit);require(!noGit.getAsJsonObject("state").get("repository").getAsBoolean(),"non-repository workspace is a normal state, not an error");
        git(root,"init");git(root,"config","user.name","fbsDB isolated test");git(root,"config","user.email","fbsdb-test@example.invalid");git(root,"config","commit.gpgsign","false");
        var staged=workspace.dispatch("workspace.gitStage",object("root",root.toString(),"paths",List.of(file.toString())));Contract.reply(staged);require(!staged.has("error")&&staged.getAsJsonObject("state").getAsJsonArray("files").asList().stream().anyMatch(v->!text(v.getAsJsonObject(),"index","").isEmpty()),"stage real Unicode SQL file");
        var unstaged=workspace.dispatch("workspace.gitUnstage",object("root",root.toString(),"paths",List.of(file.toString())));require(!unstaged.has("error"),"unstage in an unborn repository");
        workspace.dispatch("workspace.gitStage",object("root",root.toString(),"paths",List.of(file.toString())));
        Files.writeString(root.resolve("other.txt"),"other staged content");git(root,"add","--","other.txt");
        var status=workspace.dispatch("workspace.git",object());require(status.getAsJsonObject("state").getAsJsonArray("otherStaged").size()==1,"other staged paths are disclosed before committing");
        var diff=workspace.dispatch("workspace.gitDiff",object("path",file.toString()));Contract.reply(diff);require(!diff.has("error")&&!text(diff.getAsJsonObject("diff"),"staged","").isBlank(),"staged diff is real Git output");
        var commit=workspace.dispatch("workspace.gitCommit",object("root",root.toString(),"message","Isolated Java Git check"));Contract.reply(commit);require(!commit.has("error")&&!text(commit.getAsJsonObject("commit"),"hash","").isBlank(),"local test commit succeeds");
        if(java.io.File.separatorChar=='\\') {
            Path busy=root.resolve("busy.sql");Files.writeString(busy,"old");String busyVersion=text(SourceFiles.read(busy),"version","");
            var reader=java.nio.channels.FileChannel.open(busy,StandardOpenOption.READ);
            var release=Thread.startVirtualThread(()->{try{Thread.sleep(300);reader.close();}catch(Exception failure){throw new AssertionError(failure);}});
            require(text(files.save(busy,"new",busyVersion),"content","").equals("new")&&Files.readString(busy).equals("new"),"a save waits for a short read by another program");release.join();
            try(var held=java.nio.channels.FileChannel.open(busy,StandardOpenOption.READ)){refuse(()->files.save(busy,"lost",text(SourceFiles.read(busy),"version","")));}
            require(Files.readString(busy).equals("new"),"a save refused by a lasting lock leaves the file unchanged");
        }
        byte[] bom="\uFEFFSELECT 'ş' FROM dual".getBytes(StandardCharsets.UTF_8);Path utf=root.resolve("bom.sql");Files.write(utf,bom);require(text(SourceFiles.read(utf),"content","").startsWith("SELECT"),"UTF-8 BOM removed from editor text");
        Path huge=root.resolve("huge.sql");try(var channel=java.nio.channels.FileChannel.open(huge,StandardOpenOption.CREATE,StandardOpenOption.WRITE)){channel.position(SourceFiles.MAX_BYTES);channel.write(java.nio.ByteBuffer.wrap(new byte[]{1}));}require(SourceFiles.read(huge).has("error"),"oversize source refused");
        files.closed("a");refuse(()->files.dispatch("a","file.history.list",object("path",file.toString())));
        System.out.println("Passed actual disk Unicode/BOM open-save, local history, conflict/unknown-baseline refusal, opened-file polling, workspace persistence/search, path containment and file-size checks.");
    }
}
