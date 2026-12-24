package fbsdb;

import com.google.gson.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import static fbsdb.Contract.*;

/** Database tools, file import, plan details and long statements against the isolated test schema. */
final class DatabaseToolsLiveChecks {
    private static SqlTab open(String address,String user,String password)throws Exception {
        var store=new ConnectionStore();var profile=object("id","fixture","name","fixture","descriptor","//"+address,"nls",object());var auth=object("user",user,"password",password);
        var tab=new SqlTab();tab.connection=store.connect(profile,auth);tab.debugger.configure(store,profile,auth);return tab;
    }
    private static JsonObject db(SqlTab tab,String command,JsonObject data) {
        var reply=tab.database.dispatch(command,data,progress->Contract.reply(progress));Contract.reply(reply);
        require(!reply.has("error")||reply.get("error").isJsonNull(),command+": "+reply.get("error"));return reply;
    }
    private static void sql(SqlTab tab,String... statements)throws SQLException{try(var statement=tab.connection.createStatement()){for(String text:statements)try{statement.execute(text);}catch(SQLException e){if(e.getErrorCode()!=24344)throw e;}}}
    private static int count(SqlTab tab,String table)throws SQLException{try(var statement=tab.connection.createStatement();var rows=statement.executeQuery("SELECT COUNT(*) FROM "+table)){rows.next();return rows.getInt(1);}}
    private static JsonObject named(JsonArray items,String name){for(var value:items)if(name.equals(text(value.getAsJsonObject(),"name","")))return value.getAsJsonObject();throw new AssertionError(name+" is missing in "+items);}

    static void run(String address,String user,String password)throws Exception {
        boolean monitor="true".equals(System.getenv("FBSDB_TEST_MONITOR"));
        var tab=open(address,user,password);
        try {
            longStatements(tab);details(tab,user);structure(tab,user,monitor);objects(tab,user);load(tab,user);
            if(monitor)sessions(tab,address,user,password);
            else {
                var refused=tab.database.dispatch("db.topSql",object(),ignored->{});Contract.reply(refused);
                require(text(refused,"error","").contains("SELECT_CATALOG_ROLE"),"missing privilege is explained: "+refused);
            }
            tab.connection.rollback();tab.pending=false;
        }finally{tab.close();}
    }

    private static void longStatements(SqlTab tab)throws Exception {
        // Without the longer limit the driver gives the connection up, which is what this guards against.
        try(var plain=tab.debugger.openAnother();var call=plain.createStatement()) {
            plain.setNetworkTimeout(Runnable::run,1000);
            try{call.execute("DECLARE t TIMESTAMP := SYSTIMESTAMP + INTERVAL '3' SECOND; BEGIN WHILE SYSTIMESTAMP < t LOOP NULL; END LOOP; END;");throw new AssertionError("The driver no longer drops silent connections.");}
            catch(SQLException expected){require(plain.isClosed()||expected instanceof SQLRecoverableException,"silent connection: "+expected);}
        }catch(SQLException ignored){/* Closing the dropped connection may fail. */}
        tab.connection.setNetworkTimeout(Runnable::run,1500);
        long start=System.nanoTime();
        // A silent statement longer than the socket limit; the lock wait needs no extra privilege.
        sql(tab,"CREATE TABLE fbsj_wait (n NUMBER)");
        var reply=tab.dispatch("sql.execute",object("sql","DECLARE t TIMESTAMP := SYSTIMESTAMP + INTERVAL '3' SECOND; BEGIN WHILE SYSTIMESTAMP < t LOOP NULL; END LOOP; END;","timeoutSeconds",60));
        require((System.nanoTime()-start)/1_000_000>2500&&!text(reply,"type","").contains("error"),"long statement ran "+reply);
        require(tab.connection.getNetworkTimeout()==1500,"the socket limit is restored");
        require(count(tab,"fbsj_wait")==0,"the connection survives a statement longer than the socket limit");
        tab.connection.setNetworkTimeout(Runnable::run,120000);sql(tab,"DROP TABLE fbsj_wait PURGE");
        System.out.println("Passed statements that run longer than the socket limit.");
    }

