package fbsdb;

import com.google.gson.*;
import oracle.jdbc.OraclePreparedStatement;
import java.math.BigDecimal;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import static fbsdb.Contract.*;

final class SqlTab {
    volatile Connection connection;
    volatile boolean pending;
    // DML that matches no rows still opens a transaction and locks its table. True while such statements and plain queries are
    // all that ran in it. Not rolled back unasked: a statement trigger may have written something.
    private boolean emptyTransaction;
    private static final Set<String> KEEPS_EMPTY=Set.of("sql.execute","sql.closeResult","sql.fetchNext","session.context","session.nls");
    private boolean analysisReadOnly;
    boolean autoCommit;
    boolean production;
    private final PlsqlTools tools=new PlsqlTools(this);
    final OracleDebugger debugger=new OracleDebugger(this);
    final DatabaseTools database=new DatabaseTools(this);
    final TableImport tableImport=new TableImport(this);
    String profileId="jdbc";
    JsonObject configuredNls=new JsonObject(),initialNls=new JsonObject();
    Runnable releaseProfile=()->{};
    volatile Statement active;
    volatile boolean stopApply;
    final ResultExport export=new ResultExport();
    final ScriptExecution script=new ScriptExecution();
    final SourceReviews sourceReviews=new SourceReviews(this);
    private final LobStore lobs=new LobStore();
    private final Map<String, Cursor> cursors = new HashMap<>();
    private final Map<String,Integer> executedQueries=new HashMap<>();
    private boolean sessionViewUnavailable;
    private static final Pattern COMMAND = Pattern.compile("(?is)^(?:\\s|--[^\\r\\n]*(?:\\r?\\n|$)|/\\*.*?\\*/)*([a-z]+)\\b");

    JsonObject dispatch(String cmd, JsonObject data) throws SQLException {return dispatch(cmd,data,ignored->{});}
    JsonObject dispatch(String cmd, JsonObject data,java.util.function.Consumer<JsonObject> progress) throws SQLException {
        if(cmd.equals("transaction.autoCommit")){boolean enabled=data.get("enabled").getAsBoolean();if(enabled)requireClean();autoCommit=enabled;return object("type","transaction.autoCommit","enabled",autoCommit);}
        if(cmd.equals("result.export"))return export.execute(this,data,()->WindowsDesktop.pickExport(text(data,"fileName","results"),text(data,"format","csv")),progress);
        if(cmd.equals("result.openSql"))return object("type","result.related","sql",text(data,"sql",""));
        if(cmd.equals("result.exportSql")) {
            try{byte[] bytes=text(data,"sql","").getBytes(java.nio.charset.StandardCharsets.UTF_8);if(bytes.length>SourceFiles.MAX_BYTES)throw new java.io.IOException("SQL export exceeds the 8 MB source file limit.");var path=WindowsDesktop.pickSql(true,"merge-draft.sql");if(path!=null)ConnectionStore.atomicWrite(path,bytes);return object("type","result.sqlExported","cancelled",path==null);}
            catch(Exception e){throw new SQLException("SQL export failed: "+e.getMessage(),e);}
        }
        if(cmd.equals("sql.runtimePlan"))return runtimePlan(text(data,"sqlId",""));
        if (connection == null) throw new SQLException("Connect this tab to Oracle first.");
        if(!KEEPS_EMPTY.contains(cmd))emptyTransaction=false;
        return switch (cmd) {
            case "debug.objects","debug.compile","profile.state","profile.createTables","profile.start","profile.finish","profile.source" ->
                tools.dispatch(cmd,data,analysisReadOnly);
            case "debug.start" -> {
                if(tools.profiling()||analysisReadOnly)throw new SQLException("Finish profiling or analysis before debugging.");
                yield debugger.start(data);
            }
            case "sql.execute" -> {
                // A paused call waits for the user, so the statement timeout does not run; the debugger has its own limit.
                var request=data;if(debugger.armed()){request=data.deepCopy();request.addProperty("timeoutSeconds",0);}
                try{yield execute(request,progress);}
                finally{debugger.finish(progress);}
            }
            case "source.review" -> {try{yield sourceReviews.review(text(data,"sql",""));}catch(SQLException e){if(connectionLost(e))discardConnection();yield object("type","source.review.error","message",e.getMessage(),"connected",connection!=null);}}
            case "import.run" -> patient(300,()->tableImport.run(data,progress));
            case "sql.applyDml" -> patient(300,()->GridBatch.run(this,data));
            case "sql.rollbackGridBatch" -> {try{control("ROLLBACK TO SAVEPOINT fbsdb_grid_batch",30);yield object("type","sql.gridBatchRolledBack","ok",true,"transactionPending",pending);}catch(SQLException e){yield object("type","sql.gridBatchRolledBack","ok",false,"error",e.getMessage(),"transactionPending",pending);}}

            case "sql.readLob" -> lobs.read(data);
            case "sql.evaluate" -> evaluate(data);
            case "result.editIdentity" -> new OracleMetadata(this,new OracleMetadata.Operation()).editIdentity(data);
            case "result.primaryKey","result.lookupSql","result.relations","result.constraintInfo","result.children","result.related",
                 "result.columnDefinition","result.updateDraft" ->
                new ResultKeys(new OracleMetadata(this,new OracleMetadata.Operation())).dispatch(cmd,data);
            case "sql.explain" -> explain(data);
            case "analysis.begin" -> {
                requireClean();for(String id:List.copyOf(cursors.keySet()))closeCursor(id);
                try(var statement=connection.createStatement()){statement.setQueryTimeout(5);statement.execute("SET TRANSACTION READ ONLY");analysisReadOnly=true;pending=true;}
                yield object("type","analysis.state","enabled",true,"transactionPending",pending);
            }
            case "analysis.end" -> {if(analysisReadOnly){connection.rollback();analysisReadOnly=false;pending=false;}yield object("type","analysis.state","enabled",analysisReadOnly,"transactionPending",pending);}

            case "session.context" -> context(data);
            case "session.nls" -> object("type","session.nls","epoch",data.get("epoch"),"report",Nls.report(profileId,configuredNls,initialNls,connection,false));
            case "sql.fetchNext" -> fetch(data);
            case "sql.closeResult" -> { closeCursor(text(data,"resultId","")); yield null; }
            case "transaction.commit","transaction.rollback" -> {
                boolean commit = cmd.endsWith(".commit");
                try {
                    if (commit) connection.commit(); else connection.rollback();
                } catch (SQLException e) {
                    if (connectionLost(e)) {
                        discardConnection();
                        yield object("type","transaction.state","state",commit ? "commit outcome unknown" : "rollback outcome unknown",
                                "pending",false,"unconfirmed",commit,"connected",false,
                                "message",(commit ? "Commit" : "Rollback") + " outcome could not be confirmed. Reconnect before continuing. " + e.getMessage());
                    }
                    throw e;
                }
                pending = false;analysisReadOnly=false;
                yield object("type","transaction.state","pending",false,"state",commit ? "committed" : "rolled back");
            }
            default -> throw new SQLException(cmd + " is unavailable in the Java preview.");
        };
    }

