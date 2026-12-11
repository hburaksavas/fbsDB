package fbsdb;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.zip.GZIPOutputStream;
import static fbsdb.Contract.*;

/** Export never reruns SQL or commits. Only an explicitly requested remaining cursor is consumed. */
final class ResultExport {
    interface Picker {Path choose()throws Exception;}
    interface Chunks {void accept(String text)throws Exception;}
    private final AtomicBoolean running=new AtomicBoolean();
    private volatile boolean cancelled;
    private synchronized boolean begin(){if(running.get())return false;cancelled=false;running.set(true);return true;}
    void cancel(SqlTab tab){synchronized(this){if(!running.get())return;cancelled=true;}try{tab.cancel();}catch(SQLException ignored){}}
    void check(){if(cancelled||Thread.currentThread().isInterrupted())throw new CancellationException("Export cancelled.");}

    JsonObject execute(SqlTab tab,JsonObject data,Picker picker,Consumer<JsonObject> progress) {
        String id=text(data,"resultId",null);boolean consumed=false;long count=0,start=System.nanoTime();Path temporary=null;JsonObject failure=null;
        if(!begin())return object("type","result.exportComplete","resultId",id,"consumed",false,"success",false,"message","An export is already running for this SQL tab.");
        try {
            String format=text(data,"format","csv");if(!Set.of("csv","csv.gz","xlsx").contains(format))throw new IOException("Unsupported export format.");
            var columns=data.getAsJsonArray("columns");var rows=data.getAsJsonArray("rows");if(columns==null||columns.isEmpty()||format.equals("xlsx")&&columns.size()>16384||rows==null)throw new IOException("Choose a result with columns (Excel supports at most 16,384 columns).");
            var options=data.get("csvOptions") instanceof JsonObject value?value:new JsonObject();var csv=format.equals("xlsx")?null:new CsvOptions(options);
            Path target=picker.choose();check();if(target==null)return object("type","result.exportComplete","resultId",id,"consumed",false,"success",false,"cancelled",true,"message","Export cancelled.");
            target=target.toAbsolutePath().normalize();temporary=Files.createTempFile(target.getParent(),".fbsdb-export-",".partial");
            if(format.equals("xlsx")) {
                try(var file=Files.newOutputStream(temporary)){count=ResultXlsx.write(file,columns,rows,this,tab,flag(data,"includeMetadata"));}
                check();progress.accept(progress(id,count,temporary,start));
            }else {
                try(var file=Files.newOutputStream(temporary);var output=format.equals("csv.gz")?new GZIPOutputStream(file):file;var writer=new OutputStreamWriter(output,csv.charset.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT))) {
                    if(csv.bom&&!csv.encoding.equals("windows-1254"))writer.write('\uFEFF');
                    if(csv.headers){for(int i=0;i<columns.size();i++){if(i>0)writer.write(csv.delimiter);field(writer,new JsonPrimitive(text(columns.get(i).getAsJsonObject(),"name","")),csv,tab);}writer.write(csv.newline);}
                    for(var row:rows){writeRow(writer,row.getAsJsonArray(),columns.size(),csv,tab);count++;if(count%1000==0){writer.flush();check();progress.accept(progress(id,count,temporary,start));}}
                    boolean more=flag(data,"hasMore");if(more&&(id==null||id.isBlank()))throw new IOException("The remaining result cursor is unavailable. Run the query again.");
                    while(more) {
                        check();consumed=true;var page=tab.fetchExport(id);
                        try{for(var row:page.getAsJsonArray("rows")){writeRow(writer,row.getAsJsonArray(),columns.size(),csv,tab);count++;}more=flag(page,"hasMore");}
                        finally{tab.releaseExportPage(page);}
                        if(count%1000==0){writer.flush();check();progress.accept(progress(id,count,temporary,start));}
                    }
                    writer.flush();check();progress.accept(progress(id,count,temporary,start));
                }
            }
            check();
            try{Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException e){Files.move(temporary,target,StandardCopyOption.REPLACE_EXISTING);}temporary=null;
            return object("type","result.exportComplete","resultId",id,"consumed",consumed,"success",true,"rowsWritten",count,"bytesWritten",Files.size(target),"elapsedMs",elapsed(start),"message","Exported "+count+" rows to "+target.getFileName()+".");
        }catch(Exception e) {
            boolean lost=e instanceof SQLException sqlFailure&&tab.connectionLost(sqlFailure);if(lost)tab.discardConnection();
            var reply=object("type","result.exportComplete","resultId",id,"consumed",consumed,"success",false,"cancelled",cancelled||e instanceof CancellationException,"rowsWritten",count,"elapsedMs",elapsed(start),"message",cancelled||e instanceof CancellationException?"Export cancelled. Partial file removed.":"Export failed: "+Objects.toString(e.getMessage(),e.getClass().getSimpleName()));
            if(lost){reply.addProperty("connected",false);reply.addProperty("transactionPending",false);}failure=reply;return reply;
        }finally {
            tab.releaseExportLobs();
            if(temporary!=null)try{Files.deleteIfExists(temporary);}catch(IOException e){if(failure!=null)failure.addProperty("message",text(failure,"message","")+" Partial-file cleanup failed; see the local error log.");DiagnosticLog.error(DiagnosticLog.directory(),"export/cleanup","Could not remove an export partial file.",e.getMessage());}
            running.set(false);
        }
    }
    private static boolean flag(JsonObject value,String key){return value.has(key)&&!value.get(key).isJsonNull()&&value.get(key).getAsBoolean();}
    private static long elapsed(long start){return (System.nanoTime()-start)/1000000;}
    private static JsonObject progress(String id,long rows,Path file,long start)throws IOException{return object("type","result.exportProgress","resultId",id,"rowsWritten",rows,"bytesWritten",Files.size(file),"elapsedMs",elapsed(start),"message",rows+" rows written…");}
    private record CsvOptions(String delimiter,String newline,boolean alwaysQuote,String nullValue,boolean headers,String encoding,boolean bom,Charset charset) {
        CsvOptions(JsonObject value)throws IOException {this(delimiter(value),text(value,"newline","crlf").equals("lf")?"\n":"\r\n",text(value,"quote","always").equals("always"),text(value,"nullValue",""),!value.has("headers")||value.get("headers").getAsBoolean(),text(value,"encoding","utf-8"),!value.has("bom")||value.get("bom").getAsBoolean(),encoding(value));}
        private static String delimiter(JsonObject value)throws IOException{String delimiter=text(value,"delimiter",",");if(delimiter.equals("tab"))delimiter="\t";if(!Set.of(",",";","\t","|").contains(delimiter))throw new IOException("Invalid CSV delimiter.");return delimiter;}
        private static Charset encoding(JsonObject value)throws IOException{return switch(text(value,"encoding","utf-8")){case "utf-8"->StandardCharsets.UTF_8;case "utf-16"->StandardCharsets.UTF_16LE;case "windows-1254"->Charset.forName("windows-1254");default->throw new IOException("Unsupported CSV encoding.");};}
    }
    private void writeRow(Writer writer,JsonArray row,int columns,CsvOptions options,SqlTab tab)throws Exception {check();for(int i=0;i<columns;i++){if(i>0)writer.write(options.delimiter);field(writer,i<row.size()?row.get(i):JsonNull.INSTANCE,options,tab);}writer.write(options.newline);}
    private void field(Writer writer,JsonElement value,CsvOptions options,SqlTab tab)throws Exception {
        if(value==null||value.isJsonNull()){writeField(writer,options.nullValue,options);return;}
        if(value instanceof JsonObject item&&text(item,"kind","").equals("lob")) {
            boolean[] quote={options.alwaysQuote};if(!quote[0])chunks(tab,item,chunk->{if(chunk.contains(options.delimiter)||chunk.indexOf('"')>=0||chunk.indexOf('\r')>=0||chunk.indexOf('\n')>=0)quote[0]=true;});
            if(quote[0])writer.write('"');chunks(tab,item,chunk->writer.write(quote[0]?chunk.replace("\"","\"\""):chunk));if(quote[0])writer.write('"');
        }else writeField(writer,scalar(value),options);
    }
    private static void writeField(Writer writer,String text,CsvOptions options)throws IOException {boolean quote=options.alwaysQuote||text.contains(options.delimiter)||text.indexOf('"')>=0||text.indexOf('\r')>=0||text.indexOf('\n')>=0;if(quote)writer.write('"');writer.write(quote?text.replace("\"","\"\""):text);if(quote)writer.write('"');}
    static String scalar(JsonElement value) {
        if(value==null||value.isJsonNull())return "";if(value instanceof JsonObject item){if(item.has("base64"))return text(item,"base64","");if(text(item,"kind","").equals("temporal"))return text(item,"value","")+text(item,"offset","")+(text(item,"region","").isEmpty()?(text(item,"sessionTimeZone","").isEmpty()?"":"[session:"+text(item,"sessionTimeZone","")+"]"):"["+text(item,"region","")+"]");return item.toString();}return value.getAsString();
    }
    void chunks(SqlTab tab,JsonObject cell,Chunks consume)throws Exception {
        String id=text(cell,"lobId","");if(id.isBlank())throw new IOException("A large value can no longer be read. Run the query again before exporting.");
        long offset=0;boolean binary=text(cell,"lobType","").equals("BLOB");
        // A multiple of three preserves Base64 concatenation, including when the final chunk is padded.
        while(true){check();var chunk=tab.exportCell(object("lobId",id,"offset",offset,"count",binary?196608:65536));if(chunk.has("error"))throw new IOException(text(chunk,"error","Large value read failed."));int count=chunk.get("count").getAsInt();consume.accept(text(chunk,binary?"base64":"text",""));offset+=count;if(flag(chunk,"complete"))break;if(count==0)throw new IOException("Large value read made no progress.");}
    }
    String spreadsheetText(SqlTab tab,JsonElement value)throws Exception {
        if(value instanceof JsonObject item&&text(item,"kind","").equals("lob")){var text=new StringBuilder();chunks(tab,item,chunk->{if(text.length()+chunk.length()>32767)throw new IOException("Excel cells support at most 32,767 characters. Export CSV instead.");text.append(chunk);});return text.toString();}
        String text=scalar(value);if(text.length()>32767)throw new IOException("Excel cells support at most 32,767 characters. Export CSV instead.");return text;
    }
}
