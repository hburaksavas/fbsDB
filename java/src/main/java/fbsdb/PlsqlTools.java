package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class PlsqlTools {
    private static final Map<String,String> DDL=new LinkedHashMap<>();
    static {
        DDL.put("PLSQL_PROFILER_RUNS","CREATE TABLE plsql_profiler_runs (runid NUMBER PRIMARY KEY, related_run NUMBER, run_owner VARCHAR2(128), run_date DATE, run_comment VARCHAR2(2047), run_total_time NUMBER, run_system_info VARCHAR2(2047), run_comment1 VARCHAR2(2047), spare1 VARCHAR2(256))");
        DDL.put("PLSQL_PROFILER_UNITS","CREATE TABLE plsql_profiler_units (runid NUMBER REFERENCES plsql_profiler_runs, unit_number NUMBER, unit_type VARCHAR2(128), unit_owner VARCHAR2(128), unit_name VARCHAR2(128), unit_timestamp DATE, total_time NUMBER DEFAULT 0 NOT NULL, spare1 NUMBER, spare2 NUMBER, PRIMARY KEY (runid, unit_number))");
        DDL.put("PLSQL_PROFILER_DATA","CREATE TABLE plsql_profiler_data (runid NUMBER, unit_number NUMBER, line# NUMBER NOT NULL, total_occur NUMBER, total_time NUMBER, min_time NUMBER, max_time NUMBER, spare1 NUMBER, spare2 NUMBER, spare3 NUMBER, spare4 NUMBER, PRIMARY KEY (runid, unit_number, line#), FOREIGN KEY (runid, unit_number) REFERENCES plsql_profiler_units)");
        DDL.put("PLSQL_PROFILER_RUNNUMBER","CREATE SEQUENCE plsql_profiler_runnumber START WITH 1 NOCACHE");
    }
    private static final Set<String> TYPES=Set.of("PROCEDURE","FUNCTION","PACKAGE","PACKAGE BODY","TRIGGER","TYPE","TYPE BODY");
    private final SqlTab tab;
    private final OracleMetadata metadata;
    private Integer run;
    private String schema;
    PlsqlTools(SqlTab tab) {
        this.tab=tab;
        metadata=new OracleMetadata(tab,new OracleMetadata.Operation());
    }
    void reset(){run=null;schema=null;}
    boolean profiling(){return run!=null;}

    JsonObject dispatch(String cmd,JsonObject data,boolean readOnly)throws SQLException {
        return switch(cmd) {
            case "debug.objects" -> states(data);
            case "debug.compile","profile.createTables" -> prepare(cmd,data,readOnly);
            case "profile.state" -> {
                var missing=missing();
                yield object("type",cmd,"production",tab.production,"transactionPending",tab.pending,
                    "missing",missing,"tablesReady",missing.isEmpty(),"ddl",DDL.values());
            }
            case "profile.source" -> {
                String owner=name(text(data,"owner","")),unit=name(text(data,"name","")),type=type(text(data,"unitType",""));
                var source=metadata.definition(owner,unit,type.replace(" BODY",""),type.endsWith(" BODY"));
                yield object("type",cmd,"owner",owner,"name",unit,"unitType",type,"text",source.get("text"));
            }
            case "profile.start" -> start(readOnly);
            case "profile.finish" -> finish();
            default -> throw new IllegalArgumentException(cmd);
        };
    }

    static String name(String value)throws SQLException {
        if(!value.matches("[A-Za-z][A-Za-z0-9_$#]{0,127}"))throw new SQLException("A plain Oracle identifier is required.");
        return value.toUpperCase(Locale.ROOT);
    }
    static String type(String value)throws SQLException {
        if(!TYPES.contains(value))throw new SQLException("Unsupported PL/SQL unit type.");
        return value;
    }
    private record Unit(String owner,String name,String type) {}
    private Set<Unit> units(JsonObject data)throws SQLException {
        var result=new LinkedHashSet<Unit>();
        var objects=data.getAsJsonArray("objects");
        if(objects.size()>100)throw new SQLException("Select at most 100 PL/SQL units.");
        String current=metadata.currentSchema();
        for(var item:objects) {
            var obj=item.getAsJsonObject();
            String owner=text(obj,"owner","");
            result.add(new Unit(name(owner.isEmpty()?current:owner),name(text(obj,"name","")),type(text(obj,"type",""))));
        }
        return result;
    }
    private JsonObject states(JsonObject data)throws SQLException {
        var states=new JsonArray();
        for(var u:units(data)) {
            metadata.read("SELECT MAX(plsql_debug) FROM all_plsql_object_settings WHERE owner=? AND name=? AND type=?",
                List.of(u.owner,u.name,u.type),r->states.add(object("owner",u.owner,"name",u.name,"type",u.type,
                    "exists",r.getString(1)!=null,"debugInfo","TRUE".equals(r.getString(1)))));
        }
        return object("type","debug.objects","production",tab.production,"objects",states);
    }
    private Set<String> missing()throws SQLException {
        var missing=new LinkedHashSet<>(DDL.keySet());
        metadata.read("""
            SELECT object_name FROM all_objects WHERE object_name IN
            ('PLSQL_PROFILER_RUNS','PLSQL_PROFILER_UNITS','PLSQL_PROFILER_DATA','PLSQL_PROFILER_RUNNUMBER')
            AND (owner=SYS_CONTEXT('USERENV','CURRENT_SCHEMA') OR owner='PUBLIC')
            """,List.of(),r->missing.remove(r.getString(1)));
        return missing;
    }
    private JsonObject prepare(String cmd,JsonObject data,boolean readOnly)throws SQLException {
        boolean debug=cmd.equals("debug.compile");
        String reply=debug?"debug.compiled":"profile.tablesCreated";
        try {
            if(tab.production)throw new SQLException("Debug compilation and profiler setup are disabled on PROD connections.");
            if(readOnly||run!=null)throw new SQLException("Finish analysis or profiling before running DDL.");
            tab.requireClean();
            tab.refreshPending();
            tab.requireClean();
            if(debug) {
                for(var u:units(data)) {
                    String kind=u.type.replace(" BODY","");
                    String sql="ALTER "+kind+" \""+u.owner+"\".\""+u.name+"\" COMPILE DEBUG"+(kind.equals(u.type)?"":" BODY");
                    tab.control(sql,30);
                }
            }else for(String key:missing())tab.control(DDL.get(key),30);
            return object("type",reply,"success",true);
        }catch(SQLException e) {
            if(tab.connectionLost(e))throw e;
            return object("type",reply,"success",false,"message",e.getMessage());
        }
    }

    private JsonObject start(boolean readOnly)throws SQLException {
        if(run!=null)throw new SQLException("This tab is already profiling.");
        if(readOnly)throw new SQLException("Finish read-only analysis before profiling.");
        if(!missing().isEmpty())throw new SQLException("Profiler tables are missing.");
        schema=metadata.currentSchema();
        try(var call=tab.connection.prepareCall("DECLARE r BINARY_INTEGER; BEGIN DBMS_PROFILER.START_PROFILER(run_comment=>'fbsDB',run_number=>r); ? := r; END;")) {
            call.setQueryTimeout(15);
            call.registerOutParameter(1,Types.INTEGER);
            call.execute();
            int id=call.getInt(1);
            if(call.wasNull())throw new SQLException("DBMS_PROFILER did not return a run number.");
            run=id;
            return object("type","profile.started","runId",id);
        }
    }

    private record Line(int line,long occurrences,long totalNs,long minNs,long maxNs) {
        Line merge(Line other) {
            return new Line(line,occurrences+other.occurrences,totalNs+other.totalNs,
                Math.min(minNs,other.minNs),Math.max(maxNs,other.maxNs));
        }
    }
    private JsonObject finish()throws SQLException {
        if(run==null)throw new SQLException("This tab is not profiling.");
        int id=run;
        tab.control("BEGIN DBMS_PROFILER.STOP_PROFILER; END;",15);
        run=null;
        tab.refreshPending();
        if(!schema.equals(metadata.currentSchema()))throw new SQLException("The schema changed during profiling. The report was retained.");
        var args=List.of(Integer.toString(id));
        long[] elapsed={0};
        metadata.read("SELECT run_total_time FROM plsql_profiler_runs WHERE runid=?",args,r->elapsed[0]=r.getLong(1));
        var groups=new LinkedHashMap<Unit,TreeMap<Integer,Line>>();
        metadata.read("""
            SELECT u.unit_owner,u.unit_name,u.unit_type,d.line#,d.total_occur,d.total_time,d.min_time,d.max_time
            FROM plsql_profiler_units u JOIN plsql_profiler_data d ON d.runid=u.runid AND d.unit_number=u.unit_number
            WHERE u.runid=? AND (d.total_occur>0 OR d.total_time>0) ORDER BY u.unit_number,d.line#
            """,args,r->{
                String type=r.getString(3);
                Unit unit="ANONYMOUS BLOCK".equals(type)?new Unit("","",type):new Unit(r.getString(1),r.getString(2),type);
                int line=r.getInt(4);
                groups.computeIfAbsent(unit,k->new TreeMap<>()).merge(line,
                    new Line(line,r.getLong(5),r.getLong(6),r.getLong(7),r.getLong(8)),Line::merge);
            });
        var units=new ArrayList<JsonObject>();
        long total=0;
        for(var entry:groups.entrySet()) {
            var u=entry.getKey();
            var lines=entry.getValue().values();
            long time=lines.stream().mapToLong(Line::totalNs).sum();
            total+=time;
            units.add(object("owner",u.owner,"name",u.name,"type",u.type,"totalNs",time,"lines",lines));
        }
        units.sort(Comparator.comparingLong((JsonObject u)->u.get("totalNs").getAsLong()).reversed());
        // Keep cleanup independent of any uncommitted application DML on the tab.
        try(var cleanup=tab.connection.prepareCall("""
            DECLARE PRAGMA AUTONOMOUS_TRANSACTION;
            BEGIN
              DELETE FROM plsql_profiler_data WHERE runid=?;
              DELETE FROM plsql_profiler_units WHERE runid=?;
              DELETE FROM plsql_profiler_runs WHERE runid=?;
              COMMIT;
            EXCEPTION WHEN OTHERS THEN ROLLBACK; RAISE;
            END;
            """)) {
            cleanup.setQueryTimeout(15);
            for(int i=1;i<=3;i++)cleanup.setInt(i,id);
            cleanup.execute();
        }
        return object("type","profile.report","transactionPending",tab.pending,
            "report",object("runId",id,"totalNs",Math.max(total,elapsed[0]),"units",units));
    }
}
