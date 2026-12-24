package fbsdb;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import static fbsdb.Contract.*;

/**
 * Sessions, top SQL, invalid objects, source search, jobs, storage, schema snapshots and DDL files.
 * Everything here runs in a second session of the tab's profile: it never waits for the tab's statement, never sees or
 * ends the tab's transaction, and a failure here never costs the tab its connection.
 */
final class DatabaseTools {
    private static final int ROWS=1000;
    private static final Set<Integer> NO_ACCESS=Set.of(942,1031,41900);
    private static final Set<String> COMPILABLE=Set.of("VIEW","MATERIALIZED VIEW","SYNONYM","PROCEDURE","FUNCTION","PACKAGE","PACKAGE BODY","TRIGGER","TYPE","TYPE BODY");
    private static final Set<String> SOURCES=Set.of("PROCEDURE","FUNCTION","PACKAGE","PACKAGE BODY","TRIGGER","TYPE","TYPE BODY");
    private final SqlTab tab;
    /** Lets the dictionary readers use the second session. Created on first use: every tab owns a DatabaseTools. */
    private SqlTab reader;
    private volatile OracleMetadata.Operation operation;
    private volatile Connection connection;
    private volatile boolean aborted;
    DatabaseTools(SqlTab tab){this.tab=tab;}

    JsonObject dispatch(String cmd,JsonObject data,Consumer<JsonObject> progress) {
        if(cmd.equals("db.cancel")){cancel();return null;}
        synchronized(this) {
            try {
                if(cmd.equals("db.close")){close();return null;}
                var running=new OracleMetadata.Operation();operation=running;
                open();
                var read=new OracleMetadata(reader,running);
                var result=switch(cmd) {
                    case "db.sessions" -> sessions(read);
                    case "db.endSession" -> endSession(data);
                    case "db.topSql" -> topSql(read,data);
                    case "db.sqlDetails" -> sqlDetails(read,data);
                    case "db.invalid" -> object("objects",invalid(read,owner(read,data)));
                    case "db.recompile" -> recompile(read,running,data,progress);
                    case "db.search" -> search(read,data);
                    case "db.jobs" -> jobs(read,owner(read,data));
                    case "db.jobRuns" -> jobRuns(read,data);
                    case "db.storage" -> storage(read,owner(read,data));
                    case "db.snapshot" -> new SchemaSnapshot(read,owner(read,data)).load();
                    case "db.sources" -> sources(read,data);
                    case "db.exportDdl" -> exportDdl(read,running,data,progress);
                    default -> throw new SQLException("Unknown database tool.");
                };
                result.addProperty("type","db.result");result.addProperty("command",cmd);
                return result;
            }catch(Exception e) {
                boolean cancelled=operation!=null&&operation.cancelled;
                if(e instanceof SQLException failure&&(failure instanceof SQLRecoverableException||failure instanceof SQLNonTransientConnectionException))close();
                return object("type","db.result","command",cmd,"cancelled",cancelled,"error",cancelled?"Cancelled.":Objects.toString(e.getMessage(),e.getClass().getSimpleName()).strip());
            }finally{operation=null;}
        }
    }

    private void open()throws SQLException {
        if(connection!=null&&!connection.isClosed())return;
        if(tab.connection==null)throw new SQLException("Connect this tab to Oracle first.");
        aborted=false;
        var next=tab.debugger.openAnother();
        // The tab may have been closed or reconnected while this session was opening.
        if(aborted){next.close();throw new SQLException("The tab was disconnected.");}
        if(reader==null)reader=new SqlTab();
        connection=next;reader.connection=next;reader.profileId=tab.profileId;
        next.setNetworkTimeout(Runnable::run,330_000);
        try(var call=next.prepareCall("BEGIN DBMS_APPLICATION_INFO.SET_MODULE('fbsDB database tools',NULL); END;")){call.setQueryTimeout(5);call.execute();}
        catch(SQLException ignored){/* Only a label for other tools. */}
    }
    private void close() {
        var db=connection;connection=null;
        if(db!=null)try{db.close();}catch(SQLException ignored){}
    }
    private void cancel(){var running=operation;if(running!=null)try{running.cancel();}catch(SQLException ignored){/* The operation checks the flag too. */}}
    /** Called without the lock: a blocked call must not hold up closing the tab. */
    void abort() {
        aborted=true;var running=operation;if(running!=null)running.cancelled=true;
        var db=connection;connection=null;
        if(db!=null)try{db.abort(Runnable::run);}catch(SQLException ignored){}
    }

