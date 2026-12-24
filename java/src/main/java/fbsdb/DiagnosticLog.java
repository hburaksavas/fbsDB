package fbsdb;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static fbsdb.Contract.*;

/** Bounded local diagnostics. Callers pass UI errors, never SQL or connection payloads. */
final class DiagnosticLog {
    static Path directory(){String override=System.getenv("FBSDB_LOG_PATH");return override==null?Path.of(System.getenv().getOrDefault("LOCALAPPDATA",System.getProperty("user.home")),"fbsDB","java","logs"):Path.of(override);}
    private static String clean(String value,int max){if(value==null)return "";value=value.substring(0,Math.min(max,value.length()));var result=new StringBuilder();for(char c:value.toCharArray())result.append(Character.isISOControl(c)?' ':c);return result.toString().strip();}
    static void error(Path directory,String source,String message,String detail){write("ERROR",directory,source,message,detail);}
    static void info(String source,String message){write("INFO",directory(),source,message,null);}
    private static synchronized void write(String level,Path directory,String source,String message,String detail) {
        try {
            Files.createDirectories(directory);try(var files=Files.list(directory)){for(Path file:files.filter(p->p.getFileName().toString().matches("fbsdb-[0-9]{8}\\.log")).sorted(Comparator.reverseOrder()).skip(9).toList())Files.deleteIfExists(file);}
            var now=ZonedDateTime.now();Path path=directory.resolve("fbsdb-"+now.format(DateTimeFormatter.ofPattern("yyyyMMdd"))+".log");
            if(Files.exists(path)&&Files.size(path)>=2*1024*1024)return;
            String entry=now.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)+" "+level+" ["+clean(source,64)+"] "+clean(message,4000)+"\n";
            if(detail!=null&&!detail.isBlank())for(String line:detail.substring(0,Math.min(detail.length(),16000)).split("\\n"))entry+="    "+clean(line,16000)+"\n";
            byte[] bytes=entry.getBytes(StandardCharsets.UTF_8);long current=Files.exists(path)?Files.size(path):0;if(current+bytes.length>2*1024*1024)return;
            Files.write(path,bytes,StandardOpenOption.CREATE,StandardOpenOption.APPEND);
        }catch(Exception ignored){/* Diagnostics must never replace the original failure. */}
    }
    static void ui(com.google.gson.JsonObject data){error(directory(),"ui/"+text(data,"source","window"),text(data,"message",""),text(data,"stack",null));}
}