    private static void details(SqlTab tab,String user)throws Exception {
        sql(tab,"CREATE TABLE fbsj_detail (id NUMBER PRIMARY KEY, state VARCHAR2(10) DEFAULT 'new' NOT NULL)",
            "CREATE OR REPLACE PROCEDURE fbsj_broken(p_id IN NUMBER, p_note IN VARCHAR2 DEFAULT 'x') AS BEGIN missing_call(p_id); END;",
            "CREATE OR REPLACE PROCEDURE fbsj_routine(p_id IN NUMBER, p_note IN VARCHAR2 DEFAULT 'x') AS BEGIN NULL; END;",
            "CREATE OR REPLACE PACKAGE fbsj_pack AS PROCEDURE one(p_n IN NUMBER); FUNCTION two(p_n IN NUMBER) RETURN VARCHAR2; END;");
        var metadata=new OracleMetadata(tab,new OracleMetadata.Operation());
        String broken=metadata.dispatch("schema.objectDetails",object("owner",user,"name","FBSJ_BROKEN","objectType","PROCEDURE")).getAsJsonObject("item").get("details").toString();
        require(broken.contains("Compilation error · PROCEDURE")&&broken.contains("MISSING_CALL"),"compilation errors: "+broken);
        require(broken.contains("INVALID"),"status: "+broken);
        // Oracle records no arguments for a routine that never compiled.
        String routine=metadata.dispatch("schema.objectDetails",object("owner",user,"name","FBSJ_ROUTINE","objectType","PROCEDURE")).getAsJsonObject("item").get("details").toString();
        require(routine.contains("position 2")&&routine.contains("has default")&&!routine.contains("Compilation error"),"parameters: "+routine);
        String pack=metadata.dispatch("schema.objectDetails",object("owner",user,"name","FBSJ_PACK","objectType","PACKAGE")).getAsJsonObject("item").get("details").toString();
        require(pack.contains("PROCEDURE ONE")&&pack.contains("FUNCTION TWO")&&pack.contains("RETURN VARCHAR2"),"package members: "+pack);
        var columns=metadata.dispatch("schema.tableDetails",object("owner",user,"name","FBSJ_DETAIL","objectType","TABLE")).getAsJsonObject("item").getAsJsonArray("columns");
        require("'new'".equals(text(named(columns,"STATE"),"defaultValue","")),"column default: "+columns);
        var plan=tab.dispatch("sql.explain",object("sql","SELECT * FROM fbsj_detail WHERE id=5 AND state='new'"));Contract.reply(plan);
        require(plan.get("columns").toString().contains("ACCESS_PREDICATES")&&plan.getAsJsonArray("text").toString().contains("Plan hash value"),"plan details: "+plan);
        require(!tab.pending,"explain leaves no transaction");
        System.out.println("Passed compilation errors, members, parameters, defaults and plan predicates.");
    }

