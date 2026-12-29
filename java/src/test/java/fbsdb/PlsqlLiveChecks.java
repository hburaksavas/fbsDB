package fbsdb;

import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class PlsqlLiveChecks {
    static void run(Connection setup,String user,String password)throws Exception {
        String table="FBSPX_"+UUID.randomUUID().toString().replace("-","").substring(0,12);boolean previous=setup.getAutoCommit();setup.setAutoCommit(false);var tab=new SqlTab();tab.connection=setup;
        try(var ddl=setup.createStatement()) {
            ddl.executeUpdate("CREATE TABLE "+table+" (n NUMBER)");
            try {
                var result=tab.dispatch("sql.execute",object("sql","BEGIN DBMS_OUTPUT.PUT_LINE('hello'); :answer := :input + 1; END;\n/","parameters",List.of(object("name","input","type","NUMBER","value","41"),object("name","answer","type","NUMBER","direction","OUT"))));Contract.reply(result);require(result.getAsJsonArray("output").get(0).getAsString().equals("hello")&&text(result.getAsJsonArray("outParameters").get(0).getAsJsonObject(),"value","").equals("42")&&!tab.pending,"PL/SQL DBMS_OUTPUT and numeric OUT without pending transaction: "+result);
                result=tab.dispatch("sql.execute",object("sql","BEGIN :counter := :counter + 1; END;","parameters",List.of(object("name","counter","type","NUMBER","direction","IN OUT","value","5"))));require(text(result.getAsJsonArray("outParameters").get(0).getAsJsonObject(),"value","").equals("6"),"repeated-name IN OUT binds");
                result=tab.dispatch("sql.execute",object("sql","BEGIN :text := N'Unicode'; :date_value := DATE '2026-12-03'; END;","parameters",List.of(object("name","text","type","NVARCHAR2","direction","OUT"),object("name","date_value","type","DATE","direction","OUT"))));require(result.getAsJsonArray("outParameters").size()==2&&result.getAsJsonArray("outParameters").get(1).getAsJsonObject().getAsJsonObject("value").get("kind").getAsString().equals("temporal"),"national text and DATE output binds");
                tab.dispatch("sql.execute",object("sql","CALL FBSJ_TEST_P(:n)","parameters",List.of(object("name","n","type","NUMBER","value","1"))));
                String fail="RAISE_APPLICATION_ERROR(-20043,'Expected failure'); END;";
                for(String prefix:List.of("","INSERT INTO "+table+" VALUES (1); ","COMMIT; ")) {
                    if(prefix.startsWith("INSERT")) {
                        tab.dispatch("sql.execute",object("sql","BEGIN INSERT INTO "+table+" VALUES (0); END;"));
                        require(tab.pending,"PL/SQL DML reports pending work");
                    }
                    try {
                        tab.dispatch("sql.execute",object("sql","BEGIN "+prefix+fail));
                        throw new AssertionError("Expected Oracle call failure");
                    } catch(SQLException expected) {
                        require(expected.getErrorCode()==20043,"original PL/SQL error preserved");
                    }
                    require(tab.pending==prefix.startsWith("INSERT"),"transaction state after failing block: "+prefix);
                    if(tab.pending)try(var rows=ddl.executeQuery("SELECT n FROM "+table)) {
                        require(rows.next()&&rows.getInt(1)==0&&!rows.next(),"only earlier uncommitted work survives");
                    }
                }
                tab.dispatch("transaction.rollback",object());
                tab.dispatch("sql.execute",object("sql","BEGIN INSERT INTO "+table+" VALUES (2); COMMIT; END;"));require(!tab.pending,"explicit block Commit refreshes actual transaction state");
                tab.dispatch("transaction.autoCommit",object("enabled",true));tab.dispatch("sql.execute",object("sql","BEGIN INSERT INTO "+table+" VALUES (3); END;"));require(!tab.pending,"auto commit applies to PL/SQL DML");tab.dispatch("transaction.autoCommit",object("enabled",false));
                stopped(tab,table);
                try(var observer=DriverManager.getConnection(setup.getMetaData().getURL(),user,password)){observer.setAutoCommit(false);unchanged(tab,observer,table);}
                cursors(tab,table);
                System.out.println("Passed live PL/SQL blocks, DBMS_OUTPUT, NUMBER/NVARCHAR2/DATE OUT and repeated-name IN OUT binds, pending work and explicit/automatic Commit state.");
            } finally {setup.rollback();ddl.executeUpdate("DROP TABLE "+table+" PURGE");setup.setAutoCommit(previous);}
        }
    }
    private static com.google.gson.JsonObject call(SqlTab tab,String sql,List<?> parameters,Object... more)throws SQLException {
        var request=object("sql",sql,"parameters",parameters,"pageSize",100);for(int i=0;i<more.length;i+=2)request.add((String)more[i],new com.google.gson.Gson().toJsonTree(more[i+1]));
        return tab.dispatch("sql.execute",request);
    }
    private static com.google.gson.JsonObject cursor(com.google.gson.JsonObject reply,int index){return reply.getAsJsonArray("cursorResults").get(index).getAsJsonObject();}
    // DML without rows keeps its table locked. The reply says when rolling back loses nothing, and never when other work is open.
    private static void unchanged(SqlTab tab,Connection other,String table)throws Exception {
        String none="UPDATE "+table+" SET n=n WHERE 1=0",query="SELECT n FROM "+table;
        try(var admin=other.createStatement()) {
            for(String sql:List.of(none,"DELETE FROM "+table+" WHERE 1=0","INSERT INTO "+table+" SELECT 1 FROM dual WHERE 1=0")) {
                require(empty(tab,sql)&&tab.pending,"an empty transaction is reported: "+sql);
                try{admin.execute("LOCK TABLE "+table+" IN EXCLUSIVE MODE NOWAIT");throw new AssertionError("Expected the table lock");}catch(SQLException e){require(e.getErrorCode()==54,"the table is locked");}
                tab.dispatch("sql.execute",object("sql",query));require(empty(tab,none),"a repeat after a query is still empty");
                tab.dispatch("transaction.rollback",object());admin.execute("LOCK TABLE "+table+" IN EXCLUSIVE MODE NOWAIT");other.rollback();
            }
        }
        for(String work:List.of("INSERT INTO "+table+" VALUES (70)","BEGIN INSERT INTO "+table+" VALUES (70); END;")) for(boolean first:List.of(true,false)) {
            if(!first)require(empty(tab,none),"empty before the change");
            tab.dispatch("sql.execute",object("sql",work));
            require(!empty(tab,none)&&tab.pending,"earlier work is not called empty: "+work);
            require(tab.dispatch("sql.execute",object("sql",query+" WHERE n=70")).getAsJsonArray("rows").size()==1,"earlier work survives");
            tab.dispatch("transaction.rollback",object());
        }
        tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" VALUES (72)"));tab.dispatch("transaction.commit",object());
        tab.dispatch("sql.execute",object("sql",query+" FOR UPDATE"));require(!empty(tab,none),"locked rows are not called empty");
        tab.dispatch("transaction.rollback",object());tab.dispatch("sql.execute",object("sql","DELETE FROM "+table));tab.dispatch("transaction.commit",object());
    }
    private static boolean empty(SqlTab tab,String sql)throws SQLException {
        var reply=tab.dispatch("sql.execute",object("sql",sql));require(reply.get("rowsAffected").getAsInt()==0,"no rows: "+sql);
        Contract.reply(reply);return reply.get("emptyTransaction").getAsBoolean();
    }
    // A stopped or failed statement leaves only the work that really is pending, and keeps auto commit otherwise.
    private static void stopped(SqlTab tab,String table)throws Exception {
        for(String prefix:List.of("","INSERT INTO "+table+" VALUES (60); ")) {
            var run=java.util.concurrent.CompletableFuture.supplyAsync(()->{try{return tab.dispatch("sql.execute",object("sql","BEGIN "+prefix+"DBMS_SESSION.SLEEP(30); END;"));}catch(Exception e){throw new RuntimeException(e);}});
            Thread.sleep(1000);tab.cancel();
            var reply=run.get(15,java.util.concurrent.TimeUnit.SECONDS);
            require(reply.get("type").getAsString().equals("sql.cancelled")&&!tab.pending&&!reply.get("transactionPending").getAsBoolean(),"a stopped block rolls back its own work: "+prefix);
        }
        tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" VALUES (61)"));
        var run=java.util.concurrent.CompletableFuture.supplyAsync(()->{try{return tab.dispatch("sql.execute",object("sql","BEGIN DBMS_SESSION.SLEEP(30); END;"));}catch(Exception e){throw new RuntimeException(e);}});
        Thread.sleep(1000);tab.cancel();run.get(15,java.util.concurrent.TimeUnit.SECONDS);
        require(tab.pending,"earlier work stays pending after Stop");tab.dispatch("transaction.rollback",object());
        tab.dispatch("transaction.autoCommit",object("enabled",true));
        try{tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" VALUES ('x')"));throw new AssertionError("Expected a failed insert");}catch(SQLException expected){}
        require(!tab.pending&&tab.autoCommit,"a failed insert leaves nothing pending and keeps auto commit");
        tab.dispatch("transaction.autoCommit",object("enabled",false));
    }
    private static void cursors(SqlTab tab,String table)throws SQLException {
        var a=object("name","a","type","REFCURSOR","direction","OUT");var b=object("name","b","type","REFCURSOR","direction","OUT");var n=object("name","n","type","NUMBER","direction","OUT");
        var reply=call(tab,"BEGIN OPEN :a FOR SELECT level n,SYSTIMESTAMP t,TO_CLOB('x') c FROM dual CONNECT BY level<=250; OPEN :b FOR SELECT 'one' label FROM dual; :n := 7; END;",List.of(a,b,n));
        require(reply.getAsJsonArray("cursorResults").size()==2&&reply.getAsJsonArray("outParameters").size()==1&&text(reply.getAsJsonArray("outParameters").get(0).getAsJsonObject(),"value","").equals("7"),"cursors beside scalar OUT binds");
        var first=cursor(reply,0);require(text(first,"name","").equals("a")&&first.getAsJsonArray("rows").size()==100&&first.get("hasMore").getAsBoolean()&&first.getAsJsonArray("columns").size()==3,"first cursor page");
        require(cursor(reply,1).getAsJsonArray("rows").toString().equals("[[\"one\"]]")&&!cursor(reply,1).get("hasMore").getAsBoolean(),"second cursor");
        var more=tab.dispatch("sql.fetchNext",object("resultId",text(first,"resultId",""),"pageSize",500));
        require(text(more,"type","").equals("sql.page")&&more.getAsJsonArray("rows").size()==150&&more.getAsJsonArray("rows").get(149).getAsJsonArray().get(0).getAsString().equals("250")&&!more.get("hasMore").getAsBoolean(),"cursor pages continue after the call: "+more);

        reply=call(tab,"WITH FUNCTION f(n NUMBER) RETURN NUMBER IS v NUMBER; BEGIN v := n + 1; RETURN v; END; SELECT f(41) x FROM dual;",List.of());require(String.valueOf(reply.getAsJsonArray("rows")).contains("42"),"WITH FUNCTION query");
        reply=call(tab,"DECLARE c SYS_REFCURSOR; BEGIN OPEN c FOR SELECT level n FROM dual CONNECT BY level<=300; DBMS_SQL.RETURN_RESULT(c); OPEN c FOR SELECT 'two' s FROM dual; DBMS_SQL.RETURN_RESULT(c); END;",List.of());
        first=cursor(reply,0);String open=text(first,"resultId","");
        require(reply.getAsJsonArray("cursorResults").size()==2&&first.get("implicit").getAsBoolean()&&cursor(reply,1).getAsJsonArray("rows").toString().equals("[[\"two\"]]"),"implicit results: "+reply);
        more=tab.dispatch("sql.fetchNext",object("resultId",open,"pageSize",50));require(more.has("rows")&&more.getAsJsonArray("rows").size()==50,"implicit result pages: "+more);
        call(tab,"BEGIN NULL; END;",List.of(),"previousResultIds",List.of(open));
        require(text(tab.dispatch("sql.fetchNext",object("resultId",open)),"type","").equals("sql.pageError"),"the next run closes the cursors it replaces");

        // The call itself succeeded, so its work stays pending and the other cursor stays readable.
        reply=call(tab,"BEGIN INSERT INTO "+table+" VALUES (9); IF 1=0 THEN OPEN :a FOR SELECT 1 FROM dual; END IF; OPEN :b FOR SELECT 1/0 x FROM dual; END;",List.of(a,b));
        require(cursor(reply,0).has("error")&&cursor(reply,1).has("error")&&tab.pending,"unopened and failing cursors are reported beside the successful call: "+reply);
        System.out.println("Unopened: "+text(cursor(reply,0),"error","")+" / failing: "+text(cursor(reply,1),"error",""));
        reply=call(tab,"BEGIN OPEN :a FOR SELECT n FROM "+table+" WHERE n=9; END;",List.of(a));require(cursor(reply,0).getAsJsonArray("rows").toString().equals("[[\"9\"]]"),"cursor sees the session's own changes");
        tab.dispatch("transaction.rollback",object());
        reply=call(tab,"DECLARE TYPE strong IS REF CURSOR RETURN dual%ROWTYPE; PROCEDURE p(r OUT strong) IS BEGIN OPEN r FOR SELECT * FROM dual; END; BEGIN p(:a); END;",List.of(a));
        require(cursor(reply,0).getAsJsonArray("rows").toString().equals("[[\"X\"]]"),"strongly typed cursor parameter: "+reply);

        tab.dispatch("transaction.autoCommit",object("enabled",true));
        reply=call(tab,"BEGIN INSERT INTO "+table+" VALUES (10); OPEN :a FOR SELECT n FROM "+table+" WHERE n=10 FOR UPDATE; END;",List.of(a));
        require(cursor(reply,0).has("rows")&&cursor(reply,0).getAsJsonArray("rows").size()==1&&!tab.pending&&!reply.get("transactionPending").getAsBoolean(),"rows are read before the automatic Commit: "+reply);
        tab.dispatch("transaction.autoCommit",object("enabled",false));
        try{call(tab,"BEGIN NULL; IF :a IS NULL THEN NULL; END IF; END;",List.of(object("name","a","type","REFCURSOR","direction","IN OUT")));throw new AssertionError("IN OUT cursor accepted");}
        catch(SQLException expected){require(expected.getMessage().contains("only be OUT"),"clear refusal of cursor inputs");}
        System.out.println("Passed live REF CURSOR and implicit results: paging, several results, replacement, unreadable cursors and automatic Commit.");
    }
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
}