    private static boolean noAccess(SQLException e){return NO_ACCESS.contains(e.getErrorCode());}
    private static String owner(OracleMetadata read,JsonObject data)throws SQLException {
        String owner=text(data,"owner","");return owner.isBlank()?read.currentSchema():owner;
    }
    static String quoted(String name)throws SQLException {
        if(name.isEmpty()||name.length()>128||name.indexOf('"')>=0||name.indexOf('\0')>=0)throw new SQLException("Invalid Oracle name.");
        return '"'+name+'"';
    }
    /** A row as an object whose fields are the lower-case column aliases. */
    private static JsonObject row(ResultSet r)throws SQLException {
        var meta=r.getMetaData();var item=new JsonObject();
        for(int i=1;i<=meta.getColumnCount();i++) {
            String name=meta.getColumnLabel(i).toLowerCase(Locale.ROOT);
            if(Set.of(Types.NUMERIC,Types.DECIMAL,Types.INTEGER,Types.BIGINT,Types.DOUBLE,Types.FLOAT).contains(meta.getColumnType(i))){var n=r.getBigDecimal(i);item.add(name,n==null?JsonNull.INSTANCE:new JsonPrimitive(n));}
            else{String value=r.getString(i);item.add(name,value==null?JsonNull.INSTANCE:new JsonPrimitive(value));}
        }
        return item;
    }
    private static JsonArray rows(OracleMetadata read,String sql,List<String> parameters,int timeout)throws SQLException {
        var items=new JsonArray();read.read(sql,parameters,r->items.add(row(r)),timeout);return items;
    }

    // ---- Sessions and locks ----