    JsonObject exportCell(JsonObject value)throws SQLException {return lobs.read(value);}
    void releaseExportLobs(){lobs.releaseTransient();}
    JsonObject fetchExport(String id)throws SQLException {
        var cursor=cursors.get(id);if(cursor==null)throw new SQLException("Result cursor is closed.");
        try{active=cursor.statement;return patient(cursor.statement.getQueryTimeout(),()->cursor.page("sql.page",1,System.nanoTime(),pending,true));}finally{active=null;}
    }
    void releaseExportPage(JsonObject page)throws SQLException {
        for(var row:page.getAsJsonArray("rows"))for(var cell:row.getAsJsonArray())if(cell instanceof JsonObject value&&text(value,"kind","").equals("lob"))lobs.releaseLob(text(value,"lobId",""));
        String id=text(page,"resultId","");var cursor=cursors.get(id);if(cursor!=null&&!cursor.more&&!lobs.containsResult(id))closeCursor(id);
    }

    private static final java.util.regex.Pattern JAVA_SOURCE=java.util.regex.Pattern.compile("(?i)^\\s*CREATE\\s[^\"']*?\\bJAVA\\s+SOURCE\\s+NAMED\\s+(?:(\"[^\"]+\"|[\\w$#]+)\\s*\\.\\s*)?(\"[^\"]+\"|[\\w$#]+)");
    // Oracle creates a Java source that does not compile and only warns, so its errors are read here.
    private void javaSource(Statement statement,String sql)throws SQLException {
        var java=JAVA_SOURCE.matcher(OracleSqlUnit.mask(sql.substring(0,Math.min(sql.length(),2000)),false));
        if(!java.find()){statement.execute(sql);return;}
        try{statement.execute(sql);}catch(SQLException e){if(e.getErrorCode()!=24344)throw e;}
        pending=false;var errors=new StringBuilder();
        try(var read=connection.prepareStatement("SELECT text FROM all_errors WHERE owner=NVL(?,SYS_CONTEXT('USERENV','CURRENT_SCHEMA')) AND name=? AND type='JAVA SOURCE' AND attribute='ERROR' ORDER BY sequence")) {
            read.setQueryTimeout(10);read.setString(1,plainName(java.group(1)));read.setString(2,plainName(java.group(2)));
            try(var rows=read.executeQuery()){while(rows.next()&&errors.length()<8000)errors.append('\n').append(rows.getString(1));}
        }
        if(!errors.isEmpty())throw new SQLException("The Java source was created with compilation errors:"+errors);
    }
    private static String plainName(String name){return name==null?null:name.startsWith("\"")?name.substring(1,name.length()-1):name.toUpperCase(Locale.ROOT);}
    // A failed or stopped statement can leave earlier work pending, or nothing at all, so the session is asked.
    // The flag stays set when it cannot answer. A second Stop can still hit the first question.
    void settlePending(SQLException failure) {
        if(analysisReadOnly||connectionLost(failure))return;
        for(int attempt=0;attempt<2;attempt++)try{refreshPending();return;}
            catch(SQLException probe){pending=true;failure.addSuppressed(probe);if(probe.getErrorCode()!=1013)return;}
    }
    void refreshPending()throws SQLException {try(var statement=connection.createStatement()){statement.setQueryTimeout(3);try(var rows=statement.executeQuery("SELECT DBMS_TRANSACTION.LOCAL_TRANSACTION_ID FROM dual")){pending=rows.next()&&rows.getString(1)!=null;}}}
    void control(String sql,int timeout)throws SQLException {emptyTransaction=false;try(var statement=connection.createStatement()){active=statement;statement.setQueryTimeout(timeout);statement.execute(sql);}finally{active=null;}}
    int dml(String sql,JsonArray binds,int timeout)throws SQLException {try(var statement=connection.prepareStatement(sql).unwrap(OraclePreparedStatement.class)){active=statement;statement.setQueryTimeout(timeout);for(var bind:binds)bind(statement,bind.getAsJsonObject());return statement.executeUpdate();}finally{active=null;}}
    private JsonObject evaluate(JsonObject data)throws SQLException {
        try {
            String sql=text(data,"sql","");SelectOnlyGuard.check(sql);boolean rowids=data.has("withRowIds")&&data.get("withRowIds").getAsBoolean();
            if(rowids)sql="SELECT ROWIDTOCHAR(fbsdb_q.ROWID) AS \"FBSDB_ROWID\", fbsdb_q.* FROM (\n"+sql.stripTrailing().replaceFirst(";\\s*$","")+"\n) fbsdb_q";
            int limit=Math.clamp(data.has("rowLimit")?data.get("rowLimit").getAsInt():1,1,rowids?200000:50);var request=data.deepCopy();request.addProperty("sql",sql);request.addProperty("pageSize",Math.min(limit,10000));request.remove("previousResultId");
            var result=execute(request);String id=text(result,"resultId",null);if(id!=null)try{while(result.get("hasMore").getAsBoolean()&&result.getAsJsonArray("rows").size()<limit){var page=fetch(object("resultId",id,"pageSize",Math.min(10000,limit-result.getAsJsonArray("rows").size())));if(!text(page,"type","").equals("sql.page"))throw new SQLException(text(page,"message","Evaluation failed."));result.getAsJsonArray("rows").addAll(page.getAsJsonArray("rows"));result.add("hasMore",page.get("hasMore"));}}finally{closeCursor(id);}if(!text(result,"type","").equals("sql.result"))return object("type","sql.evaluated","error","Evaluation cancelled.","transactionPending",pending);
            return object("type","sql.evaluated","columns",result.get("columns"),"rows",result.get("rows"),"elapsedMs",result.get("elapsedMs"),"transactionPending",pending,"truncated",result.get("hasMore"));
        }catch(SQLException e){if(connectionLost(e))throw e;return object("type","sql.evaluated","error",e.getMessage(),"transactionPending",pending);}
    }
    private JsonObject explain(JsonObject data)throws SQLException {
        if(analysisReadOnly)throw new SQLException("Estimated Explain Plan writes PLAN_TABLE. End read-only analysis first.");
        String sql=text(data,"sql","").strip().replaceFirst(";\\s*$","");var match=COMMAND.matcher(sql);String verb=match.find()?match.group(1).toUpperCase(Locale.ROOT):"";
        if(!Set.of("SELECT","WITH","INSERT","UPDATE","DELETE","MERGE").contains(verb))throw new SQLException("Explain Plan supports SELECT, INSERT, UPDATE, DELETE and MERGE statements.");
        String id="FBSDB_"+UUID.randomUUID().toString().replace("-","").substring(0,20);boolean own=!pending;long start=System.nanoTime();
        try {
            try(var statement=connection.createStatement()){active=statement;statement.setQueryTimeout(60);statement.executeUpdate("EXPLAIN PLAN SET STATEMENT_ID = '"+id+"' FOR "+sql);}
            var columns=new JsonArray();var rows=new JsonArray();
            try(var statement=connection.prepareStatement("SELECT ID,PARENT_ID,LPAD(' ',2*(LEVEL-1))||OPERATION AS OPERATION,OPTIONS,OBJECT_NAME,COST,CARDINALITY,BYTES,OBJECT_OWNER,OBJECT_ALIAS,ACCESS_PREDICATES,FILTER_PREDICATES,CPU_COST,IO_COST,TIME,TEMP_SPACE,PARTITION_START,PARTITION_STOP FROM PLAN_TABLE WHERE STATEMENT_ID=? START WITH ID=0 AND STATEMENT_ID=? CONNECT BY PRIOR ID=PARENT_ID AND PRIOR STATEMENT_ID=STATEMENT_ID ORDER SIBLINGS BY POSITION")) {
                active=statement;statement.setQueryTimeout(30);statement.setString(1,id);statement.setString(2,id);try(var result=statement.executeQuery()){var metadata=result.getMetaData();for(int i=1;i<=metadata.getColumnCount();i++)columns.add(object("name",metadata.getColumnLabel(i),"type",metadata.getColumnTypeName(i)));while(result.next()){if(rows.size()>=10000)throw new SQLException("Plan exceeds the display limit.");var row=new JsonArray();for(int i=1;i<=metadata.getColumnCount();i++)row.add(result.getString(i));rows.add(row);}}
            }
            // The same plan as Oracle prints it, with its notes (dynamic sampling, plan directives, parallelism).
            var printed=new JsonArray();
            try(var statement=connection.prepareStatement("SELECT PLAN_TABLE_OUTPUT FROM TABLE(DBMS_XPLAN.DISPLAY('PLAN_TABLE',?,'ALL'))")) {
                active=statement;statement.setQueryTimeout(30);statement.setString(1,id);try(var result=statement.executeQuery()){while(result.next()&&printed.size()<10000)printed.add(Objects.toString(result.getString(1),""));}
            }catch(SQLException e){if(connectionLost(e)||e.getErrorCode()==1013)throw e;}
            return object("type","sql.explainResult","text",printed,"columns",columns,"rows",rows,"elapsedMs",elapsed(start),"returnedRows",rows.size(),"transactionPending",pending,"profileId",profileId);
        } finally {
            active=null;
            if(own)connection.rollback();else try(var cleanup=connection.prepareStatement("DELETE FROM PLAN_TABLE WHERE STATEMENT_ID=?")){cleanup.setQueryTimeout(5);cleanup.setString(1,id);cleanup.executeUpdate();}
        }
    }
    private JsonObject context(JsonObject data) throws SQLException {
        try(var command=connection.createStatement()) {
            command.setQueryTimeout(5);
            try(var r=command.executeQuery("SELECT SYS_CONTEXT('USERENV','CURRENT_SCHEMA'),SYS_CONTEXT('USERENV','CON_NAME'),SYS_CONTEXT('USERENV','CURRENT_EDITION_NAME'),SYS_CONTEXT('USERENV','SERVICE_NAME'),SYS_CONTEXT('USERENV','SID') FROM dual")) {
                if(!r.next())throw new SQLException("Oracle session context unavailable.");
                return object("type","session.context","epoch",data.get("epoch"),"context",object("profileId",profileId,"schema",r.getString(1),"container",r.getString(2),"edition",r.getString(3),"service",r.getString(4),"sessionId",r.getString(5)));
            }
        }
    }

