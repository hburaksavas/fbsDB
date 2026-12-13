package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class GridLiveChecks {
    static void run(Connection setup,String user,String password)throws Exception {
        String table="FBSG_"+UUID.randomUUID().toString().replace("-","").substring(0,12).toUpperCase(Locale.ROOT),target="\""+table+"\"";boolean previous=setup.getAutoCommit();setup.setAutoCommit(false);var tab=new SqlTab();tab.connection=setup;
        try(var ddl=setup.createStatement();var observer=DriverManager.getConnection(setup.getMetaData().getURL(),user,password)) {
            ddl.executeUpdate("CREATE TABLE "+table+" (n NUMBER PRIMARY KEY,v VARCHAR2(30),calc NUMBER GENERATED ALWAYS AS (n+1) VIRTUAL)");
            try {
                tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" (n,v) VALUES (1,'earlier')"));
                var projected=tab.dispatch("sql.execute",object("sql","SELECT n AS renamed,v,n+1 AS n FROM "+table));var sourceColumns=projected.getAsJsonArray("columns");require(text(sourceColumns.get(0).getAsJsonObject(),"sourceColumn","").equals("N")&&!sourceColumns.get(2).getAsJsonObject().has("sourceColumn"),"projection aliases preserve base identity while expressions remain unknown");
                projected=tab.dispatch("sql.execute",object("sql","SELECT calc FROM "+table));require(projected.getAsJsonArray("columns").get(0).getAsJsonObject().get("virtual").getAsBoolean(),"virtual columns cannot be edited");
                for(String sql:List.of("WITH q AS (SELECT n AS id,v FROM "+table+") SELECT id,v FROM q",
                    "SELECT q.id,q.v FROM (SELECT n AS id,v FROM "+table+") q",
                    "SELECT a.n AS id,b.v FROM "+table+" a LEFT JOIN "+table+" b ON a.n=b.n")){
                    var cols=tab.dispatch("sql.execute",object("sql",sql)).getAsJsonArray("columns");
                    require(text(cols.get(0).getAsJsonObject(),"sourceColumn","").equals("N")&&text(cols.get(1).getAsJsonObject(),"sourceColumn","").equals("V"),"qualified result sources "+cols);
                }
                for(String sql:List.of("SELECT n FROM "+table+" UNION ALL SELECT 41 FROM dual",
                    "SELECT q.id FROM (SELECT n+1 AS id FROM "+table+") q")){
                    var col=tab.dispatch("sql.execute",object("sql",sql)).getAsJsonArray("columns").get(0).getAsJsonObject();
                    require(!col.has("sourceTable"),"computed and union sources remain unknown");
                }
                projected=tab.dispatch("sql.execute",object("sql","SELECT q'[fake' FROM other_table]' AS literal,n FROM "+table));require(!projected.getAsJsonArray("columns").get(0).getAsJsonObject().has("sourceColumn")&&text(projected.getAsJsonArray("columns").get(1).getAsJsonObject(),"sourceColumn","").equals("N"),"q quoted text cannot redirect source inference");
                var identity=new OracleMetadata(tab,new OracleMetadata.Operation()).editIdentity(object("schema",user,"table",table));Contract.reply(identity);require(identity.getAsJsonArray("columns").size()==1&&identity.getAsJsonObject("privileges").get("update").getAsBoolean(),"primary key identity and owner privileges");
                var insert=object("sql","INSERT INTO "+target+" (\"N\",\"V\") VALUES (:N,:V)","binds",List.of(object("name","N","type","NUMBER","value","2"),object("name","V","type","VARCHAR2","value","batch")),"expectRows",1,"readColumns",List.of("\"N\"","\"V\""));
                var bad=object("sql","INSERT INTO "+target+" (\"N\") VALUES (1)","expectRows",1);
                var result=tab.dispatch("sql.applyDml",object("statements",List.of(insert,bad)));Contract.reply(result);require(text(result.getAsJsonArray("outcomes").get(0).getAsJsonObject(),"status","").equals("rolledBack"),"earlier batch item rolled back on failure: "+result);require(count(setup,table)==1&&count(observer,table)==0&&tab.pending,"failed batch preserves earlier uncommitted work");
                result=tab.dispatch("sql.applyDml",object("statements",List.of(insert)));require(text(result.getAsJsonArray("outcomes").get(0).getAsJsonObject(),"status","").equals("applied"),"successful batch applied");var outcome=result.getAsJsonArray("outcomes").get(0).getAsJsonObject();require(outcome.has("readback")&&outcome.getAsJsonArray("readback").get(1).getAsString().equals("batch"),"changed row readback through ROWID");require(count(observer,table)==0,"grid Apply never commits");
                var mismatch=object("sql","UPDATE "+target+" SET \"V\"=:V WHERE \"N\">0","binds",List.of(object("name","V","type","VARCHAR2","value","mismatch")),"expectRows",1);
                result=tab.dispatch("sql.applyDml",object("statements",List.of(mismatch)));require(text(result.getAsJsonArray("outcomes").get(0).getAsJsonObject(),"status","").equals("mismatch"),"unexpected row count rejects batch");
                tab.dispatch("transaction.rollback",object());require(count(setup,table)==0,"rollback clears all pending work");
                result=tab.dispatch("sql.applyDml",object("statements",List.of(insert,insert)));require(!tab.pending&&count(setup,table)==0,"failed fresh batch closes empty transaction");
                tab.dispatch("transaction.autoCommit",object("enabled",true));require(tab.dispatch("sql.applyDml",object("statements",List.of(insert))).has("error"),"grid Apply refuses auto commit");tab.dispatch("transaction.autoCommit",object("enabled",false));
                System.out.println("Passed live atomic grid Apply/readback, failure and row-count rollback, preservation of earlier work, no Commit and auto-commit refusal.");
            } finally {setup.rollback();ddl.executeUpdate("DROP TABLE "+table+" PURGE");setup.setAutoCommit(previous);}
        }
    }
    private static int count(Connection db,String table)throws SQLException {try(var s=db.createStatement();var r=s.executeQuery("SELECT COUNT(*) FROM "+table)){r.next();return r.getInt(1);}}
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
}
