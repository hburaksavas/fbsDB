package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class LobStore {
    private record Entry(String resultId,String type,Clob clob,Blob blob,boolean temporary){}
    private final Map<String,Entry> entries=new HashMap<>();
    JsonElement cell(String resultId,ResultSet rows,int index,int sqlType)throws SQLException {return cell(resultId,rows,index,sqlType,false);}
    JsonElement cell(String resultId,ResultSet rows,int index,int sqlType,boolean transientRead)throws SQLException {
        boolean binary=sqlType==Types.BLOB||sqlType==Types.LONGVARBINARY;
        Clob clob=null;Blob blob=null;
        // LONG streams expire on the next JDBC column read. Spool them to temporary locators.
        if(sqlType==Types.LONGVARCHAR||sqlType==Types.LONGVARBINARY) {
            var db=rows.getStatement().getConnection();
            try {
                if(binary) {
                    try(var in=rows.getBinaryStream(index)) {
                        if(in==null)return JsonNull.INSTANCE;
                        blob=db.createBlob();
                        try(var out=blob.setBinaryStream(1)){in.transferTo(out);}
                    }
                }else {
                    try(var in=rows.getCharacterStream(index)) {
                        if(in==null)return JsonNull.INSTANCE;
                        clob=db.createClob();
                        try(var out=clob.setCharacterStream(1)){in.transferTo(out);}
                    }
                }
            }catch(java.io.IOException|SQLException e){
                if(blob!=null)blob.free();
                if(clob!=null)clob.free();
                throw new SQLException("Cannot read LONG column.",e);
            }
        }else if(binary)blob=rows.getBlob(index);
        else clob=sqlType==Types.NCLOB?rows.getNClob(index):rows.getClob(index);
        if(clob==null&&blob==null)return JsonNull.INSTANCE;
        long length=binary?blob.length():clob.length();String type=binary?"BLOB":sqlType==Types.NCLOB?"NCLOB":"CLOB";
        var entry=new Entry(resultId,type,clob,blob,transientRead);
        if(length<=16384)try{return binary?object("kind","binary","base64",Base64.getEncoder().encodeToString(blob.getBytes(1,(int)length)),"byteLength",length):new JsonPrimitive(clob.getSubString(1,(int)length));}finally{free(entry);}
        String preview=binary?Base64.getEncoder().encodeToString(blob.getBytes(1,(int)Math.min(length,512))):clob.getSubString(1,(int)Math.min(length,2000));
        String id=null;if(entries.size()<5000||transientRead){id=UUID.randomUUID().toString().replace("-","");entries.put(id,entry);}else free(entry);
        return object("kind","lob","lobType",type,"lobId",id,"length",length,"preview",preview);
    }
    JsonObject read(JsonObject data) {
        String id=text(data,"lobId","");var entry=entries.get(id);
        try {
            if(entry==null)throw new SQLException("This large value can no longer be read. Run the query again to read it.");
            double requestedOffset=data.has("offset")?data.get("offset").getAsDouble():0;if(!Double.isFinite(requestedOffset)||requestedOffset<0||requestedOffset>Long.MAX_VALUE||requestedOffset!=Math.floor(requestedOffset))throw new SQLException("Invalid large-value offset.");
            long offset=(long)requestedOffset,length=entry.blob!=null?entry.blob.length():entry.clob.length();int count=(int)Math.min(Math.min(Math.max(1,data.has("count")?data.get("count").getAsInt():Integer.MAX_VALUE),entry.blob!=null?1048576:524288),Math.max(0,length-offset));
            String value=entry.blob!=null?Base64.getEncoder().encodeToString(count==0?new byte[0]:entry.blob.getBytes(offset+1,count)):count==0?"":entry.clob.getSubString(offset+1,count);
            return object("type","sql.lobChunk","lobId",id,"lobType",entry.type,"offset",offset,"length",length,"count",count,"text",entry.blob==null?value:null,"base64",entry.blob!=null?value:null,"complete",offset+count>=length);
        }catch(SQLException e){if(entry!=null){entries.remove(id);free(entry);}return object("type","sql.lobChunk","lobId",id,"error",Set.of(1555,22924).contains(e.getErrorCode())?"Oracle no longer keeps this version of the value. Run the query again.":e.getMessage());}
    }
    boolean containsResult(String resultId){return entries.values().stream().anyMatch(e->e.resultId.equals(resultId));}
    void releaseLob(String id){var entry=entries.remove(id);if(entry!=null)free(entry);}
    void releaseTransient(){for(var iterator=entries.entrySet().iterator();iterator.hasNext();){var entry=iterator.next().getValue();if(entry.temporary){iterator.remove();free(entry);}}}
    void release(String resultId){for(var iterator=entries.entrySet().iterator();iterator.hasNext();){var entry=iterator.next().getValue();if(entry.resultId.equals(resultId)){iterator.remove();free(entry);}}}
    void clear(){entries.values().forEach(LobStore::free);entries.clear();}
    private static void free(Entry entry){try{if(entry.clob!=null)entry.clob.free();if(entry.blob!=null)entry.blob.free();}catch(SQLException ignored){}}
}