    private JsonObject execute(JsonObject data) throws SQLException {return execute(data,ignored->{});}
    /**
     * The driver drops a connection whose server stays silent longer than the socket limit. A statement may run longer
     * than that, so the limit follows the statement timeout (0 waits without a limit) while it runs.
     */
    interface Work<T> {T run()throws SQLException;}
    <T> T patient(int seconds,Work<T> work)throws SQLException {
        Connection db=connection;int normal=db.getNetworkTimeout();
        if(normal==0||seconds!=0&&seconds*1000L+30_000<=normal)return work.run();
        db.setNetworkTimeout(Runnable::run,seconds==0?0:seconds*1000+30_000);
        try{return work.run();}
        finally{try{if(!db.isClosed())db.setNetworkTimeout(Runnable::run,normal);}catch(SQLException ignored){/* The failure of the statement matters more. */}}
    }
    private JsonObject execute(JsonObject data,java.util.function.Consumer<JsonObject> progress) throws SQLException {
        return patient(timeout(data,60),()->executeNow(data,progress));
    }
    private JsonObject executeNow(JsonObject data,java.util.function.Consumer<JsonObject> progress) throws SQLException {
        boolean onlyEmpty=!pending||emptyTransaction;emptyTransaction=false;checkScriptCancellation();String raw=text(data,"sql",""),sql=OracleSqlUnit.normalize(raw),verb=OracleSqlUnit.verb(sql);
        if(debugger.armed()&&!Set.of("BEGIN","DECLARE","CALL").contains(verb))throw new SQLException("Debug a PL/SQL block or CALL statement.");
        if(OracleSqlUnit.target(sql)!=null)return sourceReviews.compile(raw,data,progress);
        if(analysisReadOnly&&!Set.of("SELECT","WITH").contains(verb))throw new SQLException("Read-only analysis permits SELECT queries only.");
        if(OracleSqlUnit.ddl(sql)){refreshPending();requireClean();if(data.get("parameters") instanceof JsonArray params&&!params.isEmpty())throw new SQLException("Oracle DDL does not accept execution binds.");closePrevious(data);stage(data,progress,"Executing DDL");long start=System.nanoTime();try(var statement=connection.createStatement()){active=statement;statement.setQueryTimeout(timeout(data,60));checkScriptCancellation();javaSource(statement,sql);pending=false;return object("type","sql.result","columns",List.of(),"rows",List.of(),"rowsAffected",statement.getUpdateCount(),"returnedRows",0,"elapsedMs",elapsed(start),"profileId",profileId,"transactionPending",false);}finally{active=null;}}
        if(Set.of("COMMIT","ROLLBACK").contains(verb)&&OracleSqlUnit.mask(sql,false).strip().matches("(?is)(?:COMMIT|ROLLBACK)(?:\\s+WORK)?")){var transaction=dispatch(verb.equals("COMMIT")?"transaction.commit":"transaction.rollback",data);if(transaction.has("connected")&&!transaction.get("connected").getAsBoolean())throw new SQLRecoverableException(text(transaction,"message","Transaction outcome unknown."));return object("type","sql.result","columns",List.of(),"rows",List.of(),"rowsAffected",0,"returnedRows",0,"elapsedMs",0,"transactionPending",pending);}
        if(Set.of("BEGIN","DECLARE","CALL").contains(verb)){stage(data,progress,"Executing PL/SQL block");if(verb.equals("CALL"))sql=OracleSqlUnit.callBody(sql);closePrevious(data);return PlsqlExecution.run(this,sql,data,progress);}
        if (!Set.of("SELECT","WITH","INSERT","UPDATE","DELETE","MERGE").contains(verb))
            throw new SQLException("This statement type is unavailable. Use Commit or Rollback for transactions.");
        closePrevious(data);
        int size = pageSize(data);
        long start = System.nanoTime();
        var stmt = connection.prepareStatement(sql).unwrap(OraclePreparedStatement.class);
        boolean cursorOwnsStatement = false,earlier=pending;
        String cursorId=null;
        try {
            stmt.setQueryTimeout(timeout(data,60));
            stmt.setFetchSize(10);
            if (data.has("parameters")) for (var element : data.getAsJsonArray("parameters")) bind(stmt,element.getAsJsonObject());
            active = stmt;
            checkScriptCancellation();stage(data,progress,"Executing statement");
            boolean dml=Set.of("INSERT","UPDATE","DELETE","MERGE").contains(verb);if(dml)pending=true;
            if (!stmt.execute()) {
                int count=stmt.getUpdateCount();
                pending = true;if(autoCommit&&dml)commitStatement(data,progress);else emptyTransaction=dml&&count==0&&onlyEmpty;
                return object("type","sql.result","rowsAffected",count,"columns",List.of(),"rows",List.of(),
                        "returnedRows",0,"elapsedMs",elapsed(start),"profileId",profileId,"transactionPending",pending,"autoCommit",autoCommit,"emptyTransaction",emptyTransaction);
            }
            // Capture before transaction checks and column metadata change PREV_SQL_ID.
            String sqlId=previousQuery(sql);
            // SELECT FOR UPDATE can start a transaction even when the result is empty.
            if (!pending) {
                pending = true;
                try (var check = connection.createStatement();
                     var state = check.executeQuery("SELECT dbms_transaction.local_transaction_id FROM dual")) {
                    pending = state.next() && state.getString(1) != null;
                }
            }
            emptyTransaction=pending&&onlyEmpty&&earlier&&!OracleSqlUnit.mask(sql,false).matches("(?is).*\\bFOR\\s+UPDATE\\b.*");
            var cursor = new Cursor(stmt,sql,size);cursorId=cursor.id;
            var result = cursor.page("sql.result",size,start,pending);result.addProperty("profileId",profileId);
            if(sqlId!=null)result.addProperty("sqlId",sqlId);
            if (cursor.more||lobs.containsResult(cursor.id)) {
                cursors.put(cursor.id,cursor);
                cursorOwnsStatement = true;
            }
            return result;
        } catch (SQLException e) {
            if(pending&&!earlier)settlePending(e);
            if(pending)autoCommit=false;
            if (e.getErrorCode() == 1013) return object("type","sql.cancelled","complete",true,"active",false,"transactionPending",pending);
            throw e;
        } finally {
            active = null;
            if (!cursorOwnsStatement) {
                if(cursorId!=null)lobs.release(cursorId);
                // On a lost connection closing fails too, and must not replace the failure that matters.
                try {stmt.close();}catch(SQLException e){if(!connectionLost(e))throw e;}
            }
        }
    }

