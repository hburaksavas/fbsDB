package fbsdb;

import com.google.gson.*;
import com.sun.jna.platform.win32.Crypt32Util;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static fbsdb.Contract.*;

/** The controller owns a second physical session. Never take the target tab lock while paused. */
final class OracleDebugger {
    // Time to read a paused call, and the longest run between two pauses. The call holds its locks meanwhile.
    private static final int WAIT_SECONDS=900;
    interface Connector {Connection open()throws Exception;}
    private final SqlTab tab;
    private Connector connector;
    private volatile Connection controller;
    private volatile boolean running,stopping;
    private boolean paused,expired;
    private int depth;
    private final BlockingQueue<String> steps=new ArrayBlockingQueue<>(1);
    private JsonArray points;
    private DebugExpressions expressions;
    OracleDebugger(SqlTab tab){this.tab=tab;}
    boolean armed(){return controller!=null;}
    /** Another physical session of the tab's profile and user, for the database tools. The caller closes it. */
    Connection openAnother()throws SQLException {
        var open=connector;
        if(open==null)throw new SQLException("Connect this tab to Oracle first.");
        try{return open.open();}
        catch(Exception e){throw new SQLException("The database tools could not open their own session: "+e.getMessage(),e);}
    }

    void configure(ConnectionStore store,JsonObject profile,JsonObject payload) {
        String user=text(payload,"user",text(profile,"user",""));
        byte[] bytes=text(payload,"password","").getBytes(StandardCharsets.UTF_8);
        try {
            byte[] protectedPassword=bytes.length==0?null:Crypt32Util.cryptProtectData(bytes);
            connector=()->{
                byte[] clear=protectedPassword==null?new byte[0]:Crypt32Util.cryptUnprotectData(protectedPassword);
                try{return store.connect(profile,object("user",user,"password",new String(clear,StandardCharsets.UTF_8)));}
                finally{Arrays.fill(clear,(byte)0);}
            };
        }catch(RuntimeException e){connector=null;}
        finally{Arrays.fill(bytes,(byte)0);}
    }

    synchronized JsonObject start(JsonObject data)throws SQLException {
        if(armed())throw new SQLException("This tab is already debugging.");
        if(connector==null)throw new SQLException("Reconnect this tab before debugging.");
        points=new JsonArray();
        if(data.get("breakpoints") instanceof JsonArray array) {
            if(array.size()>500)throw new SQLException("Select at most 500 breakpoints.");
            for(var item:array) {
                var bp=item.getAsJsonObject();
                int line=bp.get("line").getAsInt();
                if(line<1)throw new SQLException("Invalid breakpoint line.");
                var point=object("owner",PlsqlTools.name(text(bp,"owner","")),"name",PlsqlTools.name(text(bp,"name","")),
                    "type",PlsqlTools.type(text(bp,"type","")),"line",line);
                String condition=text(bp,"condition","");
                if(!condition.isBlank()){DebugExpressions.check(condition);point.addProperty("condition",condition);point.add("types",bp.get("types"));}
                points.add(point);
            }
        }
        try(var sql=tab.connection.createStatement()){
            sql.setQueryTimeout(5);
            try(var r=sql.executeQuery("SELECT 1 FROM session_privs WHERE privilege='DEBUG CONNECT SESSION'")){
                if(!r.next())throw new SQLException("This account lacks DEBUG CONNECT SESSION.");
            }
        }
        steps.clear();stopping=false;paused=false;expired=false;
        try{var opened=connector.open();try{expressions=new DebugExpressions(tab.connection,opened);}catch(SQLException e){opened.close();throw e;}opened.setNetworkTimeout(Runnable::run,(WAIT_SECONDS+30)*1000);controller=opened;}
        catch(Exception e){throw new SQLException("Cannot connect the Oracle debugger: "+e.getMessage(),e);}
        return object("type","debug.ready");
    }

