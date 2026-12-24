package fbsdb;

import com.google.gson.*;
import java.sql.SQLException;
import java.util.*;
import static fbsdb.Contract.*;

/** Extra dictionary reads for the object panel, kept off the completion path. */
final class SchemaDetails {
    private final OracleMetadata metadata;
    private final JsonObject item;
    private final JsonArray details=new JsonArray();
    private final List<String> args;
    SchemaDetails(OracleMetadata metadata,JsonObject item) {
        this.metadata=metadata;this.item=item;
        args=List.of(text(item,"owner",""),text(item,"name",""));
    }
    private void add(String label,String value) {
        if(value!=null&&!value.isBlank())details.add(object("name",label,"value",value));
    }
    private void properties(String sql,String... labels)throws SQLException {
        metadata.read(sql,args,r->{
            for(int i=0;i<labels.length;i++)add(labels[i],r.getString(i+1));
        });
    }
    private void target(String sql,String... labels)throws SQLException {
        metadata.read(sql,args,r->{
            item.addProperty("targetOwner",r.getString(1));
            item.addProperty("targetName",r.getString(2));
            if(r.getString(2)!=null)add("Table",r.getString(1)+"."+r.getString(2));
            for(int i=0;i<labels.length;i++)add(labels[i],r.getString(i+3));
        });
    }
    void load()throws SQLException {
        String type=text(item,"type","");
        item.add("details",details);
        add("Comment",text(item,"comment",null));
        try {
            switch(type) {
                case "TABLE" -> table();
                case "VIEW" -> properties("SELECT text FROM all_views WHERE owner=? AND view_name=?","Definition");
                case "MATERIALIZED VIEW" -> properties("""
                    SELECT refresh_mode,refresh_method,build_mode,fast_refreshable,last_refresh_type,staleness,
                    NVL(TO_CHAR(last_refresh_date,'YYYY-MM-DD HH24:MI:SS'),'Never') FROM all_mviews WHERE owner=? AND mview_name=?
                    ""","Refresh mode","Refresh method","Build mode","Fast refresh","Last refresh","Staleness","Last refresh date");
                case "SYNONYM" -> add("Target",text(item,"targetOwner","")+"."+text(item,"targetName",""));
                case "TRIGGER" -> target("""
                    SELECT table_owner,table_name,base_object_type,trigger_type,triggering_event,status,description,when_clause
                    FROM all_triggers WHERE owner=? AND trigger_name=?
                    ""","Base object type","Trigger type","Event","Status","Description","When clause");
                case "SEQUENCE" -> properties("""
                    SELECT min_value,max_value,increment_by,cycle_flag,order_flag,cache_size,last_number
                    FROM all_sequences WHERE sequence_owner=? AND sequence_name=?
                    ""","Minimum","Maximum","Increment","Cycle","Order","Cache size","Next value estimate");
                case "DATABASE LINK" -> properties("""
                    SELECT NVL(username,'Current user'),host,TO_CHAR(created,'YYYY-MM-DD HH24:MI:SS')
                    FROM all_db_links WHERE owner=? AND db_link=?
                    ""","Username","Connect string","Created");
                case "TYPE" -> {
                    properties("""
                        SELECT typecode,attributes,methods,predefined,incomplete,
                        CASE WHEN supertype_name IS NOT NULL THEN supertype_owner||'.'||supertype_name END,final,instantiable
                        FROM all_types WHERE owner=? AND type_name=?
                        ""","Type code","Attributes","Methods","Predefined","Incomplete","Supertype","Final","Instantiable");
                    properties("""
                        SELECT method_name||' · '||method_type||' · '||parameters||' parameter(s) · '||results||' result(s)'
                        FROM all_type_methods WHERE owner=? AND type_name=? ORDER BY method_no
                        ""","Method");
                }
                case "INDEX" -> {
                    target("""
                        SELECT table_owner,table_name,index_type,uniqueness,status,visibility,partitioned,compression
                        FROM all_indexes WHERE owner=? AND index_name=?
                        ""","Index type","Uniqueness","Status","Visibility","Partitioned","Compression");
                    columns("""
                        SELECT i.column_name,c.data_type,c.nullable,i.descend FROM all_ind_columns i LEFT JOIN all_tab_cols c
                        ON c.owner=i.table_owner AND c.table_name=i.table_name AND c.column_name=i.column_name
                        WHERE i.index_owner=? AND i.index_name=? ORDER BY i.column_position
                        """);
                }
                case "CONSTRAINT" -> {
                    target("""
                        SELECT c.owner,c.table_name,c.constraint_type,c.status,c.validated,c.search_condition_vc,
                        c.deferrable,c.deferred,CASE WHEN p.owner IS NOT NULL THEN p.owner||'.'||p.table_name END,c.delete_rule
                        FROM all_constraints c LEFT JOIN all_constraints p ON p.owner=c.r_owner AND p.constraint_name=c.r_constraint_name
                        WHERE c.owner=? AND c.constraint_name=?
                        ""","Constraint type","Status","Validated","Condition","Deferrable","Deferred","References","Delete rule");
                    columns("""
                        SELECT i.column_name,c.data_type,c.nullable,NULL FROM all_cons_columns i LEFT JOIN all_tab_cols c
                        ON c.owner=i.owner AND c.table_name=i.table_name AND c.column_name=i.column_name
                        WHERE i.owner=? AND i.constraint_name=? ORDER BY i.position
                        """);
                }
            }
            state(type);
            if(Set.of("PROCEDURE","FUNCTION","PACKAGE","TYPE","TRIGGER").contains(type)){
                routines(type);
                errors();
                source(type,"Source");
                if(type.equals("TYPE")||type.equals("PACKAGE"))source(type+" BODY","Body");
            }else if(Set.of("VIEW","MATERIALIZED VIEW").contains(type))errors();
        }catch(SQLException e) {
            if(e.getErrorCode()!=942&&e.getErrorCode()!=1031)throw e;
            add("Access","Some dictionary details are inaccessible (Oracle code "+e.getErrorCode()+").");
        }
    }
    private void state(String type)throws SQLException {
        if(Set.of("CONSTRAINT","DATABASE LINK").contains(type))return;
        metadata.read("""
            SELECT object_type,status,TO_CHAR(created,'YYYY-MM-DD HH24:MI:SS'),TO_CHAR(last_ddl_time,'YYYY-MM-DD HH24:MI:SS')
            FROM all_objects WHERE owner=? AND object_name=? AND object_type IN (?,?) AND subobject_name IS NULL ORDER BY object_type
            """,List.of(args.get(0),args.get(1),type,type+" BODY"),r->{
                String part=r.getString(1).equals(type)?"":"Body · ";
                add(part+"Object status",r.getString(2));add(part+"Created",r.getString(3));add(part+"Last DDL",r.getString(4));
            });
    }
    /** The Members and Parameters tabs read these; "position" marks an argument of a standalone routine. */
    private void routines(String type)throws SQLException {
        if(type.equals("PACKAGE")) {
            for(var value:item.getAsJsonArray("members")) {
                var routine=value.getAsJsonObject();
                if(routine.get("subprogramId").getAsInt()==0)continue;
                var parameters=new ArrayList<String>();
                for(var entry:routine.getAsJsonArray("parameters")) {
                    var p=entry.getAsJsonObject();
                    parameters.add(text(p,"name","?")+" "+text(p,"mode","")+" "+text(p,"type","")+(p.get("optional").getAsBoolean()?" DEFAULT":""));
                }
                String result=text(routine,"returnType",null),overload=text(routine,"overload",null);
                add("Member",(result==null?"PROCEDURE ":"FUNCTION ")+text(routine,"name","")+(parameters.isEmpty()?"":"("+String.join(", ",parameters)+")")
                    +(result==null?"":" RETURN "+result)+(overload==null?"":" · overload "+overload));
            }
        }else if(Set.of("PROCEDURE","FUNCTION").contains(type))metadata.read("""
            SELECT NVL(argument_name,'RETURN'),in_out,data_type,position,defaulted FROM all_arguments
            WHERE owner=? AND object_name=? AND package_name IS NULL AND data_level=0 ORDER BY sequence
            """,args,r->{
                if(r.getString(3)!=null)add(r.getString(1),r.getString(2)+" · "+r.getString(3)+" · position "+r.getInt(4)+("Y".equals(r.getString(5))?" · has default":""));
            });
    }
    private void errors()throws SQLException {
        metadata.read("""
            SELECT type,line,position,attribute,text FROM all_errors WHERE owner=? AND name=?
            ORDER BY type,sequence FETCH FIRST 100 ROWS ONLY
            """,args,r->add("Compilation error · "+r.getString(1)+" "+r.getInt(2)+":"+r.getInt(3),r.getString(4)+" · "+r.getString(5).strip()));
    }
    private void source(String type,String label)throws SQLException {
        var source=new StringBuilder();
        metadata.read("SELECT text FROM all_source WHERE owner=? AND name=? AND type=? ORDER BY line",
            List.of(args.get(0),args.get(1),type),r->{
                source.append(r.getString(1));
                if(source.length()>4_000_000)throw new SQLException("Source exceeds the navigation limit.");
            });
        add(label,source.toString());
    }
    private void columns(String sql)throws SQLException {
        metadata.read(sql,args,r->item.getAsJsonArray("columns").add(object("name",r.getString(1),
            "type",r.getString(2),"nullable","Y".equals(r.getString(3)),"indexed",r.getString(4)!=null,"comment",r.getString(4))));
    }
    private void table()throws SQLException {
        properties("""
            SELECT TO_CHAR(num_rows),TO_CHAR(last_analyzed,'YYYY-MM-DD HH24:MI:SS'),
            TO_CHAR(blocks),TO_CHAR(avg_row_len),tablespace_name,
            partitioned,CASE temporary WHEN 'Y' THEN 'Yes · '||duration END,compression FROM all_tables WHERE owner=? AND table_name=?
            ""","Rows (statistics)","Statistics gathered","Blocks","Average row length (bytes)","Tablespace","Partitioned","Temporary","Compression");
        var defaults=new HashMap<String,String>();
        metadata.read("SELECT column_name,data_default FROM all_tab_columns WHERE owner=? AND table_name=? AND default_length IS NOT NULL",args,
            r->defaults.put(r.getString(1),r.getString(2)));
        for(var value:item.getAsJsonArray("columns")) {
            var column=value.getAsJsonObject();String text=defaults.get(text(column,"name",""));
            if(text!=null)column.addProperty("defaultValue",text.strip());
        }
        metadata.read("""
            SELECT c.constraint_name,DECODE(c.constraint_type,'P','PRIMARY KEY','R','FOREIGN KEY','U','UNIQUE','C','CHECK',c.constraint_type)
            ||' · '||c.status||' · '||c.validated||' · ('||
            (SELECT LISTAGG(k.column_name,', ' ON OVERFLOW TRUNCATE) WITHIN GROUP (ORDER BY k.position)
             FROM all_cons_columns k WHERE k.owner=c.owner AND k.constraint_name=c.constraint_name)||')'||
            CASE WHEN p.owner IS NOT NULL THEN ' · REFERENCES '||p.owner||'.'||p.table_name END||
            CASE WHEN c.delete_rule<>'NO ACTION' THEN ' · ON DELETE '||c.delete_rule END
            FROM all_constraints c LEFT JOIN all_constraints p ON p.owner=c.r_owner AND p.constraint_name=c.r_constraint_name
            WHERE c.owner=? AND c.table_name=? ORDER BY c.constraint_type,c.constraint_name
            """,args,r->add("Constraint · "+r.getString(1),r.getString(2)));
        metadata.read("""
            SELECT i.index_name,i.index_type||' · '||i.uniqueness||' · '||i.status||' · '||i.visibility||
            ' · partitioned '||i.partitioned||' · compression '||i.compression||' · '||
            (SELECT LISTAGG(k.column_name||' '||k.descend,', ' ON OVERFLOW TRUNCATE) WITHIN GROUP (ORDER BY k.column_position)
             FROM all_ind_columns k WHERE k.index_owner=i.owner AND k.index_name=i.index_name)
            FROM all_indexes i WHERE i.table_owner=? AND i.table_name=? ORDER BY i.index_name
            """,args,r->add("Index · "+r.getString(1),r.getString(2)));
    }
}