    private String previousQuery(String sql)throws SQLException {
        if(sessionViewUnavailable)return null;
        try(var statement=connection.createStatement()) {
            statement.setQueryTimeout(3);
            try(var rows=statement.executeQuery("""
                SELECT s.prev_sql_id,s.prev_child_number,q.sql_fulltext
                FROM sys.v_$session s JOIN sys.v_$sql q
                  ON q.sql_id=s.prev_sql_id AND q.child_number=s.prev_child_number AND q.con_id=s.con_id
                WHERE s.sid=TO_NUMBER(SYS_CONTEXT('USERENV','SID'))
                """)) {
                if(rows.next()) {
                    String id=rows.getString(1);
                    int child=rows.getInt(2);
                    if(id!=null&&!rows.wasNull()&&child>=0&&sql.equals(rows.getString(3))) {
                        executedQueries.put(id,child);
                        return id;
                    }
                }
            }
        }catch(SQLException e) {
            if(connectionLost(e))throw e;
            if(e.getErrorCode()==942||e.getErrorCode()==1031)sessionViewUnavailable=true;
        }
        return null;
    }

    private JsonObject runtimePlan(String id)throws SQLException {
        Integer child=executedQueries.get(id);
        if(connection==null||child==null)return object("type","sql.runtimePlan","error","This SQL ID was not executed in the current physical tab session.");
        String permissions="Cursor plan unavailable. DBMS_XPLAN.DISPLAY_CURSOR requires access to V$SQL, V$SESSION, V$SQL_PLAN and V$SQL_PLAN_STATISTICS_ALL. Existing query results are preserved.";
        try(var statement=connection.prepareStatement("SELECT plan_table_output FROM TABLE(DBMS_XPLAN.DISPLAY_CURSOR(?, ?, 'ALLSTATS LAST'))")) {
            active=statement;
            statement.setQueryTimeout(10);
            statement.setString(1,id);
            statement.setInt(2,child);
            var lines=new ArrayList<String>();
            try(var rows=statement.executeQuery()) {
                while(rows.next()) {
                    if(lines.size()==10000)throw new SQLException("The cursor plan exceeds the display limit.");
                    lines.add(Objects.toString(rows.getString(1),""));
                }
            }
            String diagnostic=String.join("\n",lines).toLowerCase(Locale.ROOT);
            if(diagnostic.contains("no select privilege")||diagnostic.contains("insufficient privileges"))throw new SQLException(permissions);
            if(lines.isEmpty()||diagnostic.contains("cannot fetch plan")||diagnostic.contains("cannot find plan"))
                throw new SQLException("The executed SQL ID has no accessible cached cursor plan. Existing query results are preserved.");
            return object("type","sql.runtimePlan","sqlId",id,"lines",lines);
        }catch(SQLException e) {
            if(connectionLost(e))throw e;
            return object("type","sql.runtimePlan","error",Set.of(942,1031,6550).contains(e.getErrorCode())?permissions:e.getMessage());
        }finally{active=null;}
    }

