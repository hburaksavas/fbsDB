package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import static fbsdb.Contract.*;

final class OracleCells {
    private static final DateTimeFormatter WALL=DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss",Locale.ROOT);
    static String temporal(String type) {
        return switch(type) {
            case "DATE","TIMESTAMP" -> type;
            case "TIMESTAMPTZ","TIMESTAMP WITH TIME ZONE" -> "TIMESTAMP WITH TIME ZONE";
            case "TIMESTAMPLTZ","TIMESTAMP WITH LOCAL TIME ZONE" -> "TIMESTAMP WITH LOCAL TIME ZONE";
            default -> null;
        };
    }
    static JsonElement wall(LocalDateTime date,String type,String offset,String region,String zone) {
        if(date==null)return JsonNull.INSTANCE;
        String value=WALL.format(date);
        if(!type.equals("DATE"))value+="."+String.format(Locale.ROOT,"%09d",date.getNano());
        return object("kind","temporal","oracleType",type,"value",value,"offset",offset,"region",region,"sessionTimeZone",zone);
    }
    static JsonElement temporal(ResultSet rows,int index,JsonObject column)throws SQLException {
        String type=text(column,"temporalKind","");
        if(type.equals("TIMESTAMP WITH TIME ZONE")) {
            var timestamp=rows.getObject(index,ZonedDateTime.class);
            if(timestamp==null)return JsonNull.INSTANCE;
            String region=timestamp.getZone() instanceof ZoneOffset?null:timestamp.getZone().getId();
            return wall(timestamp.toLocalDateTime(),type,timestamp.getOffset().getId().replace("Z","+00:00"),region,null);
        }
        return wall(rows.getObject(index,LocalDateTime.class),type,null,null,text(column,"sessionTimeZone",null));
    }
    static LocalDateTime local(String value,String type)throws SQLException {
        try {
            var date=value.length()==10?LocalDate.parse(value).atStartOfDay():LocalDateTime.parse(value.replace(' ','T'));
            if(type.equals("DATE")&&date.getNano()!=0)throw new SQLException("Oracle DATE stores whole seconds.");
            return date;
        }catch(DateTimeException e){throw new SQLException("Enter an ISO Oracle date or timestamp without a time zone.",e);}
    }
    static OffsetDateTime zoned(String value)throws SQLException {
        try {
            return OffsetDateTime.parse(value.replaceFirst("\\[[^\\]]+\\]$","").replace(' ','T'));
        }catch(DateTimeException e){throw new SQLException("A time zone bind needs an explicit offset.",e);}
    }
}
