package fbsdb;

import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class PlsqlLiveChecks {
    static void run(Connection setup)throws Exception {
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
                System.out.println("Passed live PL/SQL blocks, DBMS_OUTPUT, NUMBER/NVARCHAR2/DATE OUT and repeated-name IN OUT binds, pending work and explicit/automatic Commit state.");
            } finally {setup.rollback();ddl.executeUpdate("DROP TABLE "+table+" PURGE");setup.setAutoCommit(previous);}
        }
    }
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
}
