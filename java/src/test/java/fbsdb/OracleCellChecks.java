package fbsdb;

import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class OracleCellChecks {
    static void run(Connection db)throws Exception {
        var tab=new SqlTab();tab.connection=db;
        var query=tab.dispatch("sql.execute",object("sql","""
            SELECT CAST(:d AS DATE), CAST(:t AS TIMESTAMP(9)), CAST(:z AS TIMESTAMP(9) WITH TIME ZONE),
                CAST(SYSTIMESTAMP AS TIMESTAMP WITH LOCAL TIME ZONE),
                FROM_TZ(TIMESTAMP '2026-03-01 15:16:17','Europe/Istanbul'), HEXTORAW('FF01') FROM dual
            ""","parameters",List.of(object("name","d","type","DATE","value","2026-03-01 15:16:17"),
                object("name","t","type","TIMESTAMP","value","2026-03-01T15:16:17.123456789"),
                object("name","z","type","TIMESTAMPTZ","value","2026-03-01T15:16:17.000000123+03:00"))));
        Contract.reply(query);
        var row=query.getAsJsonArray("rows").get(0).getAsJsonArray();
        if(!ResultExport.scalar(row.get(0)).equals("2026-03-01T15:16:17")||
            !ResultExport.scalar(row.get(1)).endsWith(".123456789")||
            !ResultExport.scalar(row.get(2)).endsWith(".000000123+03:00")||
            !ResultExport.scalar(row.get(3)).contains("[session:")||
            !ResultExport.scalar(row.get(4)).contains("Europe/Istanbul")||
            !ResultExport.scalar(row.get(5)).equals("/wE="))throw new AssertionError(row);
        try(var s=db.createStatement()){
            for(boolean binary:new boolean[]{false,true}){
                String table="FBSL_"+UUID.randomUUID().toString().replace("-","").substring(0,12);
                s.execute("CREATE TABLE "+table+" (v LONG "+(binary?"RAW":"")+",n NUMBER)");
                try{
                    String value="abcdef".repeat(12000);
                    byte[] bytes=value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    try(var insert=db.prepareStatement("INSERT INTO "+table+" VALUES (?,7)")){
                        if(binary)insert.setBinaryStream(1,new java.io.ByteArrayInputStream(bytes),bytes.length);
                        else insert.setCharacterStream(1,new java.io.StringReader(value),value.length());
                        insert.executeUpdate();
                    }
                    var result=tab.dispatch("sql.execute",object("sql","SELECT v,n FROM "+table));
                    var cells=result.getAsJsonArray("rows").get(0).getAsJsonArray();
                    var read=tab.dispatch("sql.readLob",object("lobId",cells.get(0).getAsJsonObject().get("lobId"),"offset",0,"count",value.length()));
                    if(!cells.get(1).getAsString().equals("7")||!text(read,binary?"base64":"text","").equals(binary?Base64.getEncoder().encodeToString(bytes):value))
                        throw new AssertionError("LONG round trip");
                    tab.dispatch("sql.closeResult",object("resultId",result.get("resultId")));
                }finally{s.execute("DROP TABLE "+table+" PURGE");}
            }
        }
        System.out.println("Passed DATE, nanosecond timestamp, offset, region, local time zone, RAW, LONG and LONG RAW.");
    }
}