    synchronized JsonObject command(String cmd,JsonObject data)throws SQLException {
        if(cmd.equals("debug.stop")) {
            if(!armed())return null;
            stopping=true;
            if(!running){release();return object("type","debug.ended","message","Debugging stopped.");}
            steps.clear();steps.offer("abort");
            return null;
        }
        if(!paused||stopping||!armed())throw new SQLException("The debugger is not paused.");
        switch(cmd) {
            case "debug.continue" -> {
                String mode=text(data,"mode","");
                if(!Set.of("into","out","over","continue").contains(mode))throw new SQLException("Unknown debugger step.");
                paused=false;steps.add(mode);
                return null;
            }
            case "debug.source" -> {
                String owner=PlsqlTools.name(text(data,"owner","")),name=PlsqlTools.name(text(data,"name",""));
                String type=PlsqlTools.type(text(data,"unitType",""));
                var reader=new SqlTab();reader.connection=controller;
                var source=new OracleMetadata(reader,new OracleMetadata.Operation()).definition(owner,name,type.replace(" BODY",""),type.endsWith(" BODY"));
                return object("type",cmd,"owner",owner,"name",name,"unitType",type,"text",source.get("text"));
            }
            case "debug.values" -> {
                int frame=frame(data);
                var values=new JsonArray();
                var seen=new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
                try(var c=controller.prepareCall("DECLARE v VARCHAR2(32767); BEGIN ? := DBMS_DEBUG.GET_VALUE(?, ?, v, NULL); ? := SUBSTR(v,1,4000); END;")) {
                    c.setQueryTimeout(10);
                    c.registerOutParameter(1,Types.INTEGER);c.registerOutParameter(4,Types.VARCHAR);
                    c.setInt(3,frame);
                    for(var v:data.getAsJsonArray("names")) {
                        if(seen.size()>=200)break;
                        String name=v.getAsString();
                        if(!DebugExpressions.PATH.matcher(name).matches()||!seen.add(name))continue;
                        c.setString(2,name);c.execute();
                        int status=c.getInt(1);
                        if(status!=3)values.add(object("name",name,"state",status==0?"value":status==32?"null":"unavailable",
                            "value",status==0?c.getString(4):null));
                    }
                }
                return object("type",cmd,"frame",data.get("frame"),"values",values);
            }
            case "debug.evaluate" -> {
                int frame=frame(data);var results=new JsonArray();
                for(var item:data.getAsJsonArray("expressions")) {
                    if(results.size()>=50)break;
                    String expression=item.getAsString();var result=object("expression",expression);
                    try{String value=expressions.show(expression,data.get("types"),frame);result.addProperty("state",value==null?"null":"value");result.addProperty("value",value==null?null:value.substring(0,Math.min(4000,value.length())));}
                    catch(SQLException e){if(controller==null||controller.isClosed())throw e;result.addProperty("state","error");result.addProperty("message",e.getMessage());}
                    results.add(result);
                }
                return object("type",cmd,"frame",data.get("frame"),"results",results);
            }
            case "debug.setValue" -> {
                return object("type",cmd,"frame",data.get("frame"),"name",text(data,"name",""),
                    "message",expressions.assign(text(data,"name",""),text(data,"value",null),frame(data)));
            }
            default -> throw new SQLException("Unknown debugger command.");
        }
    }

    private int frame(JsonObject data)throws SQLException {
        int frame=data.get("frame").getAsInt();
        if(frame<0||frame>depth)throw new SQLException("Invalid debugger frame.");
        return frame==depth?0:frame;
    }
    /** A breakpoint whose condition does not hold is passed. One that cannot be evaluated pauses and says why. */
    private boolean passed(JsonObject event)throws SQLException {
        if(event.get("reason").getAsInt()!=3)return false;
        int number=event.get("breakpoint").getAsInt();
        for(var item:points) {
            var bp=item.getAsJsonObject();
            if(!bp.has("condition")||!bp.has("number")||bp.get("number").getAsInt()!=number)continue;
            try{return !expressions.holds(text(bp,"condition",""),bp.get("types"));}
            catch(SQLException e){if(stopping||controller==null||controller.isClosed())throw e;event.addProperty("conditionError",e.getMessage());return false;}
        }
        return false;
    }