    private static void structure(SqlTab tab,String user,boolean monitor)throws Exception {
        sql(tab,"CREATE TABLE fbsj_child (id NUMBER GENERATED ALWAYS AS IDENTITY, parent_id NUMBER, name VARCHAR2(30 CHAR), twice NUMBER GENERATED ALWAYS AS (parent_id*2) VIRTUAL, CONSTRAINT fbsj_child_pk PRIMARY KEY(id), CONSTRAINT fbsj_child_fk FOREIGN KEY(parent_id) REFERENCES fbsj_detail(id) ON DELETE CASCADE, CONSTRAINT fbsj_child_ck CHECK (name <> 'x'))",
            "CREATE INDEX fbsj_child_ix ON fbsj_child(UPPER(name), parent_id DESC)","CREATE SEQUENCE fbsj_seq CACHE 5","COMMENT ON COLUMN fbsj_child.name IS 'Shown name'");
        if(monitor)sql(tab,"CREATE VIEW fbsj_view (one, two) AS SELECT id, name FROM fbsj_child");
        var snapshot=db(tab,"db.snapshot",object("owner",user));var child=named(snapshot.getAsJsonArray("tables"),"FBSJ_CHILD");
        var id=named(child.getAsJsonArray("columns"),"ID");require("ALWAYS".equals(text(id,"identity",""))&&id.get("default").isJsonNull(),"identity column: "+id);
        require(named(child.getAsJsonArray("columns"),"TWICE").get("virtual").getAsBoolean()&&text(named(child.getAsJsonArray("columns"),"TWICE"),"default","").contains("PARENT_ID"),"virtual column");
        require("VARCHAR2(30 CHAR)".equals(text(named(child.getAsJsonArray("columns"),"NAME"),"type",""))&&"Shown name".equals(text(named(child.getAsJsonArray("columns"),"NAME"),"comment","")),"column type and comment");
        var key=named(child.getAsJsonArray("constraints"),"FBSJ_CHILD_FK");require("FBSJ_DETAIL".equals(text(key,"refTable",""))&&key.get("refColumns").toString().equals("[\"ID\"]")&&"CASCADE".equals(text(key,"deleteRule","")),"foreign key: "+key);
        require(named(child.getAsJsonArray("indexes"),"FBSJ_CHILD_IX").get("columns").toString().contains("UPPER")&&child.getAsJsonArray("indexes").size()==1,"indexes: "+child.get("indexes"));
        require(named(snapshot.getAsJsonArray("sequences"),"FBSJ_SEQ").get("cache").getAsInt()==5,"sequence");
        require(snapshot.getAsJsonArray("sources").size()>=4,"sources");
        if(monitor)require(named(snapshot.getAsJsonArray("views"),"FBSJ_VIEW").get("columns").toString().equals("[\"ONE\",\"TWO\"]"),"view columns");
        var folder=Files.createTempDirectory("fbsdb-ddl");
        try {
            tab.database.folder=()->folder;
            var export=db(tab,"db.exportDdl",object("owner",user,"types",List.of("TABLE","PACKAGE","PROCEDURE","SEQUENCE","INDEX")));
            var root=Path.of(text(export,"folder",""));String ddl=Files.readString(root.resolve("tables/FBSJ_CHILD.sql"));
            require(ddl.contains("CREATE TABLE")&&!ddl.contains("TABLESPACE")&&ddl.endsWith(";\n"),"table DDL: "+ddl);
            require(Files.readString(root.resolve("packages/FBSJ_CALLS.pkb")).toUpperCase(Locale.ROOT).startsWith("CREATE OR REPLACE PACKAGE BODY"),"package body file");
            require(Files.exists(root.resolve("sequences/FBSJ_SEQ.sql"))&&Files.exists(root.resolve("indexes/FBSJ_CHILD_IX.sql"))&&export.getAsJsonArray("failed").isEmpty(),"files: "+export);
        }finally{try(var files=Files.walk(folder)){for(var file:files.sorted(Comparator.reverseOrder()).toList())Files.delete(file);}}
        System.out.println("Passed schema snapshot and DDL files.");
    }