    private JsonObject sessions(OracleMetadata read)throws SQLException {
        String columns="""
            s.sid,s.serial# serial,s.username,s.schemaname,s.status,s.osuser,s.machine,s.program,s.module,s.action,s.sql_id,s.event,s.wait_class,
            s.state,s.seconds_in_wait,s.last_call_et,TO_CHAR(s.logon_time,'YYYY-MM-DD HH24:MI:SS') logon_time,s.blocking_session,
            CASE WHEN s.taddr IS NOT NULL THEN 1 ELSE 0 END in_transaction,
            CASE WHEN s.blocking_session IS NOT NULL AND s.row_wait_obj#>0 THEN (SELECT o.owner||'.'||o.object_name FROM all_objects o WHERE o.object_id=s.row_wait_obj# AND ROWNUM=1) END wait_object,
            """;
        JsonArray items;boolean cluster=true;
        try {
            items=rows(read,"SELECT s.inst_id,"+columns+"""
                s.blocking_instance,(SELECT SUBSTR(q.sql_text,1,1000) FROM gv$sql q WHERE q.inst_id=s.inst_id AND q.sql_id=s.sql_id AND q.child_number=s.sql_child_number AND ROWNUM=1) sql_text,
                (SELECT MAX(p.spid) FROM gv$process p WHERE p.inst_id=s.inst_id AND p.addr=s.paddr) spid
                FROM gv$session s WHERE s.type='USER' ORDER BY s.status,s.last_call_et FETCH FIRST 2000 ROWS ONLY
                """,List.of(),30);
        }catch(SQLException e) {
            if(!noAccess(e))throw e;
            cluster=false;
            try {
                items=rows(read,"SELECT 1 inst_id,"+columns+"""
                    1 blocking_instance,(SELECT SUBSTR(q.sql_text,1,1000) FROM v$sql q WHERE q.sql_id=s.sql_id AND q.child_number=s.sql_child_number AND ROWNUM=1) sql_text,
                    CAST(NULL AS VARCHAR2(24)) spid
                    FROM v$session s WHERE s.type='USER' ORDER BY s.status,s.last_call_et FETCH FIRST 2000 ROWS ONLY
                    """,List.of(),30);
            }catch(SQLException again) {
                if(noAccess(again))throw new SQLException("This account cannot read V$SESSION and V$SQL. A database administrator can allow it with: GRANT SELECT_CATALOG_ROLE TO <user>.");
                throw again;
            }
        }
        var locks=new JsonArray();String lockError=null;
        try {
            locks=rows(read,(cluster?"SELECT l.inst_id,":"SELECT 1 inst_id,")+"""
                l.session_id sid,o.owner,o.object_name,o.object_type,
                DECODE(l.locked_mode,0,'None',1,'Null',2,'Row share',3,'Row exclusive',4,'Share',5,'Share row exclusive',6,'Exclusive',TO_CHAR(l.locked_mode)) lock_mode
                """+(cluster?"FROM gv$locked_object l":"FROM v$locked_object l")+" JOIN all_objects o ON o.object_id=l.object_id ORDER BY o.owner,o.object_name,l.session_id FETCH FIRST 1000 ROWS ONLY",List.of(),30);
        }catch(SQLException e){if(!noAccess(e))throw e;lockError="This account cannot read V$LOCKED_OBJECT; locked objects are not listed.";}
        return object("sessions",items,"locks",locks,"lockError",lockError,"own",List.of(sid(tab),sid(reader)),"production",tab.production);
    }
    /** The tab's own number comes from memory: asking its session would wait for the statement it is running. */
    private static String sid(SqlTab owner) {
        try{return owner.connection==null?"":Objects.toString(owner.connection.unwrap(oracle.jdbc.OracleConnection.class).getServerSessionInfo().getProperty("AUTH_SESSION_ID"),"");}
        catch(SQLException|RuntimeException e){return "";}
    }
    private JsonObject endSession(JsonObject data)throws SQLException {
        int sid=data.get("sid").getAsInt(),serial=data.get("serial").getAsInt(),instance=data.get("instance").getAsInt();
        if(sid<1||serial<1||instance<1)throw new SQLException("Invalid session.");
        if(Integer.toString(sid).equals(sid(reader)))throw new SQLException("This is the session of the database tools themselves.");
        boolean statement="statement".equals(text(data,"mode",""));
        // CANCEL SQL ends only the running statement; the session and its transaction stay.
        String sql=statement?"ALTER SYSTEM CANCEL SQL '"+sid+", "+serial+", @"+instance+"'":"ALTER SYSTEM KILL SESSION '"+sid+","+serial+",@"+instance+"' IMMEDIATE";
        try{reader.control(sql,60);}
        catch(SQLException e) {
            if(e.getErrorCode()==31)return object("message","Oracle marked session "+sid+" for ending; it disappears when its rollback is done.");
            if(e.getErrorCode()==1031)throw new SQLException("This account lacks ALTER SYSTEM, which ending sessions and statements needs.");
            if(statement&&Set.of(2065,2000).contains(e.getErrorCode()))throw new SQLException("Cancelling one statement needs Oracle 18c or later.");
            throw e;
        }
        return object("message",(statement?"Cancelled the running statement of session ":"Ended session ")+sid+".");
    }

    // ---- SQL in the shared pool ----