    private void breakpoints(Consumer<JsonObject> progress)throws SQLException {
        for(var item:points) {
            var bp=item.getAsJsonObject();
            String namespace=switch(text(bp,"type","")) {
                case "PACKAGE BODY","TYPE BODY" -> "namespace_pkg_body";
                case "TRIGGER" -> "namespace_trigger";
                default -> "namespace_pkgspec_or_toplevel";
            };
            try(var c=controller.prepareCall("DECLARE p DBMS_DEBUG.program_info; n BINARY_INTEGER; BEGIN p.namespace:=DBMS_DEBUG."+namespace+
                "; p.name:=?; p.owner:=?; ?:=DBMS_DEBUG.SET_BREAKPOINT(p,?,n); ?:=n; END;")) {
                c.setQueryTimeout(10);c.setString(1,text(bp,"name",""));c.setString(2,text(bp,"owner",""));
                c.registerOutParameter(3,Types.INTEGER);c.setInt(4,bp.get("line").getAsInt());c.registerOutParameter(5,Types.INTEGER);c.execute();
                int status=c.getInt(3);
                bp.addProperty("set",status==0);
                if(status==0)bp.addProperty("number",c.getInt(5));
                if(status!=0)bp.addProperty("message","Oracle refused the breakpoint (DBMS_DEBUG status "+status+").");
            }
        }
        progress.accept(object("type","debug.breakpoints","breakpoints",points));
    }

    private JsonArray frames()throws SQLException {
        try(var c=controller.prepareCall("""
            DECLARE bt DBMS_DEBUG.backtrace_table; s VARCHAR2(32767);
            BEGIN DBMS_DEBUG.PRINT_BACKTRACE(bt);
              FOR i IN REVERSE 1..bt.COUNT LOOP
                EXIT WHEN LENGTHB(s)>31000;
                s:=s||i||CHR(9)||bt(i).owner||CHR(9)||bt(i).name||CHR(9)||bt(i).line#||CHR(9)||
                  CASE bt(i).libunittype WHEN DBMS_DEBUG.LibunitType_procedure THEN 'PROCEDURE'
                  WHEN DBMS_DEBUG.LibunitType_function THEN 'FUNCTION' WHEN DBMS_DEBUG.LibunitType_package THEN 'PACKAGE'
                  WHEN DBMS_DEBUG.LibunitType_package_body THEN 'PACKAGE BODY' WHEN DBMS_DEBUG.LibunitType_trigger THEN 'TRIGGER'
                  ELSE 'BLOCK' END||CHR(10);
              END LOOP;
              ?:=s;
            END;
            """)) {
            c.setQueryTimeout(10);c.registerOutParameter(1,Types.VARCHAR);c.execute();
            var result=new JsonArray();
            for(String row:Objects.toString(c.getString(1),"").split("\n")) {
                String[] p=row.split("\t");
                if(p.length==5)result.add(object("frame",Integer.parseInt(p[0]),"owner",p[1],"name",p[2],
                    "line",p[3].isEmpty()?0:Integer.parseInt(p[3]),"type",p[4]));
            }
            return result;
        }
    }

    private JsonObject step(String mode)throws SQLException {
        String flag=switch(mode) {
            case "over" -> "DBMS_DEBUG.break_next_line";
            case "into" -> "DBMS_DEBUG.break_any_call";
            case "out" -> "DBMS_DEBUG.break_any_return";
            case "abort" -> "DBMS_DEBUG.abort_execution";
            default -> "0";
        };
        String call=mode.equals("sync")?"SYNCHRONIZE(info,":"CONTINUE(info,"+flag+",";
        try(var c=controller.prepareCall("DECLARE info DBMS_DEBUG.runtime_info; BEGIN ?:=DBMS_DEBUG."+call+
            "DBMS_DEBUG.info_getStackDepth+DBMS_DEBUG.info_getBreakpoint+DBMS_DEBUG.info_getLineinfo); "+
            "? := info.terminated; ? := info.stackdepth; ? := info.line#; ? := info.reason; ? := info.program.owner; ? := info.program.name; ? := info.breakpoint; END;")) {
            c.setQueryTimeout(mode.equals("sync")?15:WAIT_SECONDS);
            for(int i=1;i<=8;i++)c.registerOutParameter(i,i==6||i==7?Types.VARCHAR:Types.INTEGER);
            c.execute();
            if(c.getInt(1)!=0)throw new SQLException("DBMS_DEBUG returned status "+c.getInt(1));
            if(c.getInt(2)==1)return null;
            depth=c.getInt(3);
            return object("type","debug.paused","depth",depth,"line",c.getInt(4),"reason",c.getInt(5),
                "owner",c.getString(6),"name",c.getString(7),"breakpoint",c.getInt(8));
        }
    }