    static void bind(OraclePreparedStatement stmt, JsonObject data) throws SQLException {
        String name = text(data,"name","");
        String type = text(data,"type","VARCHAR2").toUpperCase(Locale.ROOT);
        String value = text(data,"value",null);
        if (!text(data,"direction","IN").equalsIgnoreCase("IN")) throw new SQLException("Only IN binds are supported.");
        int sqlType = switch (type) {
            case "NUMBER" -> Types.NUMERIC;
            case "DATE", "TIMESTAMP" -> Types.TIMESTAMP;
            case "TIMESTAMPTZ","TIMESTAMP WITH TIME ZONE" -> Types.TIMESTAMP_WITH_TIMEZONE;
            case "NVARCHAR2" -> Types.NVARCHAR;
            case "CLOB" -> Types.CLOB;
            case "VARCHAR2" -> Types.VARCHAR;
            default -> throw new SQLException("Unsupported bind type " + type);
        };
        if (value == null) stmt.setNullAtName(name,sqlType);
        else switch (type) {
            case "NUMBER" -> stmt.setBigDecimalAtName(name,new BigDecimal(value));
            case "DATE","TIMESTAMP" -> stmt.setObjectAtName(name,OracleCells.local(value,type),Types.TIMESTAMP);
            case "TIMESTAMPTZ","TIMESTAMP WITH TIME ZONE" -> stmt.setObjectAtName(name,OracleCells.zoned(value),Types.TIMESTAMP_WITH_TIMEZONE);
            case "NVARCHAR2" -> stmt.setNStringAtName(name,value);
            case "CLOB" -> stmt.setClobAtName(name,new java.io.StringReader(value),value.length());
            default -> stmt.setStringAtName(name,value);
        }
    }

