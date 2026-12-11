package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

final class Nls {
    static final List<String> PARAMETERS = List.of("NLS_LANGUAGE","NLS_TERRITORY","NLS_DATE_LANGUAGE","NLS_DATE_FORMAT",
            "NLS_TIMESTAMP_FORMAT","NLS_TIMESTAMP_TZ_FORMAT","NLS_NUMERIC_CHARACTERS","SESSIONTIMEZONE");

    static JsonObject validate(JsonObject values) {
        var result = new JsonObject();
        for (var entry : values.entrySet()) {
            String key = entry.getKey();
            if (!PARAMETERS.contains(key) || !entry.getValue().isJsonPrimitive() || !entry.getValue().getAsJsonPrimitive().isString())
                throw new IllegalArgumentException("Unsupported NLS parameter: " + key);
            String value = entry.getValue().getAsString();
            if (value.isEmpty() || value.length()>128 || value.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("Invalid value for " + key);
            if (key.equals("NLS_NUMERIC_CHARACTERS") && (value.length()!=2 || value.charAt(0)==value.charAt(1)
                    || value.chars().anyMatch(c -> c<32 || c>126 || Character.isDigit(c) || "+-<>".indexOf(c)>=0)))
                throw new IllegalArgumentException("NLS_NUMERIC_CHARACTERS requires two distinct single-byte nonnumeric characters.");
            if (Set.of("NLS_LANGUAGE","NLS_TERRITORY","NLS_DATE_LANGUAGE").contains(key)) {
                if (!value.matches("[A-Za-z][A-Za-z _]{0,63}")) throw new IllegalArgumentException("Invalid Oracle name for " + key);
                value = value.toUpperCase(Locale.ROOT);
            }
            if (key.equals("SESSIONTIMEZONE")) {
                if (value.matches("[+-]\\d{2}:\\d{2}")) {
                    int hour=Integer.parseInt(value.substring(1,3)),minute=Integer.parseInt(value.substring(4)),max=value.startsWith("+")?14:12;
                    if(hour>max || minute>59 || hour==max && minute!=0) throw new IllegalArgumentException("Invalid time-zone offset.");
                } else if (!value.matches("[A-Za-z][A-Za-z0-9_+.\\-]*(/[A-Za-z0-9_+.\\-]+)*")) throw new IllegalArgumentException("Invalid Oracle time-zone region.");
            }
            result.addProperty(key,value);
        }
        return result;
    }

    static JsonObject read(Connection db) throws SQLException {
        var values=new JsonObject();
        try(var command=db.createStatement()) {
            command.setQueryTimeout(5);
            try(var rows=command.executeQuery("SELECT parameter,value FROM nls_session_parameters UNION ALL SELECT 'SESSIONTIMEZONE',SESSIONTIMEZONE FROM dual")) {
                while(rows.next()) values.addProperty(rows.getString(1),rows.getString(2));
            }
        }
        return values;
    }

    static JsonObject apply(Connection db,JsonObject overrides) throws SQLException {
        var validated=validate(overrides);
        for(String key:PARAMETERS) if(validated.has(key)) try(var command=db.createStatement()) {
            command.setQueryTimeout(5);
            command.execute("ALTER SESSION SET " + (key.equals("SESSIONTIMEZONE")?"TIME_ZONE":key) + " = '" + validated.get(key).getAsString().replace("'","''") + "'");
        }
        return read(db);
    }

    static JsonObject report(String profileId,JsonObject configured,JsonObject initial,Connection db,boolean temporary) throws SQLException {
        return object("profileId",profileId,"configured",configured,"initial",initial,"effective",read(db),"temporary",temporary);
    }
}