    private static void objects(SqlTab tab,String user)throws Exception {
        // The tab's own transaction must be neither seen nor ended by the tools.
        tab.dispatch("sql.execute",object("sql","INSERT INTO fbsj_detail(id) VALUES (900)"));
        sqlOther(tab,"CREATE OR REPLACE PROCEDURE fbsj_later AS BEGIN fbsj_first; END;","CREATE OR REPLACE PROCEDURE fbsj_first AS BEGIN NULL; END;");
        var invalid=db(tab,"db.invalid",object("owner",user)).getAsJsonArray("objects");
        require(!named(invalid,"FBSJ_BROKEN").getAsJsonArray("errors").isEmpty(),"invalid objects with errors: "+invalid);named(invalid,"FBSJ_LATER");
        var compiled=db(tab,"db.recompile",object("objects",List.of(object("owner",user,"name","FBSJ_LATER","type","PROCEDURE"),object("owner",user,"name","FBSJ_BROKEN","type","PROCEDURE"))));
        require(compiled.get("compiled").getAsInt()==1&&compiled.getAsJsonArray("failed").size()==1,"recompile: "+compiled);
        var found=db(tab,"db.search",object("text","missing_CALL","owner",user,"kinds",List.of("source","views","names","columns"))).getAsJsonArray("matches");
        require(found.size()==1&&"FBSJ_BROKEN".equals(text(found.get(0).getAsJsonObject(),"name","")),"search: "+found);
        require(db(tab,"db.search",object("text","missing_CALL","owner",user,"caseSensitive",true,"kinds",List.of("source"))).getAsJsonArray("matches").isEmpty(),"case-sensitive search");
        require(db(tab,"db.search",object("text","parent","wholeWord",true,"owner",user,"kinds",List.of("columns"))).getAsJsonArray("matches").isEmpty(),"whole-word search");
        var sources=db(tab,"db.sources",object("objects",List.of(object("owner",user,"name","FBSJ_CALLS","type","PACKAGE BODY"),object("owner",user,"name","NONE","type","VIEW")))).getAsJsonArray("sources");
        require(text(sources.get(0).getAsJsonObject(),"text","").toLowerCase(Locale.ROOT).startsWith("package body")&&!sources.get(1).getAsJsonObject().get("error").isJsonNull(),"sources: "+sources);
        db(tab,"db.jobs",object("owner",user));db(tab,"db.jobRuns",object("owner",user,"name","NONE"));
        var storage=db(tab,"db.storage",object("owner",user));require(storage.getAsJsonArray("tables").size()>0,"storage: "+storage);
        require(tab.pending&&count(tab,"fbsj_detail WHERE id=900")==1,"the tools leave the open transaction alone");
        tab.dispatch("transaction.rollback",object());require(count(tab,"fbsj_detail WHERE id=900")==0,"rollback still works");
        System.out.println("Passed invalid objects, recompile, search, sources, jobs and storage.");
    }
    private static void sqlOther(SqlTab tab,String... statements)throws SQLException{try(var other=tab.debugger.openAnother();var statement=other.createStatement()){for(String text:statements)statement.execute(text);}}

