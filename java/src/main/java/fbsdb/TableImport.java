package fbsdb;

import com.google.gson.*;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import static fbsdb.Contract.*;

/**
 * Loads a CSV or XLSX file into a table through the tab's own session and never commits.
 * A run that stops, fails or is cancelled goes back to the savepoint before its first row.
 */
final class TableImport {
    private static final int BATCH=500,SAMPLE=1000;
    interface Picker {Path choose()throws Exception;}
    Picker picker=WindowsDesktop::pickImport;
    private final SqlTab tab;
    private record Chosen(Path path,long size,long modified){}
    private volatile Chosen chosen;
    private volatile boolean running,cancelled;
    TableImport(SqlTab tab){this.tab=tab;}
    void close(){cancel();chosen=null;}
    void cancel(){if(!running)return;cancelled=true;var active=tab.active;if(active!=null)try{active.cancel();}catch(SQLException ignored){/* The loop checks the flag too. */}}

    private static Chosen describe(Path path)throws IOException{return new Chosen(path,Files.size(path),Files.getLastModifiedTime(path).toMillis());}
    /** The browser only ever learns the file's name; the path stays here. */
    synchronized JsonObject prepare(String command,JsonObject data) {
        try {
            if(command.equals("import.close")){chosen=null;return null;}
            if(command.equals("import.open")) {
                Path path=picker.choose();if(path==null)return object("type","import.preview","cancelled",true);
                chosen=describe(path.toAbsolutePath().normalize());
            }
            if(chosen==null)throw new IOException("Choose a file first.");
            return preview(data.get("options") instanceof JsonObject options?options:new JsonObject());
        }catch(Exception e){return object("type","import.preview","error",Objects.toString(e.getMessage(),e.getClass().getSimpleName()));}
    }
    private record Reading(ImportFile.Rows rows,String sheet,String delimiter,String encoding){}
    private Reading read(JsonObject options)throws IOException {
        Path file=chosen.path;
        if(ImportFile.spreadsheet(file)){String sheet=text(options,"sheet","");if(sheet.isBlank())sheet=ImportFile.sheets(file).getFirst();return new Reading(ImportFile.xlsx(file,sheet),sheet,null,null);}
        Charset charset=ImportFile.charset(file,text(options,"encoding","auto"));
        String wanted=text(options,"delimiter","auto");
        char delimiter=switch(wanted){case "auto"->ImportFile.delimiter(file,charset);case "tab"->'\t';case ",",";","|"->wanted.charAt(0);default->throw new IOException("Unsupported delimiter.");};
        return new Reading(ImportFile.csv(file,delimiter,charset),null,delimiter=='\t'?"tab":String.valueOf(delimiter),charset.name().toLowerCase(Locale.ROOT));
    }
    private static boolean header(JsonObject options){return !options.has("header")||options.get("header").getAsBoolean();}
    private JsonObject preview(JsonObject options)throws IOException {
        var reading=read(options);var sample=new ArrayList<String[]>();String[] names=null;boolean more=false;
        try(var rows=reading.rows) {
            if(header(options))names=rows.next();
            for(String[] row;(row=rows.next())!=null;){if(sample.size()==SAMPLE){more=true;break;}sample.add(row);}
        }
        int width=names==null?0:names.length;for(var row:sample)width=Math.max(width,row.length);
        if(width==0)throw new IOException("The file has no rows.");
        var columns=new JsonArray();var used=new HashSet<String>();
        for(int i=0;i<width;i++) {
            String name=names!=null&&i<names.length&&names[i]!=null?names[i].strip():"";if(name.isEmpty())name="Column "+(i+1);
            String unique=name;for(int copy=2;!used.add(unique.toUpperCase(Locale.ROOT));copy++)unique=name+" "+copy;
            var values=new ArrayList<String>();for(var row:sample)values.add(i<row.length?row[i]:null);
            var column=infer(values);column.addProperty("name",unique);columns.add(column);
        }
        var shown=new JsonArray();
        for(var row:sample.subList(0,Math.min(50,sample.size()))){var cells=new JsonArray();for(int i=0;i<width;i++){String value=i<row.length?row[i]:null;cells.add(value!=null&&value.length()>500?value.substring(0,500)+"…":value);}shown.add(cells);}
        return object("type","import.preview","fileName",chosen.path.getFileName().toString(),"bytes",chosen.size,"format",ImportFile.spreadsheet(chosen.path)?"xlsx":"csv",
            "sheets",ImportFile.spreadsheet(chosen.path)?ImportFile.sheets(chosen.path):List.of(),"sheet",reading.sheet,"delimiter",reading.delimiter,"encoding",reading.encoding,"header",header(options),
            "columns",columns,"rows",shown,"sampled",sample.size(),"more",more);
    }

