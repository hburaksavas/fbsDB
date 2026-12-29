package fbsdb;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import static fbsdb.Contract.*;

/** Profile persistence is shared by all browser sessions in a host, never by JDBC sessions. */
final class ConnectionStore {
    private static final Map<Path,Object> LOCKS=new ConcurrentHashMap<>();
    final Path path;
    private final Path legacy;
    final Object gate;
    final Credentials credentials;
    final SchemaCache schemas;
    private final Map<String,Integer> active=new HashMap<>();

    ConnectionStore() {
        this(defaultPath(),System.getenv("FBSDB_JAVA_SETTINGS_PATH")==null?Path.of(System.getenv().getOrDefault("LOCALAPPDATA",System.getProperty("user.home")),"fbsDB","settings.json"):null);
    }
    ConnectionStore(Path path) { this(path,null); }
    ConnectionStore(Path path,Path legacy) {
        this.path=path.toAbsolutePath().normalize();this.legacy=legacy;gate=LOCKS.computeIfAbsent(this.path,p->new Object());
        credentials=new Credentials(this.path.getParent().resolve("credentials"));
        schemas=new SchemaCache(this.path.getParent().resolve("object-lists"));
    }
    private static Path defaultPath() {
        String override=System.getenv("FBSDB_JAVA_SETTINGS_PATH");
        return override!=null?Path.of(override):Path.of(System.getenv().getOrDefault("LOCALAPPDATA",System.getProperty("user.home")),"fbsDB","java","settings.json");
    }
    static void atomicWrite(Path path,byte[] data) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        Path temp=Files.createTempFile(path.toAbsolutePath().getParent(),path.getFileName().toString(),".tmp");
        try {Files.write(temp,data);try{Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}catch(AtomicMoveNotSupportedException e){Files.move(temp,path,StandardCopyOption.REPLACE_EXISTING);}}
        finally {Files.deleteIfExists(temp);}
    }
    private JsonObject read() throws IOException {
        Path source=Files.exists(path)?path:legacy!=null&&Files.exists(legacy)?legacy:null;
        JsonObject root=source==null?new JsonObject():JsonParser.parseString(Files.readString(source)).getAsJsonObject();
        if(root.has("fbsdbSettingsVersion")&&(root.get("fbsdbSettingsVersion").getAsInt()<1||root.get("fbsdbSettingsVersion").getAsInt()>2))
            throw new IOException("Unsupported settings version; the existing file was preserved.");
        if(!root.has("connectionProfiles"))root.add("connectionProfiles",new Gson().toJsonTree(List.of(defaultProfile())));
        if(!root.get("connectionProfiles").isJsonArray())throw new IOException("Invalid connection profiles; settings were preserved.");
        if(!root.has("connectionOrganization"))root.add("connectionOrganization",object("version",1,"folders",List.of(),"groups",List.of(),"assignments",new JsonObject()));
        var org=root.getAsJsonObject("connectionOrganization");
        if(org.get("version").getAsInt()!=1||!org.get("folders").isJsonArray()||!org.get("groups").isJsonArray()||!org.get("assignments").isJsonObject())throw new IOException("Unsupported connection organization.");
        return root;
    }
    private void write(JsonObject root) throws IOException {root.addProperty("fbsdbSettingsVersion",2);atomicWrite(path,new GsonBuilder().setPrettyPrinting().create().toJson(root).getBytes(java.nio.charset.StandardCharsets.UTF_8));}
    JsonObject state()throws IOException{synchronized(gate){return read().deepCopy();}}
    void updateState(java.util.function.Consumer<JsonObject> update)throws IOException{synchronized(gate){var root=read();update.accept(root);write(root);}}
    String interfaceTheme()throws IOException{return text(state(),"interfaceTheme","default");}
    void saveInterfaceTheme(String theme)throws IOException{synchronized(gate){if(!theme.equals(interfaceTheme()))updateState(root->root.addProperty("interfaceTheme",theme));}}
    private JsonObject defaultProfile() {
        return object("id","jdbc","name",System.getenv().getOrDefault("FBSDB_ORACLE_SERVICE","FREEPDB1"),"method","basic",
                "host",System.getenv().getOrDefault("FBSDB_ORACLE_HOST","localhost"),"port",System.getenv().getOrDefault("FBSDB_ORACLE_PORT","1521"),
                "service",System.getenv().getOrDefault("FBSDB_ORACLE_SERVICE","FREEPDB1"),"targetType","service","environment","UNKNOWN","user","");
    }
    private static JsonObject find(JsonObject root,String id) {
        for(var item:root.getAsJsonArray("connectionProfiles"))if(text(item.getAsJsonObject(),"id","").equals(id))return item.getAsJsonObject();
        throw new IllegalArgumentException("Connection profile no longer exists.");
    }
    JsonObject profiles() throws IOException {
        synchronized(gate) {
            var root=read();var aliases=TnsAliases.discover(root);var result=new JsonArray();
            for(var item:root.getAsJsonArray("connectionProfiles")) {
                JsonObject profile;
                try {profile=resolve(item.getAsJsonObject(),aliases);}catch(IllegalArgumentException e){profile=item.getAsJsonObject().deepCopy();profile.addProperty("available",false);}
                profile.addProperty("env",text(profile,"environment","UNKNOWN"));
                String[] saved=credentials.read(text(profile,"id",""));
                profile.addProperty("hasSavedCredentials",saved!=null&&(text(profile,"user","").isEmpty()||text(profile,"user","").equalsIgnoreCase(saved[0])));
                if(saved!=null)profile.addProperty("savedUser",saved[0]);
                profile.remove("password");result.add(profile);
            }
            return object("type","connection.profiles","profiles",result,"aliases",aliases,"organization",root.get("connectionOrganization"));
        }
    }
    JsonObject profile(String id) throws IOException {synchronized(gate){var root=read();return resolve(find(root,id),TnsAliases.discover(root));}}
    static JsonObject resolve(JsonObject source,JsonArray aliases) {
        var p=source.deepCopy();String method=text(p,"method","tns");
        if(p.has("ssh"))throw new IllegalArgumentException("SSH profiles are unavailable. Edit this profile to choose a direct target.");
        String descriptor;
        switch(method) {
            case "basic" -> {
                String host=text(p,"host","").strip(),port=text(p,"port","1521"),service=text(p,"service","").strip(),target=text(p,"targetType","service");
                if(!host.matches("[a-zA-Z0-9_.:\\[\\]%-]+")||!port.matches("\\d{1,5}")||Integer.parseInt(port)<1||Integer.parseInt(port)>65535||!service.matches("[a-zA-Z0-9_.$#-]+")||!Set.of("service","sid").contains(target))throw new IllegalArgumentException("Enter a valid host, port and service name or SID.");
                descriptor="(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST="+host+")(PORT="+port+"))(CONNECT_DATA=("+(target.equals("sid")?"SID":"SERVICE_NAME")+"="+service+")))";
            }
            case "descriptor" -> {
                descriptor=text(p,"descriptor","").strip();
                if(descriptor.length()>32768||!descriptor.matches("(?is)^\\(\\s*DESCRIPTION(?:_LIST)?\\s*=.*")||TnsAliases.descriptorEnd(descriptor,0)!=descriptor.length()||descriptor.matches("(?is).*\\b(?:PASSWORD|PWD|USER\\s*ID)\\s*=.*"))throw new IllegalArgumentException("Enter one complete Oracle descriptor without credentials.");
            }
            case "tns" -> {
                JsonObject found=null;
                for(var a:aliases){var alias=a.getAsJsonObject();if(text(alias,"id","").equalsIgnoreCase(text(p,"alias",""))&&text(alias,"source","").equalsIgnoreCase(text(p,"source",""))){found=alias;break;}}
                if(found==null)throw new IllegalArgumentException("TNS source unavailable. Refresh or add its tnsnames.ora file.");
                descriptor=text(found,"descriptor","");
                for(String field:List.of("host","port","service","duplicate"))p.add(field,found.get(field));
            }
            default -> throw new IllegalArgumentException("Unsupported connection method.");
        }
        p.addProperty("descriptor",descriptor);p.addProperty("method",method);p.addProperty("available",true);
        p.addProperty("env",text(p,"environment","UNKNOWN"));
        if(!p.has("nls"))p.add("nls",new JsonObject());
        return p;
    }
    JsonObject acquire(String id) throws IOException {synchronized(gate){var p=profile(id);active.merge(id,1,Integer::sum);return p;}}
    void release(String id) {synchronized(gate){active.computeIfPresent(id,(k,n)->n<=1?null:n-1);}}
    private void requireUnused(String id) {if(active.containsKey(id))throw new IllegalArgumentException("Disconnect this profile in all tabs before editing or deleting it.");}

    String manage(String command,JsonObject data) throws IOException {
        synchronized(gate) {
            var root=read();String id=text(data,"profileId","");
            if(command.equals("connection.save")) {
                boolean exists=!id.isEmpty();if(exists)requireUnused(id);else id=UUID.randomUUID().toString();
                var previous=exists?find(root,id).deepCopy():new JsonObject();
                var p=new JsonObject();
                for(String field:List.of("name","alias","source","user","environment","method","host","port","service","targetType","descriptor"))if(data.has(field))p.add(field,data.get(field).deepCopy());
                p.addProperty("id",id);String name=text(p,"name","").strip(),user=text(p,"user","").strip();
                if(name.isEmpty()||name.length()>100||user.isEmpty()||user.length()>128||name.chars().anyMatch(Character::isISOControl)||user.contains("\n"))throw new IllegalArgumentException("Enter a connection name and username.");
                p.addProperty("name",name);p.addProperty("user",user);
                String env=text(p,"environment","UNKNOWN");if(!Set.of("UNKNOWN","DEV","TEST","UAT","PROD").contains(env))throw new IllegalArgumentException("Invalid connection environment.");
                for(var item:root.getAsJsonArray("connectionProfiles"))if(!text(item.getAsJsonObject(),"id","").equals(id)&&text(item.getAsJsonObject(),"name","").equalsIgnoreCase(name))throw new IllegalArgumentException("A connection with this name already exists.");
                resolve(p,TnsAliases.discover(root));
                if(previous.has("nls"))p.add("nls",previous.get("nls"));
                var profiles=root.getAsJsonArray("connectionProfiles");if(exists)profiles.remove(find(root,id));profiles.add(p);
                assign(root,id,text(data,"folderId",""),data.get("groupIds") instanceof JsonArray a?a:new JsonArray());
                write(root);
                boolean changed=exists&&List.of("user","method","host","port","service","targetType","descriptor","source","alias").stream().anyMatch(k->!Objects.equals(text(previous,k,""),text(p,k,"")));
                if(changed||data.has("remember")&&!data.get("remember").getAsBoolean())credentials.delete(id);
                if(data.has("remember")&&data.get("remember").getAsBoolean()&&!text(data,"password","").isEmpty())credentials.save(id,user,text(data,"password",""));
            } else if(command.equals("connection.delete")) {
                requireUnused(id);root.getAsJsonArray("connectionProfiles").remove(find(root,id));root.getAsJsonObject("connectionOrganization").getAsJsonObject("assignments").remove(id);write(root);credentials.delete(id);schemas.forget(id);
            } else if(command.equals("connection.rename")) {
                String name=text(data,"name","").strip();if(name.isEmpty()||name.length()>100)throw new IllegalArgumentException("Enter a connection name.");
                for(var p:root.getAsJsonArray("connectionProfiles"))if(!text(p.getAsJsonObject(),"id","").equals(id)&&text(p.getAsJsonObject(),"name","").equalsIgnoreCase(name))throw new IllegalArgumentException("A connection with this name already exists.");
                find(root,id).addProperty("name",name);write(root);
            } else if(command.equals("connection.nls.save")) {find(root,id).add("nls",Nls.validate(data.getAsJsonObject("overrides")));write(root);}
            else if(command.equals("connection.setGroup")) {
                var profile=find(root,id);String group=text(data,"group",switch(text(profile,"environment","UNKNOWN")){case "DEV"->"Development";case "TEST","UAT"->"Testing";case "PROD"->"Production";default->"";}).strip();
                if(group.length()>80||group.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Invalid group name.");
                var org=root.getAsJsonObject("connectionOrganization");var groups=org.getAsJsonArray("groups");String groupId="";
                if(!group.isEmpty()) {
                    for(var value:groups)if(text(value.getAsJsonObject(),"name","").equalsIgnoreCase(group)){groupId=text(value.getAsJsonObject(),"id","");break;}
                    if(groupId.isEmpty()){groupId=UUID.randomUUID().toString();groups.add(object("id",groupId,"name",group));}
                }
                var previous=org.getAsJsonObject("assignments").get(id);String folder=previous instanceof JsonObject a?text(a,"folderId",""):"";
                assign(root,id,folder,new Gson().toJsonTree(groupId.isEmpty()?List.of():List.of(groupId)).getAsJsonArray());write(root);
            }
            else throw new IllegalArgumentException("Unsupported profile operation.");
            return id;
        }
    }

    private static void assign(JsonObject root,String id,String folder,JsonArray groups) {
        var org=root.getAsJsonObject("connectionOrganization");
        if(!folder.isEmpty()&&!contains(org.getAsJsonArray("folders"),folder))throw new IllegalArgumentException("Folder no longer exists.");
        var unique=new LinkedHashSet<String>();for(var value:groups){String group=value.getAsString();if(!contains(org.getAsJsonArray("groups"),group))throw new IllegalArgumentException("Group no longer exists.");unique.add(group);}
        org.getAsJsonObject("assignments").add(id,object("folderId",folder.isEmpty()?null:folder,"groupIds",unique));
    }
    private static boolean contains(JsonArray items,String id) {for(var item:items)if(text(item.getAsJsonObject(),"id","").equals(id))return true;return false;}

    Connection connect(JsonObject profile,JsonObject data) throws SQLException,IOException {
        return connect(profile,data,new JsonObject());
    }
    Connection connect(JsonObject profile,JsonObject data,JsonObject initial) throws SQLException,IOException {
        String user=text(data,"user",text(profile,"user","")),password=text(data,"password","");
        String id=text(profile,"id","");String[] saved=password.isEmpty()?credentials.read(id):null;
        if(saved!=null&&(user.isEmpty()||user.equalsIgnoreCase(saved[0]))){user=saved[0];password=saved[1];}
        if(user.isBlank()||password.isEmpty())throw new IllegalArgumentException("Enter an Oracle username and password.");
        var props=new Properties();props.setProperty("user",user);props.setProperty("password",password);props.setProperty("oracle.net.CONNECT_TIMEOUT","10000");props.setProperty("oracle.jdbc.ReadTimeout","120000");
        // Dictionary and transaction probes would otherwise close a streaming LONG before the grid reads it.
        props.setProperty(oracle.jdbc.OracleConnection.CONNECTION_PROPERTY_USE_FETCH_SIZE_WITH_LONG_COLUMN,"true");
        Connection db=DriverManager.getConnection("jdbc:oracle:thin:@"+text(profile,"descriptor",""),props);
        try {db.setAutoCommit(false);Nls.read(db).entrySet().forEach(e->initial.add(e.getKey(),e.getValue()));Nls.apply(db,profile.getAsJsonObject("nls"));return db;}
        catch(Exception e){db.close();throw e;}
    }
    void remember(JsonObject profile,JsonObject data) throws IOException {
        if(!data.has("remember"))return;
        String id=text(profile,"id","");
        if(!data.get("remember").getAsBoolean())credentials.delete(id);
        else if(!text(data,"password","").isEmpty())credentials.save(id,text(data,"user",text(profile,"user","")),text(data,"password",""));
    }
    void addTns(Path file) throws IOException {
        synchronized(gate){if(!Files.isRegularFile(file))throw new IllegalArgumentException("Choose an existing tnsnames.ora file.");var root=read();var paths=root.get("tnsPaths") instanceof JsonArray a?a:new JsonArray();String value=file.toAbsolutePath().normalize().toString();if(!paths.contains(new JsonPrimitive(value)))paths.add(value);root.add("tnsPaths",paths);TnsAliases.discover(root);write(root);}
    }

    JsonObject organize(JsonObject data) throws IOException {
        synchronized(gate) {
            var root=read();var org=root.getAsJsonObject("connectionOrganization");
            String op=text(data,"operation",""),id=text(data,"id",""),kind=op.split("\\.")[0];
            if(op.equals("profile.assign")){String profileId=text(data,"profileId","");find(root,profileId);assign(root,profileId,text(data,"folderId",""),data.get("groupIds") instanceof JsonArray a?a:new JsonArray());}
            else {
                if(!Set.of("folder","group").contains(kind))throw new IllegalArgumentException("Unsupported organization command.");
                var items=org.getAsJsonArray(kind+"s");JsonObject item=null;
                for(var value:items)if(text(value.getAsJsonObject(),"id","").equals(id)){item=value.getAsJsonObject();break;}
                String parent=text(data,"parentId",""),name=text(data,"name","").strip();
                if(op.endsWith(".create")||op.endsWith(".rename")) {
                    if(name.isEmpty()||name.length()>80||name.chars().anyMatch(Character::isISOControl))throw new IllegalArgumentException("Enter a name between 1 and 80 characters.");
                    String targetParent=op.equals("folder.rename")&&item!=null?text(item,"parentId",""):parent;
                    for(var value:items){var other=value.getAsJsonObject();if(!text(other,"id","").equals(id)&&text(other,"name","").equalsIgnoreCase(name)&&(!kind.equals("folder")||text(other,"parentId","").equals(targetParent)))throw new IllegalArgumentException("An item with this name already exists here.");}
                }
                if(op.endsWith(".create")){if(kind.equals("folder")&&!parent.isEmpty()&&!contains(items,parent))throw new IllegalArgumentException("Parent folder no longer exists.");var created=object("id",UUID.randomUUID().toString(),"name",name);if(kind.equals("folder"))created.addProperty("parentId",parent.isEmpty()?null:parent);items.add(created);}
                else {
                    if(item==null)throw new IllegalArgumentException("Item no longer exists.");
                    if(op.endsWith(".rename"))item.addProperty("name",name);
                    else if(op.equals("folder.move")) {
                        String cursor=parent;var seen=new HashSet<String>();
                        while(!cursor.isEmpty()) {
                            if(cursor.equals(id)||!seen.add(cursor))throw new IllegalArgumentException("A folder cannot be moved into itself or a descendant.");
                            JsonObject found=null;for(var value:items)if(text(value.getAsJsonObject(),"id","").equals(cursor)){found=value.getAsJsonObject();break;}
                            if(found==null)throw new IllegalArgumentException("Parent folder no longer exists.");cursor=text(found,"parentId","");
                        }
                        item.addProperty("parentId",parent.isEmpty()?null:parent);
                    } else if(op.endsWith(".delete")) {
                        if(kind.equals("folder")) {
                            for(var value:items)if(text(value.getAsJsonObject(),"parentId","").equals(id))throw new IllegalArgumentException("Move subfolders before deleting this folder.");
                            for(var value:org.getAsJsonObject("assignments").entrySet())if(text(value.getValue().getAsJsonObject(),"folderId","").equals(id))throw new IllegalArgumentException("Move connections before deleting this folder.");
                        }else for(var assignment:org.getAsJsonObject("assignments").entrySet()){var ids=assignment.getValue().getAsJsonObject().getAsJsonArray("groupIds");ids.remove(new JsonPrimitive(id));}
                        items.remove(item);
                    } else throw new IllegalArgumentException("Unsupported organization command.");
                }
            }
            write(root);return org.deepCopy();
        }
    }
}