    private JsonObject topSql(OracleMetadata read,JsonObject data)throws SQLException {
        String order=switch(text(data,"order","elapsed")) {
            case "cpu" -> "cpu_time";case "gets" -> "buffer_gets";case "reads" -> "disk_reads";case "executions" -> "executions";
            case "average" -> "elapsed_time/GREATEST(executions,1)";case "recent" -> "last_active_time";default -> "elapsed_time";
        };
        String schema=text(data,"schema",""),filter=text(data,"text","");
        var parameters=new ArrayList<String>();var where=new StringBuilder("command_type IN (2,3,6,7,47,189)");
        if(!schema.isBlank()){where.append(" AND parsing_schema_name=?");parameters.add(schema);}
        else where.append(" AND parsing_schema_name NOT IN ('SYS','SYSTEM')");
        if(!filter.isBlank()){where.append(" AND UPPER(sql_text) LIKE '%'||UPPER(?)||'%'");parameters.add(filter.strip());}
        try {
            return object("statements",rows(read,"""
                SELECT sql_id,parsing_schema_name schema_name,module,SUBSTR(sql_text,1,1000) sql_text,executions,ROUND(elapsed_time/1000,1) elapsed_ms,
                ROUND(cpu_time/1000,1) cpu_ms,buffer_gets,disk_reads,rows_processed,version_count,plan_hash_value,
                TO_CHAR(last_active_time,'YYYY-MM-DD HH24:MI:SS') last_active FROM v$sqlarea WHERE
                """+where+" ORDER BY "+order+" DESC NULLS LAST FETCH FIRST 100 ROWS ONLY",parameters,60));
        }catch(SQLException e){if(noAccess(e))throw new SQLException("This account cannot read V$SQLAREA. A database administrator can allow it with: GRANT SELECT_CATALOG_ROLE TO <user>.");throw e;}
    }
    private JsonObject sqlDetails(OracleMetadata read,JsonObject data)throws SQLException {
        String id=text(data,"sqlId","");if(!id.matches("[0-9a-z]{13}"))throw new SQLException("Invalid SQL ID.");
        String[] sql={null};
        try{read.read("SELECT sql_fulltext FROM v$sqlarea WHERE sql_id=?",List.of(id),r->sql[0]=r.getString(1),20);}
        catch(SQLException e){if(!noAccess(e))throw e;throw new SQLException("This account cannot read V$SQLAREA.");}
        if(sql[0]==null)throw new SQLException("The statement is no longer in the shared pool.");
        var lines=new JsonArray();String planError=null;
        try{read.read("SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY_CURSOR(?,NULL,'TYPICAL ALLSTATS LAST'))",List.of(id),r->{if(lines.size()<5000)lines.add(Objects.toString(r.getString(1),""));},30);}
        catch(SQLException e){if(operation.cancelled)throw e;planError=e.getMessage();}
        return object("sqlId",id,"sql",sql[0],"plan",lines,"planError",planError);
    }

    // ---- Invalid objects ----

    private static JsonArray invalid(OracleMetadata read,String owner)throws SQLException {
        var items=rows(read,"""
            SELECT owner,object_name name,object_type type,TO_CHAR(last_ddl_time,'YYYY-MM-DD HH24:MI:SS') last_ddl FROM all_objects
            WHERE owner=? AND status='INVALID' AND object_type IN ('VIEW','MATERIALIZED VIEW','SYNONYM','PROCEDURE','FUNCTION','PACKAGE','PACKAGE BODY','TRIGGER','TYPE','TYPE BODY')
            ORDER BY object_type,object_name FETCH FIRST 1000 ROWS ONLY
            """,List.of(owner),30);
        var errors=new HashMap<String,JsonArray>();
        if(!items.isEmpty())read.read("""
            SELECT name,type,line,position,text FROM all_errors WHERE owner=? AND attribute='ERROR' ORDER BY name,type,sequence FETCH FIRST 5000 ROWS ONLY
            """,List.of(owner),r->{
                var list=errors.computeIfAbsent(r.getString(2)+"."+r.getString(1),key->new JsonArray());
                if(list.size()<20)list.add(object("line",r.getInt(3),"position",r.getInt(4),"text",r.getString(5).strip()));
            },30);
        for(var value:items){var item=value.getAsJsonObject();item.add("errors",errors.getOrDefault(text(item,"type","")+"."+text(item,"name",""),new JsonArray()));}
        return items;
    }
    static String compileStatement(String owner,String name,String type)throws SQLException {
        if(!COMPILABLE.contains(type))throw new SQLException("Objects of type "+type+" cannot be compiled here.");
        String target=quoted(owner)+"."+quoted(name);
        if(type.equals("SYNONYM"))return owner.equals("PUBLIC")?"ALTER PUBLIC SYNONYM "+quoted(name)+" COMPILE":"ALTER SYNONYM "+target+" COMPILE";
        if(type.endsWith(" BODY"))return "ALTER "+type.substring(0,type.length()-5)+" "+target+" COMPILE BODY REUSE SETTINGS";
        return "ALTER "+type+" "+target+" COMPILE"+(SOURCES.contains(type)?(Set.of("PACKAGE","TYPE").contains(type)?" SPECIFICATION":"")+" REUSE SETTINGS":"");
    }
    private JsonObject recompile(OracleMetadata read,OracleMetadata.Operation running,JsonObject data,Consumer<JsonObject> progress)throws SQLException {
        var wanted=data.getAsJsonArray("objects");if(wanted.isEmpty()||wanted.size()>1000)throw new SQLException("Choose between 1 and 1000 objects.");
        var left=new ArrayList<JsonObject>();for(var value:wanted)left.add(value.getAsJsonObject());
        var order=List.of("TYPE","PACKAGE","SYNONYM","VIEW","FUNCTION","PROCEDURE","MATERIALIZED VIEW","TYPE BODY","PACKAGE BODY","TRIGGER");
        left.sort(Comparator.comparingInt(o->order.indexOf(text(o,"type",""))));
        int total=left.size(),compiled=0;var failures=new LinkedHashMap<JsonObject,String>();
        // An object can depend on another one of the list, so passes repeat while they still make progress.
        for(int pass=0;pass<5&&!left.isEmpty();pass++) {
            var remaining=new ArrayList<JsonObject>();failures.clear();
            for(var item:left) {
                running.check();
                String owner=text(item,"owner",""),name=text(item,"name",""),type=text(item,"type","");
                progress.accept(object("type","db.progress","command","db.recompile","done",compiled,"total",total,"message",type+" "+owner+"."+name));
                String problem=null;
                try(var statement=reader.connection.createStatement()){running.statement=statement;statement.setQueryTimeout(120);statement.execute(compileStatement(owner,name,type));}
                catch(SQLException e){if(running.cancelled)throw e;if(e.getErrorCode()!=24344)problem=e.getMessage().strip();}
                finally{running.statement=null;}
                String[] status={null};
                read.read("SELECT status FROM all_objects WHERE owner=? AND object_name=? AND object_type=?",List.of(owner,name,type),r->status[0]=r.getString(1));
                if("VALID".equals(status[0]))compiled++;else{remaining.add(item);failures.put(item,problem);}
            }
            if(remaining.size()==left.size()){left=remaining;break;}
            left=remaining;
        }
        var failed=new JsonArray();for(var entry:failures.entrySet()){var item=entry.getKey().deepCopy();item.addProperty("message",entry.getValue());failed.add(item);}
        return object("compiled",compiled,"total",total,"failed",failed);
    }