    private static JsonObject load(SqlTab tab,Path file,String name,String content,Charset charset,JsonObject options,JsonObject request)throws Exception {
        if(content!=null)Files.writeString(file.resolve(name),content,charset);
        tab.tableImport.picker=()->file.resolve(name);
        var preview=tab.tableImport.prepare("import.open",object());Contract.reply(preview);require(!preview.has("error"),"preview: "+preview);
        if(options.size()>0){preview=tab.tableImport.prepare("import.preview",object("options",options));Contract.reply(preview);}
        request.add("options",options.deepCopy());
        var done=tab.dispatch("import.run",request,progress->Contract.reply(progress));Contract.reply(done);done.add("preview",preview);return done;
    }
    private static JsonObject column(int source,String name,String format,boolean comma){return object("source",source,"name",name,"format",format,"decimalComma",comma,"trim",true);}
    private static void load(SqlTab tab,String user)throws Exception {
        sql(tab,"CREATE TABLE fbsj_load (id NUMBER PRIMARY KEY, name VARCHAR2(20 CHAR), price NUMBER(10,2), born DATE, note CLOB)");
        var folder=Files.createTempDirectory("fbsdb-import");
        try {
            var columns=List.of(column(0,"ID",null,false),column(1,"NAME",null,false),column(2,"PRICE",null,true),column(3,"BORN","DD.MM.YYYY",false),column(4,"NOTE",null,false));
            var text=new StringBuilder("No;Ad;Fiyat;Doğum;Not\n");for(int i=1;i<=1200;i++)text.append(i).append(";Çağrı ").append(i).append(";1.234,50;31.12.1999;\"satır\nsonu; \"\"iç\"\"\"\n");
            var done=load(tab,folder,"a.csv",text.toString(),Charset.forName("windows-1254"),object(),object("owner",user,"table","FBSJ_LOAD","onError","stop","columns",columns));
            var preview=done.getAsJsonObject("preview");require(";".equals(text(preview,"delimiter",""))&&text(preview,"encoding","").contains("1254"),"detected file format: "+preview.get("delimiter")+preview.get("encoding"));
            var guessed=preview.getAsJsonArray("columns");require("DATE".equals(text(guessed.get(3).getAsJsonObject(),"type",""))&&"DD.MM.YYYY".equals(text(guessed.get(3).getAsJsonObject(),"format","")),"guessed date: "+guessed);
            require(done.get("inserted").getAsLong()==1200&&done.get("transactionPending").getAsBoolean(),"import: "+done);
            require(count(tab,"fbsj_load WHERE name LIKE 'Çağrı%' AND price=1234.5 AND born=DATE '1999-12-31' AND TO_CHAR(note)='satır'||CHR(10)||'sonu; \"iç\"'")==1200,"imported values");
            tab.dispatch("transaction.rollback",object());require(count(tab,"fbsj_load")==0,"an import is never committed");
            sql(tab,"INSERT INTO fbsj_load(id) VALUES (3)");
            String bad="id,name\n1,one\n2,two\n3,duplicate\nx,letters\n5,five\n";var two=List.of(column(0,"ID",null,false),column(1,"NAME",null,false));
            done=load(tab,folder,"b.csv",bad,StandardCharsets.UTF_8,object(),object("owner",user,"table","FBSJ_LOAD","onError","stop","columns",two));
            require(done.get("inserted").getAsLong()==0&&text(done,"error","").contains("line 4")&&count(tab,"fbsj_load")==1&&tab.pending,"stop keeps the earlier transaction only: "+done);
            done=load(tab,folder,"b.csv",bad,StandardCharsets.UTF_8,object(),object("owner",user,"table","FBSJ_LOAD","onError","skip","maxErrors",5,"columns",two));
            require(done.get("inserted").getAsLong()==3&&done.get("failed").getAsInt()==2&&count(tab,"fbsj_load")==4,"skip bad rows: "+done);
            tab.dispatch("transaction.rollback",object());
            done=load(tab,folder,"b.csv",bad,StandardCharsets.UTF_8,object(),object("owner",user,"table","FBSJ_LOAD","onError","skip","maxErrors",1,"columns",List.of(column(0,"ID",null,false),column(1,"ID",null,false))));
        }catch(SQLException e){require(e.getMessage().contains("chosen twice"),"duplicate target: "+e.getMessage());}
        try {
            var sheet=folder.resolve("c.xlsx");
            var headers=JsonParser.parseString("[{\"name\":\"ID\",\"type\":\"NUMBER\"},{\"name\":\"NAME\",\"type\":\"VARCHAR2\"},{\"name\":\"BORN\",\"type\":\"DATE\"}]").getAsJsonArray();
            try(var output=Files.newOutputStream(sheet)){ResultXlsx.write(output,headers,JsonParser.parseString("[[\"1\",\"İlk <&>\",\"2024-02-29 13:45:10\"],[\"2\",null,\"1999-12-31\"]]").getAsJsonArray(),new ResultExport(),tab,false);}
            var done=load(tab,folder,"c.xlsx",null,null,object("sheet","Results","header",true),object("owner",user,"table","FBSJ_LOAD","onError","stop","columns",List.of(column(0,"ID",null,false),column(1,"NAME",null,false),column(2,"BORN","YYYY-MM-DD HH24:MI:SS",false))));
            require(done.get("inserted").getAsLong()==2&&count(tab,"fbsj_load WHERE name='İlk <&>' AND born=TO_DATE('2024-02-29 13:45:10','YYYY-MM-DD HH24:MI:SS')")==1,"workbook import: "+done);
            tab.dispatch("transaction.rollback",object());require(!tab.pending,"rolled back");
            Files.writeString(sheet,"changed");
            try{tab.dispatch("import.run",object("owner",user,"table","FBSJ_LOAD","options",object(),"columns",List.of(column(0,"ID",null,false))));throw new AssertionError("A changed file must be refused.");}catch(SQLException expected){require(expected.getMessage().contains("changed"),"changed file");}
        }finally{try(var files=Files.walk(folder)){for(var file:files.sorted(Comparator.reverseOrder()).toList())Files.delete(file);}}
        System.out.println("Passed CSV and XLSX import.");
    }

