package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static fbsdb.Contract.*;

final class ExportLiveChecks {
    static void run(Connection setup,String user,String password)throws Exception {
        String table="FBSE_"+UUID.randomUUID().toString().replace("-","").substring(0,12);boolean previous=setup.getAutoCommit();setup.setAutoCommit(false);var tab=new SqlTab();tab.connection=setup;
        Path folder=Files.createTempDirectory("fbsdb-live-export-");String content="İstanbul 😀,\"quoted\"\n".repeat(10000);byte[] bytes=new byte[400003];new Random(7).nextBytes(bytes);var results=new ArrayList<String>();
        try(var ddl=setup.createStatement();var observer=DriverManager.getConnection(setup.getMetaData().getURL(),user,password)) {
            ddl.executeUpdate("CREATE TABLE "+table+" (n NUMBER,c CLOB,b BLOB)");
            try {
                try(var insert=setup.prepareStatement("INSERT INTO "+table+" VALUES (?,?,?)")){for(int i=1;i<=2;i++){var clob=setup.createClob();try{clob.setString(1,content+i);insert.setInt(1,i);insert.setClob(2,clob);insert.setBinaryStream(3,new java.io.ByteArrayInputStream(bytes),bytes.length);insert.executeUpdate();}finally{clob.free();}}}setup.commit();
                try(var read=setup.createStatement();var rows=read.executeQuery("SELECT c FROM "+table+" WHERE n=1")){rows.next();require(rows.getString(1).equals(content+1),"Fixture CLOB must preserve supplementary Unicode before export");}
                tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" (n,c) VALUES (9,:value)","parameters",List.of(object("name","value","type","CLOB","value",content))));
                try(var read=setup.createStatement();var rows=read.executeQuery("SELECT c FROM "+table+" WHERE n=9")){rows.next();require(rows.getString(1).equals(content),"large supplementary Unicode CLOB input bind must round trip exactly");}tab.dispatch("transaction.rollback",object());
                tab.dispatch("sql.execute",object("sql","BEGIN INSERT INTO "+table+" (n,c) VALUES (9,:value); END;","parameters",List.of(object("name","value","type","CLOB","value",content))));
                try(var read=setup.createStatement();var rows=read.executeQuery("SELECT c FROM "+table+" WHERE n=9")){rows.next();require(rows.getString(1).equals(content),"large supplementary Unicode PL/SQL CLOB input bind must round trip exactly");}tab.dispatch("transaction.rollback",object());
                var first=tab.dispatch("sql.execute",object("sql","SELECT n,c,b FROM "+table+" ORDER BY n","pageSize",1));String id=text(first,"resultId","");results.add(id);var payload=object("format","csv","columns",first.get("columns"),"rows",first.get("rows"),"resultId",id,"hasMore",true,"csvOptions",object("bom",false));var events=new ArrayList<JsonObject>();Path output=folder.resolve("whole.csv");
                var exported=tab.export.execute(tab,payload,()->output,events::add);exported.addProperty("requestId","export");Contract.reply(exported);require(exported.get("success").getAsBoolean()&&exported.get("consumed").getAsBoolean()&&exported.get("rowsWritten").getAsInt()==2,"remaining cursor exported exactly once: "+exported);
                String expected="\"N\",\"C\",\"B\"\r\n";for(int i=1;i<=2;i++)expected+="\""+i+"\",\""+(content+i).replace("\"","\"\"")+"\",\""+Base64.getEncoder().encodeToString(bytes)+"\"\r\n";require(Files.readString(output).equals(expected),"CSV resolves entire Unicode CLOB and multi-chunk binary Base64 without truncation");
                require(!events.isEmpty()&&text(events.get(0),"type","").equals("result.exportProgress"),"progress emitted before completion");
                String initialLob=text(first.getAsJsonArray("rows").get(0).getAsJsonArray().get(1).getAsJsonObject(),"lobId","");require(!tab.exportCell(object("lobId",initialLob,"count",1)).has("error"),"export keeps existing grid LOB previews readable");
                tab.dispatch("sql.execute",object("sql","INSERT INTO "+table+" (n) VALUES (3)"));
                var pending=tab.dispatch("sql.execute",object("sql","SELECT n FROM "+table+" ORDER BY n","pageSize",1));String pendingId=text(pending,"resultId","");results.add(pendingId);payload=object("format","csv.gz","columns",pending.get("columns"),"rows",pending.get("rows"),"resultId",pendingId,"hasMore",true);Path pendingFile=folder.resolve("pending.csv.gz");exported=tab.export.execute(tab,payload,()->pendingFile,ignored->{});require(exported.get("success").getAsBoolean()&&tab.pending&&count(observer,table)==2,"export does not commit pending tab work");tab.dispatch("transaction.rollback",object());
                var limited=tab.dispatch("sql.execute",object("sql","SELECT level AS n FROM dual CONNECT BY level<=5000","pageSize",100));String limitedId=text(limited,"resultId","");results.add(limitedId);payload=object("format","csv","columns",limited.get("columns"),"rows",limited.get("rows"),"resultId",limitedId,"hasMore",true);Path preserved=folder.resolve("preserved.csv");Files.writeString(preserved,"previous file");exported=tab.export.execute(tab,payload,()->preserved,event->{if(event.get("rowsWritten").getAsInt()>=1000)tab.export.cancel(tab);});require(exported.get("cancelled").getAsBoolean()&&exported.get("consumed").getAsBoolean()&&Files.readString(preserved).equals("previous file"),"cancel after cursor consumption preserves target and discloses consumed cursor");
                var loaded=tab.dispatch("sql.execute",object("sql","SELECT level AS n FROM dual CONNECT BY level<=3","pageSize",1));String loadedId=text(loaded,"resultId","");results.add(loadedId);payload=object("format","xlsx","columns",loaded.get("columns"),"rows",loaded.get("rows"),"resultId",loadedId,"hasMore",true);Path xlsx=folder.resolve("loaded.xlsx");exported=tab.export.execute(tab,payload,()->xlsx,ignored->{});require(exported.get("success").getAsBoolean()&&!exported.get("consumed").getAsBoolean()&&exported.get("rowsWritten").getAsInt()==1,"XLSX exports supplied loaded rows without consuming cursor");var next=tab.dispatch("sql.fetchNext",object("resultId",loadedId,"pageSize",1));require(next.getAsJsonArray("rows").get(0).getAsJsonArray().get(0).getAsString().equals("2"),"loaded-row export leaves paging position unchanged");
                System.out.println("Passed live full CLOB/BLOB CSV streaming, cursor consumption disclosure/cancellation, grid locator lifetime, no Commit and loaded-only XLSX paging preservation.");
            } finally {for(String id:results)tab.dispatch("sql.closeResult",object("resultId",id));setup.rollback();ddl.executeUpdate("DROP TABLE "+table+" PURGE");setup.setAutoCommit(previous);}
        }
    }
    private static int count(Connection db,String table)throws SQLException{try(var statement=db.createStatement();var rows=statement.executeQuery("SELECT COUNT(*) FROM "+table)){rows.next();return rows.getInt(1);}}
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
}
