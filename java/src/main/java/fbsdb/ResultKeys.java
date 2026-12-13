package fbsdb;

import com.google.gson.*;
import java.sql.SQLException;
import java.util.*;
import java.util.regex.Pattern;
import static fbsdb.Contract.*;

/** Reads dictionary metadata and returns SQL drafts without running them. */
final class ResultKeys {
    private final OracleMetadata metadata;
    ResultKeys(OracleMetadata metadata) { this.metadata=metadata; }

    JsonObject dispatch(String cmd,JsonObject data)throws SQLException {
        return switch(cmd) {
            case "result.columnDefinition" -> definition(data.getAsJsonObject("column"));
            case "result.updateDraft" -> updateDraft(data);
            case "result.primaryKey","result.lookupSql" -> primary(data,cmd.equals("result.lookupSql"));
            case "result.constraintInfo" -> constraint(data);
            case "result.relations" -> relations(data);
            case "result.children","result.related" -> links(data,cmd.equals("result.children"));
            default -> throw new IllegalArgumentException(cmd);
        };
    }

    private JsonObject definition(JsonObject column)throws SQLException {
        String schema=text(column,"sourceSchema",""),table=text(column,"sourceTable","");
        String source=text(column,"sourceColumn","");
        String name=source.isEmpty()?text(column,"name",""):source;
        var args=List.of(schema,table,name);
        var reply=object("type","result.columnDefinition","definition",null);
        metadata.read("""
            SELECT owner,data_type,data_length,data_precision,data_scale,nullable,data_default
            FROM all_tab_columns WHERE owner=NVL(?,SYS_CONTEXT('USERENV','CURRENT_SCHEMA'))
              AND table_name=? AND column_name=?
            """,args,r->reply.add("definition",object("schema",r.getString(1),"table",table,"name",name,
                "type",r.getString(2),"size",r.getObject(3),"precision",r.getObject(4),"scale",r.getObject(5),
                "nullable","Y".equals(r.getString(6)),"defaultValue",r.getString(7),"constraints",List.of())));
        if(reply.get("definition").isJsonNull())return reply;
        var constraints=reply.getAsJsonObject("definition").getAsJsonArray("constraints");
        metadata.read("""
            SELECT c.constraint_name,c.constraint_type,c.search_condition_vc,c.status
            FROM all_constraints c JOIN all_cons_columns k ON k.owner=c.owner AND k.constraint_name=c.constraint_name
            WHERE c.owner=NVL(?,SYS_CONTEXT('USERENV','CURRENT_SCHEMA')) AND c.table_name=? AND k.column_name=?
            ORDER BY c.constraint_name
            """,args,r->constraints.add(object("name",r.getString(1),"type",r.getString(2),
                "condition",r.getString(3),"status",r.getString(4))));
        return reply;
    }

    private record Field(int index,String name,String type) {
        String assignment(JsonArray row,boolean key)throws SQLException {
            var value=row.get(index);
            if(key&&value.isJsonNull())throw new SQLException("Primary-key values cannot be NULL.");
            return quote(name)+" = "+(value.isJsonNull()?"NULL":literal(value,type));
        }
    }