    private static JsonObject session(JsonArray items,String sid){for(var value:items)if(sid.equals(text(value.getAsJsonObject(),"sid","")))return value.getAsJsonObject();throw new AssertionError("Session "+sid+" is missing.");}
    private static String sid(SqlTab tab)throws SQLException{try(var statement=tab.connection.createStatement();var rows=statement.executeQuery("SELECT SYS_CONTEXT('USERENV','SID') FROM dual")){rows.next();return rows.getString(1);}}
    private static void sessions(SqlTab tab,String address,String user,String password)throws Exception {
        sql(tab,"INSERT INTO fbsj_detail(id) VALUES (1)");tab.connection.commit();
        var victim=open(address,user,password);var pool=Executors.newSingleThreadExecutor();
        try {
            tab.connection.setAutoCommit(false);sql(tab,"UPDATE fbsj_detail SET state='a' WHERE id=1");
            String holder=sid(tab),waiter=sid(victim);
            Future<String> blocked=pool.submit(()->{try{return victim.dispatch("sql.execute",object("sql","UPDATE fbsj_detail SET state='b' WHERE id=1","timeoutSeconds",40)).toString();}catch(SQLException e){return e.getMessage();}});
            JsonObject waiting=null,reply=null;
            for(int i=0;i<40;i++){reply=db(tab,"db.sessions",object());waiting=session(reply.getAsJsonArray("sessions"),waiter);if(holder.equals(text(waiting,"blocking_session","")))break;Thread.sleep(250);}
            require(holder.equals(text(waiting,"blocking_session",""))&&text(waiting,"sql_text","").contains("fbsj_detail")&&text(waiting,"wait_object","").endsWith("FBSJ_DETAIL"),"blocked session: "+waiting);
            require(reply.get("locks").toString().contains("FBSJ_DETAIL")&&reply.getAsJsonArray("own").toString().contains('"'+holder+'"'),"locks and own sessions: "+reply.get("locks")+reply.get("own"));
            db(tab,"db.endSession",object("sid",waiter,"serial",waiting.get("serial"),"instance",waiting.get("inst_id"),"mode","statement"));
            var cancelled=blocked.get(20,TimeUnit.SECONDS);
            require(cancelled.contains("1013")||cancelled.contains("cancel"),"the statement was cancelled: "+cancelled);
            require(count(victim,"fbsj_detail")==1,"the session survives a cancelled statement");
            waiting=session(db(tab,"db.sessions",object()).getAsJsonArray("sessions"),waiter);
            db(tab,"db.endSession",object("sid",waiter,"serial",waiting.get("serial"),"instance",waiting.get("inst_id"),"mode","session"));
            try{count(victim,"fbsj_detail");throw new AssertionError("The ended session must be gone.");}catch(SQLException expected){}
            victim.discardConnection();
            var top=db(tab,"db.topSql",object("order","elapsed","schema",user)).getAsJsonArray("statements");require(!top.isEmpty(),"top SQL");
            var details=db(tab,"db.sqlDetails",object("sqlId",top.get(0).getAsJsonObject().get("sql_id")));require(!text(details,"sql","").isEmpty()&&details.getAsJsonArray("plan").toString().contains("Plan hash value"),"SQL details: "+details);
            var storage=db(tab,"db.storage",object("owner",user));require(!storage.getAsJsonArray("tablespaces").isEmpty()&&!storage.getAsJsonArray("segments").isEmpty(),"tablespaces");
            sql(tab,"BEGIN DBMS_SCHEDULER.CREATE_JOB(job_name=>'FBSJ_JOB',job_type=>'PLSQL_BLOCK',job_action=>'BEGIN NULL; END;'); DBMS_SCHEDULER.RUN_JOB('FBSJ_JOB'); END;");
            require(db(tab,"db.jobs",object("owner",user)).get("jobs").toString().contains("FBSJ_JOB"),"job list");
            JsonArray runs=new JsonArray();for(int i=0;i<20&&runs.isEmpty();i++){runs=db(tab,"db.jobRuns",object("owner",user,"name","FBSJ_JOB")).getAsJsonArray("runs");if(runs.isEmpty())Thread.sleep(250);}
            require(runs.toString().contains("SUCCEEDED"),"job history: "+runs);
        }finally{pool.shutdownNow();if(victim.connection!=null)try{victim.close();}catch(SQLException ignored){}}
        System.out.println("Passed blocking sessions, statement cancellation, ending a session, top SQL, plans, storage and jobs.");
    }
    private static void require(boolean condition,String message){if(!condition)throw new AssertionError(message);}
}