    private JsonObject fetch(JsonObject data) throws SQLException {
        String id = text(data,"resultId","");
        var cursor = cursors.get(id);
        try {
            if (cursor == null) throw new SQLException("Result cursor is closed.");
            active = cursor.statement;
            var page = cursor;
            var result = patient(cursor.statement.getQueryTimeout(),()->page.page("sql.page",pageSize(data),System.nanoTime(),pending));result.addProperty("profileId",profileId);
            if (!cursor.more&&!lobs.containsResult(id)) closeCursor(id);
            return result;
        } catch (SQLException e) {
            try { closeCursor(id); } catch (SQLException cleanup) { e.addSuppressed(cleanup); }
            if (connectionLost(e)) {
                discardConnection();
                return object("type","sql.pageError","resultId",id,"connected",false,"transactionPending",false,
                        "message","Connection lost; the transaction outcome could not be confirmed. Reconnect before continuing. " + e.getMessage());
            }
            return object("type","sql.pageError","resultId",id,"message",e.getMessage());
        } finally { active = null; }
    }

    JsonObject cancel() throws SQLException {
        script.cancel();
        Statement running = active;
        if (running != null) running.cancel();
        return object("type","sql.cancelled","complete",running == null,"active",running != null,"transactionPending",pending);
    }

    void requireClean() throws SQLException {
        if (pending) throw new SQLException("Commit or roll back this tab first.");
    }