    private JsonObject updateDraft(JsonObject data)throws SQLException {
        var columns=data.getAsJsonArray("columns");
        var rows=data.getAsJsonArray("rows");
        String schema="",table="";
        var positions=new LinkedHashMap<String,Integer>();
        for(int i=0;i<columns.size();i++) {
            var column=columns.get(i).getAsJsonObject();
            String source=text(column,"sourceTable",""),owner=text(column,"sourceSchema","");
            String name=text(column,"sourceColumn","");
            if(source.isEmpty()||name.isEmpty())continue;
            if(table.isEmpty()){table=source;schema=owner;}
            if(!table.equals(source)||!schema.equals(owner))throw new SQLException("Select columns from one source table.");
            positions.putIfAbsent(name,i);
        }
        if(table.isEmpty())throw new SQLException("Result source metadata is unavailable.");
        if(rows.isEmpty())throw new SQLException("Select at least one row.");
        var keys=new TreeMap<Integer,Field>();
        var editable=new TreeMap<Integer,Field>();
        String missing="Include every primary-key column in the result before generating UPDATE drafts.";
        var target=new StringBuilder();
        metadata.read("""
            SELECT c.owner,c.table_name,c.column_name,c.data_type,c.virtual_column,i.generation_type,k.position
            FROM all_tab_cols c
            LEFT JOIN all_tab_identity_cols i ON i.owner=c.owner AND i.table_name=c.table_name AND i.column_name=c.column_name
            LEFT JOIN (SELECT p.owner,p.table_name,a.column_name,a.position FROM all_constraints p
              JOIN all_cons_columns a ON a.owner=p.owner AND a.constraint_name=p.constraint_name
              WHERE p.constraint_type='P' AND p.status='ENABLED' AND p.validated='VALIDATED') k
              ON k.owner=c.owner AND k.table_name=c.table_name AND k.column_name=c.column_name
            WHERE c.owner=NVL(?,SYS_CONTEXT('USERENV','CURRENT_SCHEMA')) AND c.table_name=? AND c.hidden_column='NO'
            """,List.of(schema,table),r->{
                String name=r.getString(3);
                Integer index=positions.get(name);
                int position=r.getInt(7);
                if(index==null){if(position>0)throw new SQLException(missing);return;}
                if(target.isEmpty())target.append(quote(r.getString(1))).append(".").append(quote(r.getString(2)));
                var field=new Field(index,name,r.getString(4));
                if(position>0)keys.put(position,field);
                else if(!"YES".equals(r.getString(5))&&!"ALWAYS".equals(r.getString(6)))editable.put(index,field);
            });
        if(keys.isEmpty())throw new SQLException(missing);
        if(editable.isEmpty())throw new SQLException("No editable non-key source columns are selected.");
        var sql=new StringBuilder("-- Review and edit SET values before execution. Generated SQL is not executed.");
        for(var item:rows) {
            if(!item.isJsonArray()||item.getAsJsonArray().size()!=columns.size())throw new SQLException("Row and column counts do not match.");
            var row=item.getAsJsonArray();
            var where=new StringJoiner(" AND ");
            var set=new StringJoiner(", ");
            for(var field:keys.values())where.add(field.assignment(row,true));
            for(var field:editable.values())set.add(field.assignment(row,false));
            sql.append("\n\nUPDATE ").append(target).append("\nSET ").append(set).append("\nWHERE ").append(where).append(";");
        }
        return object("type","result.related","sql",sql.toString());
    }

    private static String normalize(String name) {
        String s=name.trim();
        return s.length()>=2&&s.startsWith("\"")&&s.endsWith("\"")
            ? s.substring(1,s.length()-1).replace("\"\"","\"") : s.toUpperCase(Locale.ROOT);
    }
    private static String quote(String s) { return "\""+s.replace("\"","\"\"")+"\""; }
    private static String select(String owner,String table,List<String> predicates) {
        return "SELECT * FROM "+quote(owner)+"."+quote(table)+" WHERE "+String.join(" AND ",predicates)+";";
    }

    private JsonObject primary(JsonObject data,boolean lookup)throws SQLException {
        String schema=text(data,"schema",""),table=text(data,"table","");
        var result=object("type","result.primaryKey","schema",schema,"table",table,"columns",List.of(),"message","No primary key found.");
        var columns=result.getAsJsonArray("columns");
        // Lookup receives the exact dictionary names returned by the first request.
        metadata.read("""
            SELECT c.owner,c.table_name,k.column_name,t.data_type
            FROM all_constraints c JOIN all_cons_columns k ON k.owner=c.owner AND k.constraint_name=c.constraint_name
            JOIN all_tab_columns t ON t.owner=k.owner AND t.table_name=k.table_name AND t.column_name=k.column_name
            WHERE c.constraint_type='P' AND c.owner=NVL(?,SYS_CONTEXT('USERENV','CURRENT_SCHEMA'))
              AND c.table_name=? ORDER BY k.position
            """,lookup?List.of(schema,table):List.of(normalize(schema),normalize(table)),r->{
                result.addProperty("schema",r.getString(1));
                result.addProperty("table",r.getString(2));
                columns.add(object("name",r.getString(3),"type",r.getString(4)));
            });
        if(!lookup)return result;
        var values=data.getAsJsonObject("values");
        var predicates=new ArrayList<String>();
        for(var item:columns) {
            var col=item.getAsJsonObject();
            String name=text(col,"name","");
            if(!values.has(name)||values.get(name).isJsonNull())throw new SQLException("Enter every primary-key value.");
            predicates.add(quote(name)+" = "+literal(values.get(name),text(col,"type","")));
        }
        if(predicates.isEmpty())throw new SQLException("Enter every primary-key value.");
        return object("type","result.related","sql",select(text(result,"schema",""),table,predicates));
    }

