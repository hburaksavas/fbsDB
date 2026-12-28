package fbsdb;

import com.google.gson.JsonObject;
import java.sql.*;
import java.util.List;
import static fbsdb.Contract.*;

final class PlsqlToolsLiveChecks {
    private static void check(boolean ok,Object detail){if(!ok)throw new AssertionError(detail);}
    private static JsonObject send(SqlTab tab,String cmd,JsonObject data)throws SQLException {
        var reply=tab.dispatch(cmd,data);
        Contract.reply(reply);
        return reply;
    }
    static void run(Connection db,String user,String password)throws Exception {
        boolean auto=db.getAutoCommit();
        db.setAutoCommit(false);
        var tab=new SqlTab();
        tab.connection=db;
        var unit=object("name","fbsj_test_p","type","PROCEDURE");
        var objects=object("objects",List.of(unit,unit));
        try(var observer=DriverManager.getConnection(db.getMetaData().getURL(),user,password);
            var s=observer.createStatement()) {
            tab.production=true;
            var state=send(tab,"profile.state",object());
            check(state.get("production").getAsBoolean()&&state.getAsJsonArray("missing").size()==4,state);
            check(!send(tab,"profile.createTables",object()).get("success").getAsBoolean(),"PROD tables");
            check(!send(tab,"debug.compile",objects).get("success").getAsBoolean(),"PROD compile");
            tab.production=false;
            tab.dispatch("sql.execute",object("sql","INSERT INTO FBSJ_UI VALUES(10)"));
            check(!send(tab,"profile.createTables",object()).get("success").getAsBoolean(),"pending setup");
            check(!send(tab,"debug.compile",objects).get("success").getAsBoolean(),"pending compile");
            tab.dispatch("transaction.rollback",object());
            var created=send(tab,"profile.createTables",object());
            check(created.get("success").getAsBoolean(),created);
            check(send(tab,"profile.state",object()).get("tablesReady").getAsBoolean(),"tables ready");
            var compiled=send(tab,"debug.compile",objects);
            check(compiled.get("success").getAsBoolean(),compiled);
            var states=send(tab,"debug.objects",objects).getAsJsonArray("objects");
            check(states.size()==1&&states.get(0).getAsJsonObject().get("debugInfo").getAsBoolean(),states);
            var source=send(tab,"profile.source",object("owner",user,"name","FBSJ_TEST_P","unitType","PROCEDURE"));
            check(text(source,"text","").contains("Procedure accepted"),source);
            var start=send(tab,"profile.start",object());
            try{send(tab,"profile.start",object());throw new AssertionError("duplicate start");}
            catch(SQLException expected){check(expected.getMessage().contains("already profiling"),expected);}
            tab.dispatch("sql.execute",object("sql","BEGIN INSERT INTO FBSJ_UI VALUES(11); FOR i IN 1..3 LOOP FBSJ_TEST_P(i); END LOOP; END;"));
            var result=send(tab,"profile.finish",object());
            var report=result.getAsJsonObject("report");
            check(report.get("runId").equals(start.get("runId"))&&report.get("units").toString().contains("FBSJ_TEST_P"),report);
            check(tab.pending&&result.get("transactionPending").getAsBoolean(),result);
            try(var local=db.createStatement();var r=local.executeQuery("SELECT COUNT(*) FROM FBSJ_UI WHERE n=11")){
                check(r.next()&&r.getInt(1)==1,"cleanup rolled back user DML");
            }
            try(var r=s.executeQuery("SELECT (SELECT COUNT(*) FROM FBSJ_UI),(SELECT COUNT(*) FROM plsql_profiler_runs) FROM dual")){
                check(r.next()&&r.getInt(1)==0&&r.getInt(2)==0,"cleanup committed DML or left report rows");
            }
            tab.dispatch("transaction.rollback",object());
            debug(tab,user,password);
            System.out.println("Passed debug compilation, PROD and pending DDL guards, profiler setup, source, report and isolated cleanup.");
        }finally{if(!db.isClosed()){db.rollback();db.setAutoCommit(auto);}}
    }
    private static void debug(SqlTab tab,String user,String password)throws SQLException {
        String url=tab.connection.getMetaData().getURL();
        tab.debugger.configure(new ConnectionStore(),object("id","fixture","nls",object(),"descriptor",url.substring(url.indexOf('@')+1)),
            object("user",user,"password",password));
        var point=object("owner",user,"type","PROCEDURE","name","FBSJ_TEST_P","line",3);
        send(tab,"debug.start",object("breakpoints",List.of(point)));
        var events=new java.util.ArrayList<String>();
        var result=tab.dispatch("sql.execute",object("sql","BEGIN FBSJ_TEST_P(42); END;"),event->{
            String kind=text(event,"type","");
            if(!kind.startsWith("debug."))return;
            events.add(kind);
            try{
                Contract.reply(event);
                if(kind.equals("debug.breakpoints"))check(event.getAsJsonArray("breakpoints").get(0).getAsJsonObject().get("set").getAsBoolean(),event);
                if(kind.equals("debug.paused")){
                    if(java.util.Collections.frequency(events,kind)==1){
                        var frame=event.getAsJsonArray("frames").get(0).getAsJsonObject();
                        check(text(frame,"name","").equals("FBSJ_TEST_P"),event);
                        var source=tab.debugger.command("debug.source",object("owner",user,"name","FBSJ_TEST_P","unitType","PROCEDURE"));
                        check(text(source,"text","").contains("Procedure accepted"),source);
                        var values=tab.debugger.command("debug.values",object("frame",frame.get("frame"),"names",List.of("P_N")));
                        check(values.toString().contains("42"),values);
                        tab.debugger.command("debug.continue",object("mode","over"));
                    }else tab.debugger.command("debug.continue",object("mode","continue"));
                }
            }catch(SQLException e){throw new AssertionError(e);}
        });
        check(java.util.Collections.frequency(events,"debug.paused")>=2&&events.contains("debug.ended")&&result.toString().contains("Procedure accepted"),events+" "+result);
        send(tab,"debug.start",object("breakpoints",List.of()));
        var stopped=new java.util.concurrent.atomic.AtomicBoolean();
        try {
            tab.dispatch("sql.execute",object("sql","BEGIN FBSJ_TEST_P(22); INSERT INTO FBSJ_UI VALUES(99); END;"),event->{
                if("debug.paused".equals(text(event,"type",""))){
                    stopped.set(true);
                    try{tab.debugger.command("debug.stop",object());}catch(SQLException e){throw new AssertionError(e);}
                }
            });
        }catch(SQLException e){if(!stopped.get()||tab.connectionLost(e))throw e;}
        check(stopped.get()&&!tab.debugger.armed(),"debug stop");
        try(var s=tab.connection.createStatement();var r=s.executeQuery("SELECT COUNT(*) FROM FBSJ_UI WHERE n=99")){
            check(r.next()&&r.getInt(1)==0,"debug stop allowed the remaining DML");
        }
        expressions(tab,user);
        javaErrors(tab);
        System.out.println("Passed interactive Oracle breakpoint, stack, source, variable value, step over, continue and stop.");
    }