    void commitStatement(JsonObject data,java.util.function.Consumer<JsonObject> progress) throws SQLException {
        stage(data,progress,"Committing statement");
        try {connection.commit();pending=false;}
        catch(SQLException e){if(connectionLost(e))throw new CommitOutcomeUnknownException(e);throw e;}
    }

    boolean connectionLost(SQLException failure) {
        if (connection == null) return true;
        if (failure instanceof SQLRecoverableException || failure instanceof SQLNonTransientConnectionException
                || failure.getSQLState() != null && failure.getSQLState().startsWith("08")) return true;
        try { return connection.isClosed() || !connection.isValid(2); }
        catch (SQLException ignored) { return true; }
    }

    void abort() {
        debugger.abort();database.abort();
        Connection db = connection;
        if (db != null) try { db.abort(Runnable::run); } catch (SQLException ignored) { }
    }

    void discardConnection() {
        tools.reset();
        executedQueries.clear();sessionViewUnavailable=false;
        script.cancel();sourceReviews.clear();
        abort();
        Connection db = connection;
        connection = null;
        pending = false;analysisReadOnly=false;
        lobs.clear();
        cursors.clear();
        releaseOwnership();
        if (db != null) try { db.close(); } catch (SQLException ignored) { }
    }

    private void closeCursor(String id) throws SQLException {
        lobs.release(id);
        var cursor = cursors.remove(id);
        if (cursor != null) cursor.close();
    }
    private void closePrevious(JsonObject data) throws SQLException {
        closeCursor(text(data,"previousResultId",""));
        if(data.get("previousResultIds") instanceof JsonArray ids)for(var id:ids)closeCursor(id.getAsString());
    }

    void close() throws SQLException {
        debugger.abort();database.abort();tableImport.close();
        tools.reset();
        executedQueries.clear();sessionViewUnavailable=false;
        script.cancel();sourceReviews.clear();
        if (connection == null) {releaseOwnership();return;}
        try (var db = connection) { db.rollback(); }
        finally { lobs.clear();cursors.clear(); connection = null; pending = false;analysisReadOnly=false;releaseOwnership(); }
    }
    private void releaseOwnership(){Runnable release=releaseProfile;releaseProfile=()->{};release.run();}

    private static int pageSize(JsonObject data) {
        return Math.clamp(Integer.parseInt(text(data,"pageSize",text(data,"rowLimit","1000"))),1,10000);
    }

    private static long elapsed(long start) { return (System.nanoTime()-start)/1_000_000; }
    boolean analysisReadOnly(){return analysisReadOnly;}
    void checkScriptCancellation()throws SQLException {script.check();}
    static int timeout(JsonObject data,int fallback){return Math.clamp(data.has("timeoutSeconds")?data.get("timeoutSeconds").getAsInt():fallback,0,86400);}
    static void stage(JsonObject data,java.util.function.Consumer<JsonObject> publish,String stage){var reply=object("type","sql.stage","stage",stage);if(data.has("scriptIndex"))reply.add("scriptIndex",data.get("scriptIndex"));publish.accept(reply);}

    interface CursorSource {ResultSet open()throws SQLException;}
    /** Results a PL/SQL call opened: REF CURSOR binds and DBMS_SQL.RETURN_RESULT. The call stays open until the last of them is closed. */
    final class CallResults {
        static final int LIMIT=50;
        final JsonArray items=new JsonArray();
        private final Statement call;
        private final int size,timeout;
        private final List<String> kept=new ArrayList<>();
        private int users=1;
        CallResults(Statement call,JsonObject data){this.call=call;size=pageSize(data);timeout=timeout(data,60);}

        /** The block has already run, so a cursor that cannot be read is reported beside the others instead of failing the call. */
        void add(String name,boolean implicit,CursorSource source)throws SQLException {
            long start=System.nanoTime();Cursor cursor=null;ResultSet rows=null;boolean keep=false;
            try {
                checkScriptCancellation();
                rows=source.open();
                if(rows==null)throw new SQLException("The cursor was not opened.");
                Statement owner=rows.getStatement();if(owner==null)owner=call;else if(owner!=call)owner.setQueryTimeout(timeout);
                active=owner;
                cursor=new Cursor(owner,rows,"",size,this);users++;
                var page=cursor.page("sql.result",size,start,pending);page.remove("type");page.addProperty("profileId",profileId);
                page.addProperty("name",name);page.addProperty("implicit",implicit);items.add(page);
                if(cursor.more||lobs.containsResult(cursor.id)){cursors.put(cursor.id,cursor);kept.add(cursor.id);keep=true;}
            }catch(SQLException e) {
                if(e.getErrorCode()==1013||connectionLost(e))throw e;
                items.add(object("name",name,"implicit",implicit,"error",e.getMessage()));
            }finally {
                active=null;
                if(!keep)try {
                    if(cursor!=null){lobs.release(cursor.id);cursor.close();}else if(rows!=null)rows.close();
                }catch(SQLException e){if(!connectionLost(e))throw e;}
            }
        }
        void addImplicit()throws SQLException {
            for(int i=1;items.size()<LIMIT&&call.getMoreResults(Statement.KEEP_CURRENT_RESULT);i++)add("Result set "+i,true,call::getResultSet);
        }
        void discard()throws SQLException {for(String id:kept)closeCursor(id);kept.clear();}
        void release()throws SQLException {if(--users==0)call.close();}
    }