    // ---- Search in the database ----

    private JsonObject search(OracleMetadata read,JsonObject data)throws SQLException {
        String term=text(data,"text","");if(term.strip().length()<2||term.length()>200)throw new SQLException("Enter between 2 and 200 characters.");
        String owner=text(data,"owner","");boolean exact=flag(data,"caseSensitive"),word=flag(data,"wholeWord");
        var kinds=new HashSet<String>();for(var value:data.getAsJsonArray("kinds"))kinds.add(value.getAsString());
        var pattern=Pattern.compile((word?"(?<![\\p{L}\\p{N}_$#])":"")+Pattern.quote(term)+(word?"(?![\\p{L}\\p{N}_$#])":""),exact?0:Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE);
        String scope=owner.isBlank()?" IN (SELECT username FROM all_users WHERE oracle_maintained='N')":"=?";
        var parameters=new ArrayList<String>();if(!owner.isBlank())parameters.add(owner);
        var found=new JsonArray();boolean[] truncated={false};
        java.util.function.BiConsumer<String,JsonObject> add=(text,item)->{
            var match=pattern.matcher(text);if(!match.find())return;
            if(found.size()>=ROWS){truncated[0]=true;return;}
            int start=Math.max(0,match.start()-120);
            item.addProperty("column",match.start()+1);item.addProperty("text",text.substring(start,Math.min(text.length(),match.end()+200)).strip());found.add(item);
        };
        String limit=" FETCH FIRST "+(ROWS*5)+" ROWS ONLY";
        if(kinds.contains("source")) {
            var p=new ArrayList<>(parameters);p.add(term);
            read.read("SELECT owner,name,type,line,text FROM all_source WHERE owner"+scope+" AND "+contains("text",exact)+" ORDER BY owner,name,type,line"+limit,p,
                r->add.accept(r.getString(5),object("kind","source","owner",r.getString(1),"name",r.getString(2),"type",r.getString(3),"line",r.getInt(4))),120);
        }
        if(kinds.contains("views")) {
            read.read("SELECT owner,view_name,text FROM all_views WHERE owner"+scope+" ORDER BY owner,view_name",parameters,r->{
                String text=Objects.toString(r.getString(3),"");var lines=text.split("\n",-1);
                for(int i=0;i<lines.length;i++)add.accept(lines[i],object("kind","view","owner",r.getString(1),"name",r.getString(2),"type","VIEW","line",i+1));
            },120);
        }
        if(kinds.contains("names")) {
            var p=new ArrayList<>(parameters);p.add(term);
            read.read("SELECT owner,object_name,object_type FROM all_objects WHERE owner"+scope+" AND "+contains("object_name",exact)+" AND object_type NOT LIKE '%PARTITION' AND object_type<>'LOB' ORDER BY owner,object_name"+limit,p,
                r->add.accept(r.getString(2),object("kind","name","owner",r.getString(1),"name",r.getString(2),"type",r.getString(3))),60);
        }
        if(kinds.contains("columns")) {
            var p=new ArrayList<>(parameters);p.add(term);
            read.read("SELECT owner,table_name,column_name,data_type FROM all_tab_columns WHERE owner"+scope+" AND "+contains("column_name",exact)+" ORDER BY owner,table_name,column_id"+limit,p,
                r->add.accept(r.getString(3),object("kind","column","owner",r.getString(1),"name",r.getString(2),"type","TABLE","dataType",r.getString(4))),60);
        }
        return object("matches",found,"truncated",truncated[0]);
    }
    private static String contains(String column,boolean exact){return exact?"INSTR("+column+",?)>0":"INSTR(UPPER("+column+"),UPPER(?))>0";}
    private static boolean flag(JsonObject data,String key){return data.has(key)&&!data.get(key).isJsonNull()&&data.get(key).getAsBoolean();}