    // ---- Guessing types ----

    private static final Pattern PLAIN=Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?"),COMMA=Pattern.compile("[+-]?\\d+,\\d+"),
        GROUPED=Pattern.compile("[+-]?\\d{1,3}(?:,\\d{3})+(?:\\.\\d+)?"),GROUPED_COMMA=Pattern.compile("[+-]?\\d{1,3}(?:\\.\\d{3})+(?:,\\d+)?"),
        DATE=Pattern.compile("(\\d{4})([-./])(\\d{1,2})\\2(\\d{1,2})(.*)|(\\d{1,2})([-./])(\\d{1,2})\\7(\\d{4})(.*)"),TIME=Pattern.compile("([ T])\\d{1,2}:\\d{2}(:\\d{2}(\\.\\d{1,9})?)?");
    static JsonObject infer(List<String> values) {
        int length=0,digits=0,scale=0,seen=0;boolean number=true,comma=true,date=true,fraction=false;String mask=null;boolean dayFirst=false,monthFirst=false,empty=false;
        for(String raw:values) {
            if(raw==null||raw.isBlank()){empty=true;continue;}
            seen++;length=Math.max(length,raw.length());String value=raw.strip();
            // A code such as 007 loses its zeros as a number.
            boolean code=value.matches("[+-]?0\\d.*");
            if(number&&(code||!PLAIN.matcher(value).matches()))number=false;
            if(comma&&(code||!COMMA.matcher(value).matches()&&!value.matches("[+-]?\\d+")))comma=false;
            if(number||comma){var n=new BigDecimal(value.replace(',','.')).stripTrailingZeros();scale=Math.max(scale,Math.max(0,n.scale()));digits=Math.max(digits,n.precision()-n.scale());}
            if(date) {
                var match=DATE.matcher(value);
                if(!match.matches()){date=false;continue;}
                boolean yearFirst=match.group(1)!=null;String separator=yearFirst?match.group(2):match.group(7),rest=yearFirst?match.group(5):match.group(10),time="";
                if(!rest.isEmpty()){var clock=TIME.matcher(rest);if(!clock.matches()){date=false;continue;}time=(clock.group(1).equals("T")?"\"T\"":" ")+"HH24:MI"+(clock.group(2)==null?"":":SS")+(clock.group(3)==null?"":".FF");if(clock.group(3)!=null)fraction=true;}
                if(!yearFirst){if(Integer.parseInt(match.group(6))>12)dayFirst=true;if(Integer.parseInt(match.group(8))>12)monthFirst=true;}
                String form=(yearFirst?"YYYY"+separator+"MM"+separator+"DD":"#"+separator+"#"+separator+"YYYY")+time;
                if(mask==null)mask=form;else if(!mask.equals(form))date=false;
            }
        }
        String type="VARCHAR2",format=null;
        if(seen>0&&date&&!(dayFirst&&monthFirst)){type=fraction?"TIMESTAMP":"DATE";format=mask;if(mask.startsWith("#"))format=mask.replaceFirst("#",monthFirst?"MM":"DD").replaceFirst("#",monthFirst?"DD":"MM");}
        else if(seen>0&&(number||comma)&&digits+scale<=38)type="NUMBER";
        return object("type",type,"format",format,"length",length,"digits",digits,"scale",scale,"decimalComma",type.equals("NUMBER")&&!number,"empty",empty||seen==0);
    }
    static BigDecimal number(String text,boolean decimalComma) {
        String value=text.strip().replace("\u00a0","").replace("\u202f","");
        if(decimalComma){if(GROUPED_COMMA.matcher(value).matches())value=value.replace(".","");else if(value.indexOf('.')>=0)throw new NumberFormatException();value=value.replace(',','.');}
        else if(GROUPED.matcher(value).matches())value=value.replace(",","");
        if(!PLAIN.matcher(value).matches())throw new NumberFormatException();
        var number=new BigDecimal(value);if(Math.abs((long)number.scale())>200)throw new NumberFormatException();return number;
    }

    // ---- Loading ----

