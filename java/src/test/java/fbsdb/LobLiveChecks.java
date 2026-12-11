package fbsdb;

import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class LobLiveChecks {
    static void run(Connection setup)throws Exception {
        String table="FBSL_"+UUID.randomUUID().toString().replace("-","").substring(0,12);String text="\u0130stanbul \uD83D\uDE00 ".repeat(2500);byte[] bytes=new byte[40000];new Random(42).nextBytes(bytes);
        boolean autoCommit=setup.getAutoCommit();setup.setAutoCommit(false);
        var tab=new SqlTab();tab.connection=setup;
        try(var statement=setup.createStatement()) {
            statement.executeUpdate("CREATE TABLE "+table+" (n NUMBER,c CLOB,b BLOB,nc NCLOB)");
            try {
                try(var insert=setup.prepareStatement("INSERT INTO "+table+" VALUES (?,?,?,?)")){insert.setInt(1,1);insert.setCharacterStream(2,new java.io.StringReader(text),text.length());insert.setBinaryStream(3,new java.io.ByteArrayInputStream(bytes),bytes.length);insert.setNCharacterStream(4,new java.io.StringReader(text),text.length());insert.executeUpdate();}setup.commit();
                var result=tab.dispatch("sql.execute",object("sql","SELECT c,b,nc,TO_CLOB('small') FROM "+table));Contract.reply(result);var row=result.getAsJsonArray("rows").get(0).getAsJsonArray();
                require(row.get(0).getAsJsonObject().get("length").getAsLong()==text.length(),"CLOB length includes surrogate pair units");require(row.get(3).getAsString().equals("small"),"small CLOB inline");
                String clob=text(row.get(0).getAsJsonObject(),"lobId",""),blob=text(row.get(1).getAsJsonObject(),"lobId",""),nclob=text(row.get(2).getAsJsonObject(),"lobId","");
                var chunk=tab.dispatch("sql.readLob",object("lobId",clob,"offset",1999,"count",5000));Contract.reply(chunk);require(text(chunk,"text","").equals(text.substring(1999,6999)),"Unicode CLOB chunk at nonzero offset");
                chunk=tab.dispatch("sql.readLob",object("lobId",blob,"offset",512,"count",Integer.MAX_VALUE));require(Arrays.equals(Base64.getDecoder().decode(text(chunk,"base64","")),Arrays.copyOfRange(bytes,512,bytes.length))&&chunk.get("complete").getAsBoolean(),"BLOB byte offsets and completion");
                tab.dispatch("transaction.commit",object());chunk=tab.dispatch("sql.readLob",object("lobId",nclob,"offset",0,"count",2000));require(text(chunk,"text","").equals(text.substring(0,2000)),"NCLOB locator survives commit");
                chunk=tab.dispatch("sql.readLob",object("lobId",clob,"offset",text.length()+10,"count",1));require(chunk.get("count").getAsInt()==0&&chunk.get("complete").getAsBoolean(),"read beyond end is empty complete chunk");
                var other=new SqlTab();other.connection=setup;require(other.dispatch("sql.readLob",object("lobId",clob)).has("error"),"LOB locator belongs to physical tab");
                tab.dispatch("sql.closeResult",object("resultId",result.get("resultId")));require(tab.dispatch("sql.readLob",object("lobId",clob)).has("error"),"closing result releases locator");
                System.out.println("Passed live Unicode CLOB/NCLOB and binary BLOB previews, chunk reads, commit lifetime, tab ownership and result cleanup.");
            } finally {setup.rollback();statement.executeUpdate("DROP TABLE "+table+" PURGE");setup.setAutoCommit(autoCommit);}
        }
    }
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
}