    // ---- Scheduler jobs ----

    private JsonObject jobs(OracleMetadata read,String owner)throws SQLException {
        return object("jobs",rows(read,"""
            SELECT owner,job_name name,enabled,state,job_type,job_action,program_name,schedule_type,schedule_name,repeat_interval,run_count,failure_count,
            TO_CHAR(last_start_date,'YYYY-MM-DD HH24:MI:SS') last_start,TO_CHAR(last_run_duration) last_duration,
            TO_CHAR(next_run_date,'YYYY-MM-DD HH24:MI:SS TZH:TZM') next_run,comments
            FROM all_scheduler_jobs WHERE owner=? ORDER BY job_name FETCH FIRST 1000 ROWS ONLY
            """,List.of(owner),30));
    }
    private JsonObject jobRuns(OracleMetadata read,JsonObject data)throws SQLException {
        return object("name",text(data,"name",""),"runs",rows(read,"""
            SELECT TO_CHAR(actual_start_date,'YYYY-MM-DD HH24:MI:SS') started,status,error# error_number,TO_CHAR(run_duration) duration,additional_info info
            FROM all_scheduler_job_run_details WHERE owner=? AND job_name=? ORDER BY log_date DESC FETCH FIRST 100 ROWS ONLY
            """,List.of(owner(read,data),text(data,"name","")),30));
    }

    // ---- Storage ----

