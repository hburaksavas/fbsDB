package fbsdb;

import com.google.gson.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import static fbsdb.Contract.*;

/** Shared call definitions contain parameter metadata only, never execution values. */
final class RunConfigurations {
    private static final Map<Path,Object> GATES=new ConcurrentHashMap<>();
    private static final Set<String> INPUT=Set.of("NUMBER","VARCHAR2","NVARCHAR2","DATE","TIMESTAMP","CLOB"), OUTPUT=Set.of("NUMBER","VARCHAR2","NVARCHAR2","DATE","TIMESTAMP","REFCURSOR");
    private static boolean identifier(String value,boolean optional){return optional&&value.isEmpty()||!value.isBlank()&&value.getBytes(StandardCharsets.UTF_8).length<=128&&value.chars().noneMatch(Character::isISOControl);}
    static JsonObject normalize(JsonObject input)throws IOException {
        Contract.validateModel(input,"RoutineRunConfiguration");
        String name=text(input,"name",""),kind=text(input,"kind","");int revision=input.has("revision")?input.get("revision").getAsInt():0;
        var parameters=input.getAsJsonArray("parameters");
        if(input.get("version").getAsInt()!=1||revision<0||name.isBlank()||name.length()>100||!identifier(text(input,"owner",""),true)||!identifier(text(input,"packageName",""),true)||!identifier(text(input,"routineName",""),false)||!Set.of("PROCEDURE","FUNCTION").contains(kind)||parameters.size()>100)throw new IOException("Invalid run configuration identity or version.");
        String returnType=kind.equals("FUNCTION")?text(input,"returnBindType",""):"";if(kind.equals("FUNCTION")&&!OUTPUT.contains(returnType))throw new IOException("Unsupported function return bind type.");
        var result=new JsonArray();var seen=new HashSet<String>();
        for(var value:parameters){var item=value.getAsJsonObject();String parameter=text(item,"name",""),type=text(item,"bindType",""),mode=text(item,"mode",""),oracleType=text(item,"oracleType","");boolean optional=flag(item,"optional"),useDefault=flag(item,"useDefault");
            if(!identifier(parameter,false)||!seen.add(parameter)||oracleType.isBlank()||oracleType.length()>256||!Set.of("IN","OUT","IN OUT").contains(mode)||!(mode.equals("IN")?INPUT:OUTPUT).contains(type)||mode.equals("IN OUT")&&type.equals("REFCURSOR")||useDefault&&(!optional||!mode.equals("IN")))throw new IOException("Invalid parameter type, mode or default omission.");
            result.add(object("name",parameter,"oracleType",oracleType,"bindType",type,"mode",mode,"optional",optional,"useDefault",useDefault,"sensitive",flag(item,"sensitive")));
        }
        return object("version",1,"id",text(input,"id",""),"name",name.strip(),"owner",text(input,"owner",""),"packageName",text(input,"packageName",""),"routineName",text(input,"routineName",""),"kind",kind,"returnBindType",returnType,"parameters",result,"revision",revision);
    }
    private static boolean flag(JsonObject value,String name){return value.has(name)&&value.get(name).getAsBoolean();}
    private static Path folder(Path root)throws IOException {
        Path folder=root.toAbsolutePath().normalize().resolve(".fbsdb/runs");
        for(Path item=folder;item!=null;item=item.getParent()) {
            if(!Files.exists(item,LinkOption.NOFOLLOW_LINKS))continue;
            // A Windows 8.3 alias can expand in toRealPath without crossing a link.
            boolean linked=Files.isSymbolicLink(item);
            if(java.io.File.separatorChar=='\\') {
                int flags=(Integer)Files.getAttribute(item,"dos:attributes",LinkOption.NOFOLLOW_LINKS);
                linked|=(flags&0x400)!=0; // FILE_ATTRIBUTE_REPARSE_POINT includes junctions
            }
            if(linked)throw new IOException("Linked run configuration folders are not supported.");
        }
        return folder;
    }
    private static JsonObject read(Path file)throws IOException {
        if(Files.isSymbolicLink(file)||Files.size(file)>1000000)throw new IOException("Linked or oversized configuration file.");return normalize(JsonParser.parseString(Files.readString(file)).getAsJsonObject());
    }
    static JsonObject list(Path root)throws IOException {
        Path folder=folder(root);var configurations=new ArrayList<JsonObject>();var errors=new JsonArray();
        if(Files.isDirectory(folder))try(var stream=Files.list(folder)){for(Path file:stream.filter(p->p.toString().endsWith(".json")).sorted().limit(500).toList())try{String id=file.getFileName().toString().replaceFirst("\\.json$","");if(!id.matches("[a-f0-9]{32}"))throw new IOException("Invalid configuration filename.");var value=read(file);value.addProperty("id",id);configurations.add(value);}catch(Exception e){errors.add(file.getFileName()+": "+e.getMessage());}}
        configurations.sort(Comparator.comparing(v->text(v,"name","").toLowerCase(Locale.ROOT)));return object("configurations",configurations,"errors",errors);
    }
    static JsonObject save(Path root,JsonObject input)throws IOException {
        synchronized(GATES.computeIfAbsent(root,p->new Object())) {
            var value=normalize(input);String id=text(value,"id","");if(!id.isEmpty()&&!id.matches("[a-f0-9]{32}"))throw new IOException("Invalid run configuration ID.");if(id.isEmpty())id=UUID.randomUUID().toString().replace("-","");
            Path folder=folder(root),file=folder.resolve(id+".json");int revision=Files.exists(file,LinkOption.NOFOLLOW_LINKS)?read(file).get("revision").getAsInt():0;
            if(value.get("revision").getAsInt()!=revision)throw new IOException("The run configuration changed on disk. Reopen it before saving.");
            value.addProperty("id",id);value.addProperty("revision",Math.addExact(revision,1));ConnectionStore.atomicWrite(file,value.toString().getBytes(StandardCharsets.UTF_8));return value;
        }
    }
}