    private JsonObject constraint(JsonObject data) {
        String owner=text(data,"owner",""),name=text(data,"name","");
        var result=object("type","result.constraintInfo","owner",owner,"name",name,"found",false,"columns",List.of());
        try {
            metadata.read("""
                SELECT c.constraint_type,c.search_condition_vc,c.r_constraint_name,k.column_name
                FROM all_constraints c LEFT JOIN all_cons_columns k ON k.owner=c.owner AND k.constraint_name=c.constraint_name
                WHERE c.owner=? AND c.constraint_name=? ORDER BY k.position
                """,List.of(normalize(owner),normalize(name)),r->{
                    result.addProperty("found",true);
                    result.addProperty("constraintType",r.getString(1));
                    result.addProperty("condition",r.getString(2));
                    result.addProperty("referenced",r.getString(3));
                    if(r.getString(4)!=null)result.getAsJsonArray("columns").add(r.getString(4));
                });
            return result;
        }catch(SQLException e) {
            return object("type","result.constraintInfo","owner",owner,"name",name,"found",false,"error",e.getMessage());
        }
    }

    private record Pair(String child,String parent,String type) {}
    private record Relation(String owner,String table,String constraint,String deleteRule) {}
    private Map<Relation,List<Pair>> keys(String owner,String table,boolean children,boolean withTypes)throws SQLException {
        var groups=new LinkedHashMap<Relation,List<Pair>>();
        String target=children?"f":"p",source=children?"p":"f";
        String sql="""
            SELECT %1$s.owner,%1$s.table_name,f.constraint_name,f.delete_rule,fc.column_name,pc.column_name,%2$s
            FROM all_constraints f JOIN all_constraints p ON p.owner=f.r_owner AND p.constraint_name=f.r_constraint_name
            JOIN all_cons_columns fc ON fc.owner=f.owner AND fc.constraint_name=f.constraint_name
            JOIN all_cons_columns pc ON pc.owner=p.owner AND pc.constraint_name=p.constraint_name AND pc.position=fc.position
            %3$s
            WHERE f.constraint_type='R' AND %4$s.owner=NVL(?,SYS_CONTEXT('USERENV','CURRENT_SCHEMA'))
              AND %4$s.table_name=? ORDER BY f.owner,f.table_name,f.constraint_name,fc.position
            """.formatted(target,withTypes?"t.data_type":"NULL",withTypes?
                "LEFT JOIN all_tab_columns t ON t.owner=pc.owner AND t.table_name=pc.table_name AND t.column_name=pc.column_name":"",source);
        metadata.read(sql,List.of(owner,table),r->{
            var key=new Relation(r.getString(1),r.getString(2),r.getString(3),r.getString(4));
            groups.computeIfAbsent(key,k->new ArrayList<>()).add(new Pair(r.getString(5),r.getString(6),r.getString(7)));
        });
        return groups;
    }

    private JsonObject relations(JsonObject data) {
        String owner=text(data,"schema",""),table=text(data,"table","");
        var result=object("type","result.relations","schema",owner,"table",table);
        try {
            for(boolean children:new boolean[]{true,false}) {
                var list=new JsonArray();
                keys(normalize(owner),normalize(table),children,false).forEach((key,pairs)->{
                    var entry=JSON.toJsonTree(key).getAsJsonObject();
                    entry.add("pairs",JSON.toJsonTree(pairs.stream().map(p->object("child",p.child,"parent",p.parent)).toList()));
                    list.add(entry);
                });
                result.add(children?"children":"parents",list);
            }
        }catch(SQLException e) {
            result.add("children",new JsonArray());
            result.add("parents",new JsonArray());
            result.addProperty("error",e.getMessage());
        }
        return result;
    }