    private static final JsonObject TYPES=object("N","NUMBER","S","VARCHAR2(5)","B","BOOLEAN","D","DATE","I","PLS_INTEGER");
    private static JsonObject evaluate(SqlTab tab,JsonObject frame,String... expressions)throws SQLException {
        var reply=tab.debugger.command("debug.evaluate",object("frame",frame.get("frame"),"expressions",List.of(expressions),"types",TYPES));Contract.reply(reply);return reply;
    }
    private static String shown(SqlTab tab,JsonObject frame,String expression)throws SQLException {
        var result=evaluate(tab,frame,expression).getAsJsonArray("results").get(0).getAsJsonObject();
        return text(result,"state","").equals("error")?"error: "+text(result,"message",""):text(result,"value","NULL");
    }
    private static String set(SqlTab tab,JsonObject frame,String name,String value)throws SQLException {
        var reply=tab.debugger.command("debug.setValue",object("frame",frame.get("frame"),"name",name,"value",value));Contract.reply(reply);return text(reply,"message",null);
    }
    /** Conditions, watches and changed values, with the decimal comma that only the debugged session uses. */
    private static void expressions(SqlTab tab,String user)throws SQLException {
        try(var s=tab.connection.createStatement()) {
            s.execute("ALTER SESSION SET NLS_NUMERIC_CHARACTERS=',.'");
            s.execute("""
                CREATE OR REPLACE PROCEDURE FBSJ_DEBUG_E(p_n IN NUMBER) IS
                  TYPE r_t IS RECORD(id NUMBER, name VARCHAR2(20)); r r_t;
                  TYPE t_t IS TABLE OF VARCHAR2(20) INDEX BY PLS_INTEGER; t t_t;
                  n NUMBER := 0.5; s VARCHAR2(5) := '007'; b BOOLEAN := FALSE; d DATE := DATE '2026-01-02'; e VARCHAR2(9);
                BEGIN
                  r.name := 'ada'; t(1) := 'bir';
                  FOR i IN 1..200 LOOP
                    n := n + 1;
                  END LOOP;
                  DBMS_OUTPUT.PUT_LINE(n||'|'||s||'|'||r.name||'|'||t(1)||'|'||CASE WHEN b THEN 'T' ELSE 'F' END||'|'||e);
                END;""");
            s.execute("ALTER PROCEDURE FBSJ_DEBUG_E COMPILE DEBUG");
        }
        try{send(tab,"debug.start",object("breakpoints",List.of(object("owner",user,"type","PROCEDURE","name","FBSJ_DEBUG_E","line",8,"condition","1; COMMIT"))));throw new AssertionError("several statements as a condition");}
        catch(SQLException expected){check(!tab.debugger.armed(),"refused condition leaves no session");}
        var unit=object("owner",user,"type","PROCEDURE","name","FBSJ_DEBUG_E","types",TYPES);
        var held=unit.deepCopy();held.addProperty("line",8);held.addProperty("condition","i >= 150 AND s = '007' AND MOD(i, 7) = 0 -- first multiple");
        var broken=unit.deepCopy();broken.addProperty("line",10);broken.addProperty("condition","missing_name = 1");
        send(tab,"debug.start",object("breakpoints",List.of(held,broken)));
        var pauses=new java.util.ArrayList<JsonObject>();
        var result=tab.dispatch("sql.execute",object("sql","BEGIN FBSJ_DEBUG_E(3); END;"),event->{
            if(!text(event,"type","").equals("debug.paused"))return;
            Contract.reply(event);pauses.add(event);
            var frame=event.getAsJsonArray("frames").get(0).getAsJsonObject();
            try {
                if(pauses.size()==1) {
                    check(event.get("line").getAsInt()==8&&!event.has("conditionError"),event);
                    for(String[] pair:new String[][]{{"i","154"},{"n","153,5"},{"n * 2","307"},{"b","FALSE"},{"NOT b","TRUE"},{"n > 100","TRUE"},{"e","NULL"},{"r.name","ada"},{"UPPER(r.name) || '; n'","ADA; n"},
                        {"t(1)","bir"},{"s || t(1)","007bir"},{"TO_CHAR(d,'YYYY')","2026"},{"s = '7'","FALSE"},{"p_n + 1","4"}})
                        check(pair[1].equals(shown(tab,frame,pair[0])),pair[0]+" = "+shown(tab,frame,pair[0]));
                    check(shown(tab,frame,"nope + 1").contains("NOPE")&&shown(tab,frame,"r").startsWith("error: ")&&shown(tab,frame,"n; COMMIT").startsWith("error: "),evaluate(tab,frame,"nope + 1","r","n; COMMIT"));
                    check(set(tab,frame,"N","2,5")==null&&shown(tab,frame,"n").equals("2,5"),"number");
                    check(set(tab,frame,"S","o'k")==null&&set(tab,frame,"B","TRUE")==null&&set(tab,frame,"E","")==null&&set(tab,frame,"R.NAME","eve")==null&&set(tab,frame,"T(1)","iki")==null,"other types");
                    check(set(tab,frame,"S","too long")!=null&&set(tab,frame,"N","x")!=null&&set(tab,frame,"P_N","4")!=null&&set(tab,frame,"N := 1; N","4")!=null,"refused values");
                    check(shown(tab,frame,"s").equals("o'k")&&shown(tab,frame,"b").equals("TRUE"),"values after refusals");
                } else check(event.get("line").getAsInt()==10&&text(event,"conditionError","").contains("MISSING_NAME"),event);
                tab.debugger.command("debug.continue",object("mode","continue"));
            }catch(SQLException e){throw new AssertionError(e);}
        });
        // The changed s makes the condition false for the later multiples of seven.
        check(pauses.size()==2&&result.get("output").toString().contains("49,5|o'k|eve|iki|T|"),pauses.size()+" "+result);
        System.out.println("Passed breakpoint conditions, watches and changed values with another decimal character.");
    }
    private static void javaErrors(SqlTab tab)throws SQLException {
        try(var s=tab.connection.createStatement();var r=s.executeQuery("SELECT COUNT(*) FROM all_objects WHERE object_name='DBMS_JAVA'")){r.next();if(r.getInt(1)==0){System.out.println("SKIP Java sources: no Java in this database");return;}}
        try{tab.dispatch("sql.execute",object("sql","CREATE OR REPLACE AND COMPILE JAVA SOURCE NAMED \"FbsjBroken\" AS\npublic class FbsjBroken { int x = \"a\"; }"));throw new AssertionError("a broken Java source looked compiled");}
        catch(SQLException expected){check(expected.getMessage().contains("compilation errors")&&expected.getMessage().contains("FbsjBroken")&&!tab.pending,expected);System.out.println(expected.getMessage());}
        tab.dispatch("sql.execute",object("sql","CREATE OR REPLACE AND COMPILE JAVA SOURCE NAMED \"FbsjBroken\" AS\npublic class FbsjBroken { int x = 1; }"));
        tab.dispatch("sql.execute",object("sql","DROP JAVA SOURCE \"FbsjBroken\""));
    }
}