    private final class Cursor {
        final String id = UUID.randomUUID().toString();
        final Statement statement;
        final CallResults results;
        final ResultSet rows;
        final List<JsonObject> columns = new ArrayList<>();
        int offset;
        boolean more;

        Cursor(PreparedStatement statement,String sql,int size) throws SQLException {this(statement,statement.getResultSet(),sql,size,null);}
        Cursor(Statement statement,ResultSet rows,String sql,int size,CallResults results) throws SQLException {
            this.statement = statement;
            this.rows = rows;
            this.results = results;
            var meta = rows.getMetaData();
            String zone=null;
            boolean streaming=false;
            for (int i=1; i<=meta.getColumnCount(); i++) {
                if(meta.getColumnType(i)==Types.LONGVARCHAR||meta.getColumnType(i)==Types.LONGVARBINARY)streaming=true;
                String type=meta.getColumnTypeName(i),temporal=OracleCells.temporal(type);
                var column=object("name",meta.getColumnLabel(i),"type",temporal==null?type:temporal);
                column.addProperty("size",meta.getColumnDisplaySize(i));
                if(meta.isNullable(i)!=ResultSetMetaData.columnNullableUnknown)
                    column.addProperty("nullable",meta.isNullable(i)==ResultSetMetaData.columnNullable);
                if(meta.getPrecision(i)>0&&meta.getScale(i)>=-84&&meta.getScale(i)<127){
                    column.addProperty("precision",meta.getPrecision(i));column.addProperty("scale",meta.getScale(i));
                }
                if(temporal!=null)column.addProperty("temporalKind",temporal);
                if("TIMESTAMP WITH LOCAL TIME ZONE".equals(temporal)){
                    if(zone==null)try(var s=connection.createStatement();var r=s.executeQuery("SELECT SESSIONTIMEZONE FROM dual")){
                        if(r.next())zone=r.getString(1);
                    }
                    column.addProperty("sessionTimeZone",zone);
                }
                try{String table=meta.getTableName(i),schema=meta.getSchemaName(i),source=meta.getColumnName(i);if(table!=null&&!table.isBlank()){column.addProperty("sourceTable",table);column.addProperty("sourceSchema",schema);column.addProperty("sourceColumn",source);}}catch(SQLException ignored){/* Unsupported provenance stays unknown; grid editing must not guess a table. */}
                columns.add(column);
            }
            ResultSources.enrich(SqlTab.this,sql,columns);
            rows.setFetchSize(streaming?1:Math.min(size,200));
            more = rows.next();
        }

        void close() throws SQLException {
            if(results==null)statement.close();
            else try{rows.close();}finally{results.release();}
        }
        JsonObject page(String type, int size, long start, boolean pending) throws SQLException {
            return page(type,size,start,pending,false);
        }
        JsonObject page(String type, int size, long start, boolean pending,boolean transientRead) throws SQLException {
            int first = offset;
            var values = new JsonArray();
            while (more && values.size() < size) {
                var row = new JsonArray();
                for (int i=1; i<=columns.size(); i++) {
                    int sqlType=rows.getMetaData().getColumnType(i);
                    var col=columns.get(i-1);
                    if(col.has("temporalKind"))row.add(OracleCells.temporal(rows,i,col));
                    else if(Set.of(Types.CLOB,Types.NCLOB,Types.BLOB,Types.LONGVARCHAR,Types.LONGVARBINARY).contains(sqlType))
                        row.add(lobs.cell(id,rows,i,sqlType,transientRead));
                    else if(sqlType==Types.BINARY||sqlType==Types.VARBINARY) {
                        byte[] raw=rows.getBytes(i);
                        row.add(raw==null?JsonNull.INSTANCE:object("kind","binary","base64",Base64.getEncoder().encodeToString(raw),"byteLength",raw.length));
                    }else row.add(rows.getString(i));
                }
                values.add(row);
                offset++;
                more = rows.next();
            }
            return object("type",type,"columns",columns,"rows",values,"offset",first,"returnedRows",values.size(),
                    "hasMore",more,"resultId",id,"pageSize",size,"profileId","jdbc","elapsedMs",elapsed(start),"transactionPending",pending);
        }
    }
}