    private JsonObject links(JsonObject data,boolean children)throws SQLException {
        var col=data.getAsJsonObject("column");
        String selected=text(col,"sourceColumn","");
        if(selected.isEmpty())selected=text(col,"name","");
        var values=data.has("rowValues")?data.getAsJsonObject("rowValues").deepCopy():new JsonObject();
        if(!children)values.add(selected,data.get("value"));
        var links=new JsonArray();
        String chosen=selected;
        var groups=keys(text(col,"sourceSchema",""),text(col,"sourceTable",""),children,true);
        for(var entry:groups.entrySet()) {
            var key=entry.getKey();
            var pairs=entry.getValue();
            if(!children&&pairs.stream().noneMatch(p->p.child.equals(chosen)))continue;
            var predicates=new ArrayList<String>();
            for(var p:pairs) {
                var value=values.get(children?p.parent:p.child);
                if(value==null||value.isJsonNull()||p.type==null)break;
                predicates.add(quote(children?p.child:p.parent)+" = "+literal(value,p.type));
            }
            if(predicates.size()==pairs.size()) {
                String sql=select(key.owner,key.table,predicates);
                if(!children)return object("type","result.related","sql",sql);
                links.add(object("label",key.owner+"."+key.table+" · "+key.owner+"."+key.constraint,"sql",sql));
            }
            if(!children)break;
        }
        return children?object("type","result.children","links",links,"message","No child relationship with all required values was found.")
            :object("type","result.related","sql",null,"message","No foreign key with all required non-NULL columns was found for this value.");
    }

    private static final Pattern DATE=Pattern.compile("(-?\\d{4}-\\d\\d-\\d\\d)(?:[ T](\\d\\d:\\d\\d:\\d\\d(?:\\.\\d{1,9})?))?(?: ?(Z|[+-]\\d\\d:\\d\\d))?(?:\\[([^\\]\\r\\n]+)\\])?");
    private static String literal(JsonElement value,String type)throws SQLException {
        String s;
        if(value instanceof JsonObject cell) {
            s=switch(text(cell,"kind","")) {
                case "binary" -> HexFormat.of().formatHex(Base64.getDecoder().decode(text(cell,"base64","")));
                case "temporal" -> text(cell,"value","")+text(cell,"offset","")+
                    (text(cell,"region","").isEmpty()?"":"["+text(cell,"region","")+"]");
                default -> throw new SQLException("Unsupported key value.");
            };
        }else if(value.isJsonPrimitive())s=value.getAsString();
        else throw new SQLException("Unsupported key value.");
        if(type.matches("NUMBER|DECIMAL|INTEGER|FLOAT|BINARY_FLOAT|BINARY_DOUBLE")) {
            if(!s.matches("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?"))throw new SQLException("Invalid numeric key.");
            return s;
        }
        if(type.equals("RAW")) {
            if(!s.matches("(?:[0-9a-fA-F]{2})+"))throw new SQLException("Enter the RAW key as hexadecimal bytes.");
            return "HEXTORAW('"+s+"')";
        }
        if(type.equals("DATE")||type.startsWith("TIMESTAMP")) {
            var m=DATE.matcher(s);
            if(!m.matches())throw new SQLException("Enter an invariant ISO Oracle datetime.");
            String offset=m.group(3),region=m.group(4);
            if(type.contains("LOCAL TIME ZONE")&&offset==null)throw new SQLException("An explicit offset is required for a local time zone key.");
            String stamp="TIMESTAMP '"+m.group(1)+" "+Objects.requireNonNullElse(m.group(2),"00:00:00")
                +(offset==null?"":" "+offset.replace("Z","+00:00"))+"'";
            if(type.equals("DATE"))return "CAST("+stamp+" AS DATE)";
            return region==null||region.startsWith("session:")?stamp:"("+stamp+" AT TIME ZONE '"+region.replace("'","''")+"')";
        }
        return "'"+s.replace("'","''")+"'";
    }
}