    private JsonObject storage(OracleMetadata read,String owner)throws SQLException {
        String user=null;var self=new String[1];read.read("SELECT USER FROM dual",List.of(),r->self[0]=r.getString(1));user=self[0];
        String body="""
            segment_name name,segment_type type,MAX(tablespace_name) tablespace,SUM(bytes) bytes,SUM(extents) extents,COUNT(*) parts FROM %s
            GROUP BY segment_name,segment_type ORDER BY 4 DESC FETCH FIRST 500 ROWS ONLY
            """;
        JsonArray segments=new JsonArray();String segmentError=null;
        if(owner.equals(user))segments=rows(read,"SELECT "+body.formatted("user_segments"),List.of(),60);
        else try{segments=rows(read,"SELECT "+body.formatted("dba_segments WHERE owner=?"),List.of(owner),60);}
        catch(SQLException e){if(!noAccess(e))throw e;segmentError="Segment sizes of another schema need access to DBA_SEGMENTS.";}
        // LOB segments have system names; the table and column say what they hold.
        var lobs=new HashMap<String,String>();
        read.read("SELECT segment_name,table_name||'.'||column_name FROM all_lobs WHERE owner=?",List.of(owner),r->lobs.put(r.getString(1),r.getString(2)),30);
        for(var value:segments){var item=value.getAsJsonObject();String lob=lobs.get(text(item,"name",""));if(lob!=null)item.addProperty("detail",lob);}
        var tables=rows(read,"""
            SELECT table_name name,num_rows,blocks,TO_CHAR(last_analyzed,'YYYY-MM-DD HH24:MI:SS') last_analyzed,stale_stats
            FROM all_tab_statistics WHERE owner=? AND object_type='TABLE' ORDER BY num_rows DESC NULLS LAST FETCH FIRST 500 ROWS ONLY
            """,List.of(owner),60);
        JsonArray tablespaces=new JsonArray();String tablespaceError=null;
        try{tablespaces=rows(read,"""
            SELECT m.tablespace_name name,m.used_space*t.block_size used_bytes,m.tablespace_size*t.block_size total_bytes,ROUND(m.used_percent,1) used_percent
            FROM dba_tablespace_usage_metrics m JOIN dba_tablespaces t ON t.tablespace_name=m.tablespace_name ORDER BY m.used_percent DESC
            """,List.of(),30);}
        catch(SQLException e){if(!noAccess(e))throw e;tablespaceError="Tablespace use needs access to DBA_TABLESPACES and DBA_TABLESPACE_USAGE_METRICS.";}
        var recycled=owner.equals(user)?rows(read,"SELECT r.original_name name,r.type,r.droptime dropped,r.space*t.block_size bytes,r.can_undrop FROM user_recyclebin r LEFT JOIN user_tablespaces t ON t.tablespace_name=r.ts_name ORDER BY r.droptime DESC FETCH FIRST 200 ROWS ONLY",List.of(),30):new JsonArray();
        var unusable=rows(read,"SELECT index_name name,table_name,status FROM all_indexes WHERE owner=? AND status='UNUSABLE' ORDER BY index_name FETCH FIRST 200 ROWS ONLY",List.of(owner),30);
        return object("owner",owner,"segments",segments,"segmentError",segmentError,"tables",tables,"tablespaces",tablespaces,"tablespaceError",tablespaceError,"recycled",recycled,"unusable",unusable);
    }

    // ---- Sources and DDL files ----

