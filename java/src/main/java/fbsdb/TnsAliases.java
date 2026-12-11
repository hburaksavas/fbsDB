package fbsdb;

import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.regex.*;
import static fbsdb.Contract.*;

final class TnsAliases {
    static JsonArray discover(JsonObject settings) throws IOException {
        Set<Path> paths=new LinkedHashSet<>();
        for(String variable:List.of("TNS_ADMIN","ORACLE_HOME")) {
            String value=System.getenv(variable);
            if(value!=null&&!value.isBlank())paths.add(Path.of(value).resolve(variable.equals("ORACLE_HOME")?"network/admin/tnsnames.ora":"tnsnames.ora"));
        }
        if(settings.get("tnsPaths") instanceof JsonArray configured)for(var value:configured) {
            Path path=Path.of(value.getAsString());paths.add(Files.isDirectory(path)?path.resolve("tnsnames.ora"):path);
        }
        if(System.getProperty("os.name").startsWith("Windows")) {
            for(String root:List.of("SOFTWARE\\ORACLE","SOFTWARE\\WOW6432Node\\ORACLE"))try {
                var hive=com.sun.jna.platform.win32.WinReg.HKEY_LOCAL_MACHINE;
                if(!com.sun.jna.platform.win32.Advapi32Util.registryKeyExists(hive,root))continue;
                for(String child:com.sun.jna.platform.win32.Advapi32Util.registryGetKeys(hive,root))for(String key:List.of("TNS_ADMIN","ORACLE_HOME")) {
                    String location=root+"\\"+child;
                    if(com.sun.jna.platform.win32.Advapi32Util.registryValueExists(hive,location,key)) {
                        String value=com.sun.jna.platform.win32.Advapi32Util.registryGetStringValue(hive,location,key);
                        if(!value.isBlank())paths.add(Path.of(value).resolve(key.equals("ORACLE_HOME")?"network/admin/tnsnames.ora":"tnsnames.ora"));
                    }
                }
            }catch(com.sun.jna.platform.win32.Win32Exception ignored){/* Explicit sources remain usable without registry access. */}
        }
        var result=new JsonArray();var visited=new HashSet<Path>();
        for(Path path:paths)read(path,result,visited,0);
        var counts=new HashMap<String,Integer>();
        for(var entry:result)counts.merge(entry.getAsJsonObject().get("id").getAsString().toUpperCase(Locale.ROOT),1,Integer::sum);
        for(var entry:result)entry.getAsJsonObject().addProperty("duplicate",counts.get(entry.getAsJsonObject().get("id").getAsString().toUpperCase(Locale.ROOT))>1);
        return result;
    }

    private static void read(Path file,JsonArray result,Set<Path> visited,int depth) throws IOException {
        file=file.toAbsolutePath().normalize();
        if(depth>8)throw new IOException("TNS include nesting exceeds eight files.");
        if(!Files.isRegularFile(file)||!visited.add(file))return;
        String source=stripComments(Files.readString(file));
        var include=Pattern.compile("(?im)^\\s*IFILE\\s*=\\s*([^\\r\\n]+)").matcher(source);
        while(include.find()) {
            String name=include.group(1).strip().replaceAll("^[\"']|[\"']$","");
            Path included=Path.of(name);if(!included.isAbsolute())included=file.getParent().resolve(included);
            read(included,result,visited,depth+1);
        }
        var names=Pattern.compile("(?m)^\\s*([A-Za-z0-9_.$#-]+(?:\\s*,\\s*[A-Za-z0-9_.$#-]+)*)\\s*=\\s*(?=\\()").matcher(source);
        while(names.find()) {
            int start=names.end(),end=descriptorEnd(source,start);
            String descriptor=source.substring(start,end);
            for(String alias:names.group(1).split("\\s*,\\s*"))result.add(object("id",alias,"alias",alias,"name",alias,
                    "method","tns","source",file.toString(),"descriptor",descriptor,"host",capture(descriptor,"HOST"),
                    "port",capture(descriptor,"PORT"),"service",capture(descriptor,"SERVICE_NAME").isEmpty()?capture(descriptor,"SID"):capture(descriptor,"SERVICE_NAME"),"available",true,"env","UNKNOWN"));
        }
    }

    static int descriptorEnd(String text,int start) {
        int depth=0;char quote=0;
        for(int i=start;i<text.length();i++) {
            char c=text.charAt(i);
            if(quote!=0) {if(c==quote){if(i+1<text.length()&&text.charAt(i+1)==quote)i++;else quote=0;}continue;}
            if(c=='\''||c=='"'){quote=c;continue;}
            if(c=='(')depth++;
            if(c==')'&&--depth==0)return i+1;
            if(depth<0)break;
        }
        throw new IllegalArgumentException("Oracle descriptor parentheses or quotes are unbalanced.");
    }
    static String capture(String descriptor,String key) {
        var match=Pattern.compile("(?i)\\b"+key+"\\s*=\\s*(\"[^\"]*\"|'[^']*'|[^\\s)]+)").matcher(descriptor);
        return match.find()?match.group(1).replaceAll("^[\"']|[\"']$",""):"";
    }
    private static String stripComments(String source) {
        var out=new StringBuilder();char quote=0;
        for(int i=0;i<source.length();i++) {
            char c=source.charAt(i);
            if(quote==0&&c=='#'){while(i<source.length()&&source.charAt(i)!='\n')i++;out.append('\n');continue;}
            if(c=='\''||c=='"'){if(quote==0)quote=c;else if(quote==c)quote=0;}
            out.append(c);
        }
        return out.toString();
    }
}