    private record Target(int source,String name,String type,String format,boolean decimalComma,boolean trim){}
    private static final class BadRow extends Exception {BadRow(String message){super(message);}}
    JsonObject run(JsonObject data,Consumer<JsonObject> progress)throws SQLException {
        if(chosen==null)throw new SQLException("Choose a file first.");
        if(tab.analysisReadOnly())throw new SQLException("Read-only analysis permits SELECT queries only.");
        if(tab.autoCommit)throw new SQLException("Turn off auto-commit first: an import waits for your Commit or Rollback.");
        try{if(!describe(chosen.path).equals(chosen))throw new SQLException("The file changed after its preview. Choose it again.");}
        catch(IOException e){throw new SQLException("The file can no longer be read. Choose it again.");}
        String owner=text(data,"owner",""),table=text(data,"table","");
        if(owner.isBlank())owner=new OracleMetadata(tab,new OracleMetadata.Operation()).currentSchema();
        var targets=targets(owner,table,data.getAsJsonArray("columns"));
        var options=data.get("options") instanceof JsonObject value?value:new JsonObject();
        boolean skip="skip".equals(text(data,"onError","stop"));int maxErrors=Math.clamp(data.has("maxErrors")?data.get("maxErrors").getAsInt():100,1,10000);
        var names=new StringJoiner(",");var values=new StringJoiner(",");
        for(var target:targets) {
            names.add(DatabaseTools.quoted(target.name));
            values.add(switch(target.type){case "DATE"->"TO_DATE(?,?)";case "TIMESTAMP"->"TO_TIMESTAMP(?,?)";case "TIMESTAMP TZ"->"TO_TIMESTAMP_TZ(?,?)";case "RAW"->"HEXTORAW(?)";default->"?";});
        }
        String sql="INSERT INTO "+DatabaseTools.quoted(owner)+"."+DatabaseTools.quoted(table)+" ("+names+") VALUES ("+values+")";
        tab.refreshPending();boolean earlier=tab.pending;long start=System.nanoTime(),inserted=0,read=0;int failures=0;var errors=new JsonArray();String stop=null;
        cancelled=false;running=true;
        try {
            tab.control("SAVEPOINT fbsdb_import",30);tab.pending=true;
            try(var rows=read(options).rows;var statement=tab.connection.prepareStatement(sql)) {
                if(header(options))rows.next();
                statement.setQueryTimeout(300);
                var batch=new ArrayList<String[]>();var lines=new ArrayList<Long>();boolean end=false;
                while(!end&&stop==null) {
                    batch.clear();lines.clear();
                    while(batch.size()<BATCH) {String[] row=rows.next();if(row==null){end=true;break;}batch.add(row);lines.add(rows.line());}
                    if(batch.isEmpty())break;
                    check();read+=batch.size();
                    if(whole(statement,targets,batch))inserted+=batch.size();
                    else for(int i=0;i<batch.size()&&stop==null;i++) {
                        check();String problem=null;
                        try{bind(statement,targets,batch.get(i));tab.active=statement;statement.executeUpdate();inserted++;}
                        catch(BadRow e){problem=e.getMessage();}
                        catch(SQLException e){if(cancelled||tab.connectionLost(e))throw e;problem=e.getMessage().strip();}
                        finally{tab.active=null;}
                        if(problem==null)continue;
                        failures++;if(errors.size()<1000)errors.add(object("line",lines.get(i),"message",problem));
                        if(!skip)stop="Stopped at line "+lines.get(i)+".";
                        else if(failures>maxErrors)stop="Stopped: more than "+maxErrors+" rows could not be loaded.";
                    }
                    progress.accept(object("type","import.progress","read",read,"inserted",inserted,"failed",failures));
                }
            }
        }catch(SQLException e) {
            if(tab.connectionLost(e)){tab.discardConnection();return completed(0,read,failures,errors,"The connection was lost. Oracle rolled the import back.",start,true,false);}
            stop=cancelled?"Cancelled.":e.getMessage().strip();
        }catch(IOException|RuntimeException e){stop=cancelled?"Cancelled.":Objects.toString(e.getMessage(),"The file could not be read.");}
        finally{running=false;tab.active=null;}
        if(stop==null&&inserted>0)return completed(inserted,read,failures,errors,null,start,false,false);
        try {
            tab.control("ROLLBACK TO SAVEPOINT fbsdb_import",300);
            // Nothing else was open, so the empty transaction ends too.
            if(!earlier)tab.connection.rollback();
            tab.pending=earlier;
        }catch(SQLException e) {
            if(tab.connectionLost(e)){tab.discardConnection();return completed(0,read,failures,errors,"The connection was lost. Oracle rolled the import back.",start,true,false);}
            return completed(inserted,read,failures,errors,Objects.toString(stop,"")+" The loaded rows could not be removed automatically; use Rollback. "+e.getMessage(),start,false,true);
        }
        return completed(0,read,failures,errors,stop==null?"No row was loaded.":stop+" No row was kept.",start,false,false);
    }
    private JsonObject completed(long inserted,long read,int failed,JsonArray errors,String error,long start,boolean lost,boolean left) {
        var reply=object("type","import.completed","inserted",inserted,"read",read,"failed",failed,"errors",errors,"error",error,"rowsLeft",left,"elapsedMs",(System.nanoTime()-start)/1_000_000,"transactionPending",tab.pending);
        if(lost)reply.addProperty("connected",false);return reply;
    }
    private void check()throws SQLException{if(cancelled)throw new SQLException("Import cancelled.","57014",1013);}
    /** The fast way: a full batch. When any row of it fails, all of it is undone and the caller loads row by row. */
    private boolean whole(PreparedStatement statement,List<Target> targets,List<String[]> batch)throws SQLException {
        tab.control("SAVEPOINT fbsdb_import_batch",30);
        try {
            statement.clearBatch();for(var row:batch){bind(statement,targets,row);statement.addBatch();}
            tab.active=statement;statement.executeBatch();return true;
        }catch(BadRow e){statement.clearBatch();return false;}
        catch(SQLException e) {
            if(cancelled||tab.connectionLost(e))throw e;
            statement.clearBatch();tab.active=null;tab.control("ROLLBACK TO SAVEPOINT fbsdb_import_batch",300);return false;
        }finally{tab.active=null;}
    }
    private static void bind(PreparedStatement statement,List<Target> targets,String[] row)throws SQLException,BadRow {
        int index=1;
        for(var target:targets) {
            String value=target.source<row.length?row[target.source]:null;
            if(value!=null&&target.trim)value=value.strip();
            if(value!=null&&value.isEmpty())value=null;
            switch(target.type) {
                case "NUMBER" -> {
                    if(value==null||value.isBlank())statement.setNull(index++,Types.NUMERIC);
                    else try{statement.setBigDecimal(index++,number(value,target.decimalComma));}
                    catch(NumberFormatException e){throw new BadRow(target.name+": \""+(value.length()>60?value.substring(0,60)+"…":value)+"\" is not a number.");}
                }
                case "DATE","TIMESTAMP","TIMESTAMP TZ" -> {statement.setString(index++,value==null||value.isBlank()?null:value.strip());statement.setString(index++,target.format);}
                case "NCHAR" -> statement.setNString(index++,value);
                default -> statement.setString(index++,value);
            }
        }
    }
    private List<Target> targets(String owner,String table,JsonArray wanted)throws SQLException {
        var types=new HashMap<String,String>();
        new OracleMetadata(tab,new OracleMetadata.Operation()).read("SELECT column_name,data_type FROM all_tab_cols WHERE owner=? AND table_name=? AND hidden_column='NO' AND virtual_column='NO'",List.of(owner,table),r->types.put(r.getString(1),r.getString(2)));
        if(types.isEmpty())throw new SQLException("The table "+owner+"."+table+" was not found.");
        var targets=new ArrayList<Target>();var used=new HashSet<String>();
        for(var item:wanted) {
            var column=item.getAsJsonObject();String name=text(column,"name",""),type=types.get(name),format=text(column,"format","");int source=column.get("source").getAsInt();
            if(type==null)throw new SQLException("The table has no writable column named "+name+".");
            if(!used.add(name))throw new SQLException("The column "+name+" is chosen twice.");if(source<0)throw new SQLException("Invalid source column.");
            String kind=type.equals("DATE")?"DATE":type.startsWith("TIMESTAMP")?type.contains("TIME ZONE")?"TIMESTAMP TZ":"TIMESTAMP":Set.of("NUMBER","FLOAT","BINARY_FLOAT","BINARY_DOUBLE").contains(type)?"NUMBER"
                :Set.of("RAW","LONG RAW").contains(type)?"RAW":Set.of("NVARCHAR2","NCHAR","NCLOB").contains(type)?"NCHAR":Set.of("VARCHAR2","CHAR","CLOB","LONG").contains(type)||type.startsWith("INTERVAL")?"TEXT":null;
            if(kind==null)throw new SQLException("The column "+name+" has the type "+type+", which a file cannot fill.");
            if(Set.of("DATE","TIMESTAMP","TIMESTAMP TZ").contains(kind)&&format.isBlank())throw new SQLException("Choose a date format for "+name+".");
            targets.add(new Target(source,name,kind,format,column.has("decimalComma")&&column.get("decimalComma").getAsBoolean(),column.has("trim")&&column.get("trim").getAsBoolean()));
        }
        if(targets.isEmpty())throw new SQLException("Choose at least one column.");return targets;
    }
}
