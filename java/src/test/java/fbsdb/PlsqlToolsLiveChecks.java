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
        }finally{db.rollback();db.setAutoCommit(auto);}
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
        System.out.println("Passed interactive Oracle breakpoint, stack, source, variable value, step over, continue and stop.");
    }
}