    private JsonObject sources(OracleMetadata read,JsonObject data)throws SQLException {
        var items=data.getAsJsonArray("objects");if(items.size()>500)throw new SQLException("Choose at most 500 objects.");
        var texts=new JsonArray();ddlFormat();
        for(var value:items) {
            var item=value.getAsJsonObject();String owner=text(item,"owner",""),name=text(item,"name",""),type=text(item,"type","");String source=null,error=null;
            try{source=text(definition(read,owner,name,type),"text",null);}
            catch(SQLException e){if(operation.cancelled)throw e;error=e.getMessage();}
            texts.add(object("owner",owner,"name",name,"type",type,"text",source,"error",error));
        }
        return object("sources",texts);
    }
    private static JsonObject definition(OracleMetadata read,String owner,String name,String type)throws SQLException {
        return read.definition(owner,name,type.endsWith(" BODY")?type.substring(0,type.length()-5):type,type.endsWith(" BODY"));
    }
    /** DDL without storage clauses is what people keep under version control and run in another schema. */
    private void ddlFormat()throws SQLException {
        try(var call=reader.connection.prepareCall("""
            BEGIN
              DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SEGMENT_ATTRIBUTES',FALSE);
              DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'STORAGE',FALSE);
              DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'SQLTERMINATOR',TRUE);
              DBMS_METADATA.SET_TRANSFORM_PARAM(DBMS_METADATA.SESSION_TRANSFORM,'PRETTY',TRUE);
            END;
            """)){call.setQueryTimeout(15);call.execute();}
    }
    private static final Map<String,String> FOLDERS=new LinkedHashMap<>();
    static {
        for(String[] pair:new String[][]{{"TABLE","tables"},{"VIEW","views"},{"MATERIALIZED VIEW","materialized_views"},{"SEQUENCE","sequences"},{"SYNONYM","synonyms"},{"INDEX","indexes"},
            {"TYPE","types"},{"PACKAGE","packages"},{"PROCEDURE","procedures"},{"FUNCTION","functions"},{"TRIGGER","triggers"}})FOLDERS.put(pair[0],pair[1]);
    }
    static String fileName(String name,String extension) {
        String safe=name.replaceAll("[<>:\"/\\\\|?*\\x00-\\x1f]","_").replaceAll("[. ]+$","_");
        if(safe.matches("(?i)(CON|PRN|AUX|NUL|COM\\d|LPT\\d)(\\..*)?"))safe="_"+safe;
        return safe+extension;
    }
    interface Folder {Path choose()throws Exception;}
    Folder folder=()->WindowsDesktop.pickDirectory("Choose where the DDL files go");
    private JsonObject exportDdl(OracleMetadata read,OracleMetadata.Operation running,JsonObject data,Consumer<JsonObject> progress)throws Exception {
        String owner=owner(read,data);var types=new LinkedHashSet<String>();
        for(var value:data.getAsJsonArray("types")){String type=value.getAsString();if(!FOLDERS.containsKey(type))throw new SQLException("Objects of type "+type+" cannot be written.");types.add(type);}
        if(types.isEmpty())throw new SQLException("Choose at least one object type.");
        var objects=new ArrayList<String[]>();
        read.read("""
            SELECT object_type,object_name FROM all_objects o WHERE owner=? AND generated='N' AND secondary='N' AND object_name NOT LIKE 'BIN$%'
            AND NOT (object_type='TABLE' AND EXISTS (SELECT 1 FROM all_mviews m WHERE m.owner=o.owner AND m.container_name=o.object_name))
            AND NOT (object_type='INDEX' AND EXISTS (SELECT 1 FROM all_constraints c WHERE c.index_owner=o.owner AND c.index_name=o.object_name))
            ORDER BY object_type,object_name
            """,List.of(owner),r->{if(types.contains(r.getString(1)))objects.add(new String[]{r.getString(1),r.getString(2)});},60);
        if(objects.isEmpty())throw new SQLException("This schema has no objects of the chosen types that this account can see.");
        Path parent=folder.choose();if(parent==null)return object("cancelled",true);
        running.check();ddlFormat();
        String stamp=java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(java.time.LocalDateTime.now());
        // Always a new folder, so earlier files are never replaced.
        Path root=Files.createDirectory(parent.resolve(fileName(owner,"-"+stamp)));
        int written=0;var failed=new JsonArray();var used=new HashSet<String>();
        for(var item:objects) {
            running.check();String type=item[0],name=item[1];
            progress.accept(object("type","db.progress","command","db.exportDdl","done",written,"total",objects.size(),"message",type+" "+name));
            for(boolean body:Set.of("PACKAGE","TYPE").contains(type)?new boolean[]{false,true}:new boolean[]{false})try {
                String text=text(read.definition(owner,name,type,body),"text","");
                if(SOURCES.contains(type))text="CREATE OR REPLACE "+text.stripLeading().stripTrailing()+"\n/\n";
                else text=text.strip()+"\n";
                String extension=type.equals("PACKAGE")?body?".pkb":".pks":type.equals("TYPE")&&body?"_body.sql":".sql";
                Path directory=Files.createDirectories(root.resolve(FOLDERS.get(type)));String file=fileName(name,extension);
                // Oracle names may differ only in case; Windows file names may not.
                for(int copy=2;!used.add(directory+"/"+file.toLowerCase(Locale.ROOT));copy++)file=fileName(name+"~"+copy,extension);
                Files.writeString(directory.resolve(file),text,StandardCharsets.UTF_8,StandardOpenOption.CREATE_NEW);if(!body)written++;
            }catch(SQLException e) {
                if(running.cancelled)throw e;
                // A specification without a body is normal.
                if(!body)failed.add(object("type",type,"name",name,"message",Objects.toString(e.getMessage(),"").strip()));
            }
        }
        return object("folder",root.toString(),"written",written,"failed",failed);
    }
}
