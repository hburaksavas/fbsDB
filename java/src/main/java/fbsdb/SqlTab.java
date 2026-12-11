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
    private boolean analysisReadOnly;
    boolean autoCommit;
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
        if (connection == null) throw new SQLException("Connect this tab to Oracle first.");
        return switch (cmd) {
            case "sql.execute" -> execute(data,progress);
            case "source.review" -> {try{yield sourceReviews.review(text(data,"sql",""));}catch(SQLException e){if(connectionLost(e))discardConnection();yield object("type","source.review.error","message",e.getMessage(),"connected",connection!=null);}}
            case "sql.applyDml" -> GridBatch.run(this,data);
            case "sql.rollbackGridBatch" -> {try{control("ROLLBACK TO SAVEPOINT fbsdb_grid_batch",30);yield object("type","sql.gridBatchRolledBack","ok",true,"transactionPending",pending);}catch(SQLException e){yield object("type","sql.gridBatchRolledBack","ok",false,"error",e.getMessage(),"transactionPending",pending);}}

            case "sql.readLob" -> lobs.read(data);
            case "sql.evaluate" -> evaluate(data);
            case "result.editIdentity" -> new OracleMetadata(this,new OracleMetadata.Operation()).editIdentity(data);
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
        try{active=cursor.statement;return cursor.page("sql.page",1,System.nanoTime(),pending,true);}finally{active=null;}
    }
    void releaseExportPage(JsonObject page)throws SQLException {
        for(var row:page.getAsJsonArray("rows"))for(var cell:row.getAsJsonArray())if(cell instanceof JsonObject value&&text(value,"kind","").equals("lob"))lobs.releaseLob(text(value,"lobId",""));
        String id=text(page,"resultId","");var cursor=cursors.get(id);if(cursor!=null&&!cursor.more&&!lobs.containsResult(id))closeCursor(id);
    }

    void refreshPending()throws SQLException {try(var statement=connection.createStatement()){statement.setQueryTimeout(3);try(var rows=statement.executeQuery("SELECT DBMS_TRANSACTION.LOCAL_TRANSACTION_ID FROM dual")){pending=rows.next()&&rows.getString(1)!=null;}}}
    void control(String sql,int timeout)throws SQLException {try(var statement=connection.createStatement()){active=statement;statement.setQueryTimeout(timeout);statement.execute(sql);}finally{active=null;}}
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
        if(!Set.of("SELECT","WITH","INSERT","UPDATE","DELETE").contains(verb))throw new SQLException("Explain Plan supports SELECT, INSERT, UPDATE, and DELETE statements.");
        String id="FBSDB_"+UUID.randomUUID().toString().replace("-","").substring(0,20);boolean own=!pending;long start=System.nanoTime();
        try {
            try(var statement=connection.createStatement()){active=statement;statement.setQueryTimeout(60);statement.executeUpdate("EXPLAIN PLAN SET STATEMENT_ID = '"+id+"' FOR "+sql);}
            var columns=new JsonArray();var rows=new JsonArray();
            try(var statement=connection.prepareStatement("SELECT ID,PARENT_ID,LPAD(' ',2*(LEVEL-1))||OPERATION AS OPERATION,OPTIONS,OBJECT_NAME,COST,CARDINALITY,BYTES FROM PLAN_TABLE WHERE STATEMENT_ID=? START WITH ID=0 AND STATEMENT_ID=? CONNECT BY PRIOR ID=PARENT_ID AND PRIOR STATEMENT_ID=STATEMENT_ID ORDER SIBLINGS BY POSITION")) {
                active=statement;statement.setQueryTimeout(30);statement.setString(1,id);statement.setString(2,id);try(var result=statement.executeQuery()){var metadata=result.getMetaData();for(int i=1;i<=metadata.getColumnCount();i++)columns.add(object("name",metadata.getColumnLabel(i),"type",metadata.getColumnTypeName(i)));while(result.next()){if(rows.size()>=10000)throw new SQLException("Plan exceeds the display limit.");var row=new JsonArray();for(int i=1;i<=metadata.getColumnCount();i++)row.add(result.getString(i));rows.add(row);}}
            }
            return object("type","sql.explainResult","columns",columns,"rows",rows,"elapsedMs",elapsed(start),"returnedRows",rows.size(),"transactionPending",pending,"profileId",profileId);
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
    private JsonObject execute(JsonObject data,java.util.function.Consumer<JsonObject> progress) throws SQLException {
        checkScriptCancellation();String raw=text(data,"sql",""),sql=OracleSqlUnit.normalize(raw),verb=OracleSqlUnit.verb(sql);
        if(OracleSqlUnit.target(sql)!=null)return sourceReviews.compile(raw,data,progress);
        if(analysisReadOnly&&!Set.of("SELECT","WITH").contains(verb))throw new SQLException("Read-only analysis permits SELECT queries only.");
        if(OracleSqlUnit.ddl(sql)){refreshPending();requireClean();if(data.get("parameters") instanceof JsonArray params&&!params.isEmpty())throw new SQLException("Oracle DDL does not accept execution binds.");closeCursor(text(data,"previousResultId",""));stage(data,progress,"Executing DDL");long start=System.nanoTime();try(var statement=connection.createStatement()){active=statement;statement.setQueryTimeout(timeout(data,60));checkScriptCancellation();statement.execute(sql);pending=false;return object("type","sql.result","columns",List.of(),"rows",List.of(),"rowsAffected",statement.getUpdateCount(),"returnedRows",0,"elapsedMs",elapsed(start),"profileId",profileId,"transactionPending",false);}finally{active=null;}}
        if(Set.of("COMMIT","ROLLBACK").contains(verb)&&OracleSqlUnit.mask(sql,false).strip().matches("(?is)(?:COMMIT|ROLLBACK)(?:\\s+WORK)?")){var transaction=dispatch(verb.equals("COMMIT")?"transaction.commit":"transaction.rollback",data);if(transaction.has("connected")&&!transaction.get("connected").getAsBoolean())throw new SQLRecoverableException(text(transaction,"message","Transaction outcome unknown."));return object("type","sql.result","columns",List.of(),"rows",List.of(),"rowsAffected",0,"returnedRows",0,"elapsedMs",0,"transactionPending",pending);}
        if(Set.of("BEGIN","DECLARE","CALL").contains(verb)){stage(data,progress,"Executing PL/SQL block");if(verb.equals("CALL"))sql=OracleSqlUnit.callBody(sql);return PlsqlExecution.run(this,sql,data);}
        if (!Set.of("SELECT","WITH","INSERT","UPDATE","DELETE","MERGE").contains(verb))
            throw new SQLException("This statement type is unavailable. Use Commit or Rollback for transactions.");
        closeCursor(text(data,"previousResultId",""));
        int size = pageSize(data);
        long start = System.nanoTime();
        var stmt = connection.prepareStatement(sql).unwrap(OraclePreparedStatement.class);
        boolean cursorOwnsStatement = false;
        String cursorId=null;
        try {
            stmt.setQueryTimeout(timeout(data,60));
            stmt.setFetchSize(Math.min(size, 200));
            if (data.has("parameters")) for (var element : data.getAsJsonArray("parameters")) bind(stmt,element.getAsJsonObject());
            active = stmt;
            checkScriptCancellation();stage(data,progress,"Executing statement");
            boolean dml=Set.of("INSERT","UPDATE","DELETE","MERGE").contains(verb);if(dml)pending=true;
            if (!stmt.execute()) {
                pending = true;if(autoCommit&&dml){connection.commit();pending=false;}
                return object("type","sql.result","rowsAffected",stmt.getUpdateCount(),"columns",List.of(),"rows",List.of(),
                        "returnedRows",0,"elapsedMs",elapsed(start),"profileId",profileId,"transactionPending",pending,"autoCommit",autoCommit);
            }
            // SELECT FOR UPDATE can start a transaction even when the result is empty.
            if (!pending) {
                pending = true;
                try (var check = connection.createStatement();
                     var state = check.executeQuery("SELECT dbms_transaction.local_transaction_id FROM dual")) {
                    pending = state.next() && state.getString(1) != null;
                }
            }
            var cursor = new Cursor(stmt,sql);cursorId=cursor.id;
            var result = cursor.page("sql.result",size,start,pending);result.addProperty("profileId",profileId);
            if (cursor.more||lobs.containsResult(cursor.id)) {
                cursors.put(cursor.id,cursor);
                cursorOwnsStatement = true;
            }
            return result;
        } catch (SQLException e) {
            if(pending)autoCommit=false;
            if (e.getErrorCode() == 1013) return object("type","sql.cancelled","complete",true,"active",false,"transactionPending",pending);
            throw e;
        } finally {
            active = null;
            if (!cursorOwnsStatement){if(cursorId!=null)lobs.release(cursorId);stmt.close();}
        }
    }

    static void bind(OraclePreparedStatement stmt, JsonObject data) throws SQLException {
        String name = text(data,"name","");
        String type = text(data,"type","VARCHAR2").toUpperCase(Locale.ROOT);
        String value = text(data,"value",null);
        if (!text(data,"direction","IN").equalsIgnoreCase("IN")) throw new SQLException("Only IN binds are supported.");
        int sqlType = switch (type) {
            case "NUMBER" -> Types.NUMERIC;
            case "DATE", "TIMESTAMP" -> Types.TIMESTAMP;
            case "CLOB" -> Types.CLOB;
            case "VARCHAR2" -> Types.VARCHAR;
            default -> throw new SQLException("Unsupported bind type " + type);
        };
        if (value == null) stmt.setNullAtName(name,sqlType);
        else switch (type) {
            case "NUMBER" -> stmt.setBigDecimalAtName(name,new BigDecimal(value));
            case "DATE","TIMESTAMP" -> stmt.setTimestampAtName(name,Timestamp.valueOf(value.length()==10 ? value + " 00:00:00" : value.replace('T',' ')));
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
            var result = cursor.page("sql.page",pageSize(data),System.nanoTime(),pending);result.addProperty("profileId",profileId);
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

    boolean connectionLost(SQLException failure) {
        if (connection == null) return true;
        if (failure instanceof SQLRecoverableException || failure instanceof SQLNonTransientConnectionException
                || failure.getSQLState() != null && failure.getSQLState().startsWith("08")) return true;
        try { return connection.isClosed() || !connection.isValid(2); }
        catch (SQLException ignored) { return true; }
    }

    void abort() {
        Connection db = connection;
        if (db != null) try { db.abort(Runnable::run); } catch (SQLException ignored) { }
    }

    void discardConnection() {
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
        if (cursor != null) cursor.statement.close();
    }

    void close() throws SQLException {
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

    private final class Cursor {
        final String id = UUID.randomUUID().toString();
        final PreparedStatement statement;
        final ResultSet rows;
        final List<JsonObject> columns = new ArrayList<>();
        int offset;
        boolean more;

        Cursor(PreparedStatement statement,String sql) throws SQLException {
            this.statement = statement;
            rows = statement.getResultSet();
            var meta = rows.getMetaData();
            for (int i=1; i<=meta.getColumnCount(); i++) {
                switch (meta.getColumnType(i)) {
                    case Types.LONGVARBINARY, Types.LONGVARCHAR ->
                        throw new SQLException("LONG results are unavailable in the Java preview.");
                }
                var column=object("name",meta.getColumnLabel(i),"type",meta.getColumnTypeName(i));
                try{String table=meta.getTableName(i),schema=meta.getSchemaName(i),source=meta.getColumnName(i);if(table!=null&&!table.isBlank()){column.addProperty("sourceTable",table);column.addProperty("sourceSchema",schema);column.addProperty("sourceColumn",source);}}catch(SQLException ignored){/* Unsupported provenance stays unknown; grid editing must not guess a table. */}
                columns.add(column);
            }
            ResultSources.enrich(SqlTab.this,sql,columns);
            more = rows.next();
        }

        JsonObject page(String type, int size, long start, boolean pending) throws SQLException {
            return page(type,size,start,pending,false);
        }
        JsonObject page(String type, int size, long start, boolean pending,boolean transientRead) throws SQLException {
            int first = offset;
            var values = new JsonArray();
            while (more && values.size() < size) {
                var row = new JsonArray();
                for (int i=1; i<=columns.size(); i++) {int sqlType=rows.getMetaData().getColumnType(i);if(Set.of(Types.CLOB,Types.NCLOB,Types.BLOB).contains(sqlType))row.add(lobs.cell(id,rows,i,sqlType,transientRead));else row.add(rows.getString(i));}
                values.add(row);
                offset++;
                more = rows.next();
            }
            return object("type",type,"columns",columns,"rows",values,"offset",first,"returnedRows",values.size(),
                    "hasMore",more,"resultId",id,"pageSize",size,"profileId","jdbc","elapsedMs",elapsed(start),"transactionPending",pending);
        }
    }
}