    void execute(CallableStatement target,Consumer<JsonObject> progress)throws SQLException {
        synchronized(this){
            if(!armed()||stopping)throw new SQLException("Debugging stopped.");
            running=true;
        }
        progress.accept(object("type","debug.running"));
        try(var init=tab.connection.prepareCall("BEGIN ? := DBMS_DEBUG.INITIALIZE(); END;")) {
            init.setQueryTimeout(10);init.registerOutParameter(1,Types.VARCHAR);init.execute();
            try(var attach=controller.prepareCall("BEGIN DBMS_DEBUG.ATTACH_SESSION(?); END;")) {
                attach.setQueryTimeout(10);attach.setString(1,init.getString(1));attach.execute();
            }
            if(stopping)throw new SQLException("Debugging stopped.");
            try(var enable=tab.connection.createStatement()){
                enable.setQueryTimeout(10);enable.execute("BEGIN DBMS_DEBUG.DEBUG_ON(); END;");
            }
        }
        FutureTask<Boolean> call=new FutureTask<>(target::execute);
        Thread.ofPlatform().daemon().name("Oracle debug target").start(call);
        boolean ended=false;
        try {
            if(step("sync")!=null) {
                if(!points.isEmpty())breakpoints(progress);
                String mode=points.isEmpty()?"into":"continue";
                while(true) {
                    var event=step(stopping?"abort":mode);
                    if(event==null)break;
                    if(!stopping&&mode.equals("continue")&&passed(event))continue;
                    if(!stopping) {
                        var frames=frames();event.add("frames",frames);
                        event.add("unitType",frames.isEmpty()?JsonNull.INSTANCE:frames.get(0).getAsJsonObject().get("type"));
                    }
                    synchronized(this){paused=!stopping;}
                    if(stopping)continue;
                    progress.accept(event);
                    mode=steps.poll(WAIT_SECONDS,TimeUnit.SECONDS);
                    if(mode==null){expired=true;stopping=true;mode="abort";}
                    synchronized(this){paused=false;}
                    progress.accept(object("type","debug.running"));
                }
            }
            ended=true;
            call.get(15,TimeUnit.SECONDS);
        }catch(ExecutionException e) {
            if(e.getCause() instanceof SQLException failure)throw failure;
            throw new SQLException(e.getCause());
        }catch(InterruptedException|TimeoutException e) {
            throw new SQLException("Debugger execution interrupted.",e);
        }finally {
            if(!ended||!call.isDone()) {
                try{target.cancel();}catch(SQLException ignored){}
                if(!call.isDone())tab.abort();
            }
            disable();
        }
    }
    private void disable()throws SQLException {
        if(tab.connection==null||tab.connection.isClosed())return;
        // DEBUG_OFF itself enters the debugger, so let that last call run to completion.
        var off=new FutureTask<Void>(()->{
            try(var statement=tab.connection.createStatement()) {
                statement.setQueryTimeout(12);
                statement.execute("BEGIN DBMS_DEBUG.DEBUG_OFF; END;");
            }
            return null;
        });
        Thread.ofPlatform().daemon().name("Oracle debugger cleanup").start(off);
        try {
            if(step("sync")!=null)while(step("continue")!=null){}
            off.get(15,TimeUnit.SECONDS);
        }catch(Exception failure) {
            if(off.isDone()) {
                try{off.get();return;}catch(Exception e){failure.addSuppressed(e);}
            }
            tab.abort();
            throw new SQLRecoverableException("Cannot disable Oracle debugging. Reconnect the tab.",failure);
        }
    }
    private void release() {
        var db=controller;
        controller=null;running=false;paused=false;
        if(db!=null)try{db.close();}catch(SQLException ignored){}
    }
    synchronized void finish(Consumer<JsonObject> progress) {
        if(!armed()&&!running)return;
        release();
        progress.accept(object("type","debug.ended","message",expired?"The paused call was aborted after "+WAIT_SECONDS/60+" minutes without a step.":stopping?"Debugging stopped.":null));
    }
    void abort() {
        stopping=true;steps.offer("abort");connector=null;
        var db=controller;controller=null;
        if(db!=null)try{db.abort(Runnable::run);}catch(SQLException ignored){}
    }
}
