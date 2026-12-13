package fbsdb;

import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class AnalysisLiveChecks {
    static void run(Connection setup,String user,String password)throws Exception {
        String table="FBSA_"+UUID.randomUUID().toString().replace("-","").substring(0,12);boolean previous=setup.getAutoCommit();setup.setAutoCommit(false);var tab=new SqlTab();tab.connection=setup;
        try(var ddl=setup.createStatement();var observer=DriverManager.getConnection(setup.getMetaData().getURL(),user,password)) {
            ddl.executeUpdate("CREATE TABLE "+table+" (n NUMBER)");
            try {
                var evaluated=tab.dispatch("sql.evaluate",object("sql","SELECT level AS n FROM dual CONNECT BY level<=3","rowLimit",2));require(evaluated.getAsJsonArray("rows").size()==2&&evaluated.get("truncated").getAsBoolean(),"evaluation limit and truncation");
                require(tab.dispatch("sql.evaluate",object("sql","DELETE FROM "+table)).has("error"),"evaluation refuses DML");
                tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" VALUES (1)"));
                var query=tab.dispatch("sql.execute",object("sql","SELECT /*+ gather_plan_statistics */ n FROM "+table));
                var sqlId=text(query,"sqlId","");
                var request=object("sqlId",sqlId);
                var runtime=tab.dispatch("sql.runtimePlan",request);
                Contract.reply(runtime);
                try(var grants=ddl.executeQuery("SELECT COUNT(*) FROM user_tab_privs_recd WHERE owner='SYS' AND table_name='V_$SQL_PLAN_STATISTICS_ALL'")) {
                    if(grants.next()&&grants.getInt(1)>0) {
                        require(!sqlId.isEmpty()&&runtime.has("lines")&&runtime.get("lines").toString().contains(table)
                            &&runtime.get("lines").toString().contains("Plan hash value"),"executed cursor plan "+runtime);
                        System.out.println("Passed executed cursor plan with SQL ID and child number.");
                    }else if(sqlId.isEmpty())require(runtime.has("error"),"missing plan privileges");
                }
                var peer=new SqlTab();peer.connection=observer;
                require(peer.dispatch("sql.runtimePlan",request).has("error"),"peer cannot read this tab's plan");
                require(tab.pending&&count(observer,table)==0&&query.getAsJsonArray("rows").size()==1,"cursor plan preserves DML and result");
                var plan=tab.dispatch("sql.explain",object("sql","SELECT * FROM "+table));Contract.reply(plan);require(!plan.getAsJsonArray("rows").isEmpty()&&tab.pending,"estimated explain preserves pending transaction");require(count(observer,table)==0,"explain never commits existing work");tab.dispatch("transaction.rollback",object());
                plan=tab.dispatch("sql.explain",object("sql","SELECT 1 FROM dual"));require(!tab.pending,"standalone explain leaves no pending transaction");
                tab.dispatch("analysis.begin",object());try{tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" VALUES (2)"));throw new AssertionError("Read only DML must fail");}catch(SQLException expected){require(expected.getMessage().contains("Read-only analysis"),"host read only guard rejects writes before JDBC");}
                try{ddl.executeUpdate("INSERT INTO "+table+" VALUES (2)");throw new AssertionError("Oracle read only DML must fail");}catch(SQLException expected){require(expected.getErrorCode()==1456,"Oracle read only transaction also enforces writes");}
                try{tab.dispatch("sql.explain",object("sql","SELECT 1 FROM dual"));throw new AssertionError("Read only explain must fail");}catch(SQLException expected){}
                tab.dispatch("analysis.end",object());require(!tab.pending,"ending analysis rolls back its transaction");
                tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" VALUES (3)"));try{tab.dispatch("transaction.autoCommit",object("enabled",true));throw new AssertionError("Auto commit cannot consume pending work");}catch(SQLException expected){}tab.dispatch("transaction.rollback",object());
                tab.dispatch("transaction.autoCommit",object("enabled",true));var inserted=tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" VALUES (4)"));require(!inserted.get("transactionPending").getAsBoolean()&&count(observer,table)==1,"auto commit persists successful DML");tab.dispatch("transaction.autoCommit",object("enabled",false));
                var rowids=tab.dispatch("sql.evaluate",object("sql","SELECT * FROM "+table,"withRowIds",true,"rowLimit",100));require(text(rowids.getAsJsonArray("columns").get(0).getAsJsonObject(),"name","").equals("FBSDB_ROWID"),"evaluation ROWID wrapper");
                System.out.println("Passed live bounded evaluation/ROWID reread, explain transaction isolation, read-only analysis and guarded auto commit.");
            } finally {setup.rollback();ddl.executeUpdate("DROP TABLE "+table+" PURGE");setup.setAutoCommit(previous);}
        }
    }
    private static int count(Connection observer,String table)throws SQLException {try(var statement=observer.createStatement();var rows=statement.executeQuery("SELECT count(*) FROM "+table)){rows.next();return rows.getInt(1);}}
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
}
