package fbsdb;

import com.google.gson.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import java.util.*;
import java.util.regex.Pattern;
import static fbsdb.Contract.*;

/** The structure of one schema, for comparing schemas and drawing their tables. It reads ALL_ views only. */
final class SchemaSnapshot {
    private static final int TIMEOUT=120,MAX_TABLES=5000;
    private final OracleMetadata read;
    private final String owner;
    private final Map<String,JsonObject> tables=new LinkedHashMap<>(),viewsByName=new HashMap<>();
    SchemaSnapshot(OracleMetadata read,String owner){this.read=read;this.owner=owner;}

    JsonObject load()throws SQLException {
        tables();var views=views();columns();constraints();indexes();
        return object("owner",owner,"tables",tables.values(),"views",views,"sequences",sequences(),"synonyms",synonyms(),"sources",sources());
    }
    private void each(String sql,OracleMetadata.Read consume)throws SQLException{read.read(sql,List.of(owner),consume,TIMEOUT);}
    private void tables()throws SQLException {
        each("""
            SELECT t.table_name,c.comments,t.temporary,t.duration,t.partitioned,t.num_rows FROM all_tables t
            LEFT JOIN all_tab_comments c ON c.owner=t.owner AND c.table_name=t.table_name AND c.table_type='TABLE'
            WHERE t.owner=? AND t.nested='NO' AND t.secondary='N' AND t.dropped='NO' AND (t.iot_type IS NULL OR t.iot_type='IOT')
            AND NOT EXISTS (SELECT 1 FROM all_mviews m WHERE m.owner=t.owner AND m.container_name=t.table_name) ORDER BY t.table_name
            """,r->{
                if(tables.size()==MAX_TABLES)throw new SQLException("This schema has more than "+MAX_TABLES+" tables.");
                tables.put(r.getString(1),object("name",r.getString(1),"comment",r.getString(2),"temporary","Y".equals(r.getString(3))?r.getString(4):null,
                    "partitioned","YES".equals(r.getString(5)),"rows",r.getBigDecimal(6),"columns",List.of(),"constraints",List.of(),"indexes",List.of()));
            });
    }
    private void add(String table,String list,JsonObject item){var target=tables.get(table);if(target!=null)target.getAsJsonArray(list).add(item);}
    static String type(String type,int length,int characters,String unit,Integer precision,Integer scale) {
        return switch(type) {
            case "VARCHAR2","CHAR" -> type+"("+("C".equals(unit)?characters+" CHAR":length+" BYTE")+")";
            case "NVARCHAR2","NCHAR" -> type+"("+characters+")";
            case "RAW" -> "RAW("+length+")";
            case "NUMBER" -> precision==null?scale==null?"NUMBER":scale==0?"INTEGER":"NUMBER(*,"+scale+")":"NUMBER("+precision+(scale==null||scale==0?"":","+scale)+")";
            case "FLOAT" -> precision==null?"FLOAT":"FLOAT("+precision+")";
            default -> type;
        };
    }
    private static Integer number(ResultSet r,int column)throws SQLException{int value=r.getInt(column);return r.wasNull()?null:value;}
    private void columns()throws SQLException {
        var identities=new HashMap<String,String>();
        each("SELECT table_name,column_name,generation_type FROM all_tab_identity_cols WHERE owner=?",r->identities.put(r.getString(1)+"\n"+r.getString(2),r.getString(3)));
        // DATA_DEFAULT is a LONG: it has to be read first and as a stream, so it stands before the other columns.
        each("""
            SELECT c.data_default,c.table_name,c.column_name,c.data_type,c.data_length,c.char_length,c.char_used,c.data_precision,c.data_scale,
            c.nullable,c.virtual_column,c.identity_column,c.default_on_null,m.comments,c.data_type_owner FROM all_tab_cols c
            LEFT JOIN all_col_comments m ON m.owner=c.owner AND m.table_name=c.table_name AND m.column_name=c.column_name
            WHERE c.owner=? AND c.hidden_column='NO' ORDER BY c.table_name,c.column_id
            """,r->{
                String value=r.getString(1),table=r.getString(2);var view=viewsByName.get(table);if(view!=null){view.getAsJsonArray("columns").add(r.getString(3));return;}
                String type=type(r.getString(4),r.getInt(5),r.getInt(6),r.getString(7),number(r,8),number(r,9));
                String typeOwner=r.getString(15);boolean identity="YES".equals(r.getString(12));
                if(typeOwner!=null&&!typeOwner.equals(owner)&&!typeOwner.equals("PUBLIC"))type=typeOwner+"."+type;
                add(table,"columns",object("name",r.getString(3),"type",type,"nullable","Y".equals(r.getString(10)),
                    // The default of an identity column names a generated sequence, which differs between schemas.
                    "default",value==null||identity?null:value.strip(),"virtual","YES".equals(r.getString(11)),"identity",identity?identities.getOrDefault(table+"\n"+r.getString(3),"BY DEFAULT"):null,"defaultOnNull","YES".equals(r.getString(13)),"comment",r.getString(14)));
            });
    }
    private void constraints()throws SQLException {
        var byName=new HashMap<String,JsonObject>();var skipped=new HashSet<String>();
        each("""
            SELECT c.constraint_name,c.table_name,c.constraint_type,c.search_condition_vc,c.r_owner,r.table_name,c.r_constraint_name,c.delete_rule,c.status,c.generated,c.deferrable
            FROM all_constraints c LEFT JOIN all_constraints r ON r.owner=c.r_owner AND r.constraint_name=c.r_constraint_name
            WHERE c.owner=? AND c.constraint_type IN ('P','U','R','C') ORDER BY c.table_name,c.constraint_name
            """,r->{
                String condition=r.getString(4),name=r.getString(1);
                // NOT NULL is already a property of the column.
                if("C".equals(r.getString(3))&&condition!=null&&condition.matches("\"[^\"]+\" IS NOT NULL")){skipped.add(name);return;}
                var item=object("name",name,"type",r.getString(3),"condition",condition,"refOwner",r.getString(5),"refTable",r.getString(6),"refConstraint",r.getString(7),
                    "deleteRule",r.getString(8),"enabled","ENABLED".equals(r.getString(9)),"generated","GENERATED NAME".equals(r.getString(10)),"deferrable","DEFERRABLE".equals(r.getString(11)),"columns",List.of(),"refColumns",List.of());
                byName.put(name,item);add(r.getString(2),"constraints",item);
            });
        each("SELECT constraint_name,column_name FROM all_cons_columns WHERE owner=? ORDER BY constraint_name,position",r->{var item=byName.get(r.getString(1));if(item!=null)item.getAsJsonArray("columns").add(r.getString(2));});
        each("""
            SELECT c.constraint_name,k.column_name FROM all_constraints c JOIN all_cons_columns k ON k.owner=c.r_owner AND k.constraint_name=c.r_constraint_name
            WHERE c.owner=? AND c.constraint_type='R' ORDER BY c.constraint_name,k.position
            """,r->{var item=byName.get(r.getString(1));if(item!=null)item.getAsJsonArray("refColumns").add(r.getString(2));});
    }
    private void indexes()throws SQLException {
        var byName=new HashMap<String,JsonObject>();var expressions=new HashMap<String,String>();
        each("""
            SELECT i.index_name,i.table_name,i.uniqueness,i.index_type,i.status,i.visibility FROM all_indexes i WHERE i.owner=? AND i.table_owner=i.owner AND i.index_type NOT IN ('LOB','IOT - TOP')
            AND NOT EXISTS (SELECT 1 FROM all_constraints c WHERE c.owner=i.table_owner AND c.table_name=i.table_name AND c.constraint_type IN ('P','U') AND c.index_name=i.index_name)
            ORDER BY i.table_name,i.index_name
            """,r->{var item=object("name",r.getString(1),"unique","UNIQUE".equals(r.getString(3)),"type",r.getString(4),"visible","VISIBLE".equals(r.getString(6)),"columns",List.of());byName.put(r.getString(1),item);add(r.getString(2),"indexes",item);});
        each("SELECT column_expression,index_name,column_position FROM all_ind_expressions WHERE index_owner=?",r->{String text=r.getString(1);expressions.put(r.getString(2)+":"+r.getInt(3),text);});
        each("SELECT index_name,column_position,column_name,descend FROM all_ind_columns WHERE index_owner=? ORDER BY index_name,column_position",r->{
            var item=byName.get(r.getString(1));if(item==null)return;
            String expression=expressions.get(r.getString(1)+":"+r.getInt(2));
            item.getAsJsonArray("columns").add((expression==null?'"'+r.getString(3)+'"':expression.strip())+("DESC".equals(r.getString(4))?" DESC":""));
        });
    }
    private JsonArray views()throws SQLException {
        var items=new JsonArray();
        each("SELECT text,view_name FROM all_views WHERE owner=? ORDER BY view_name",r->{String text=Objects.toString(r.getString(1),"").strip();var item=object("name",r.getString(2),"text",text,"hash",hash(normalize(text,owner)),"columns",List.of());items.add(item);viewsByName.put(r.getString(2),item);});
        return items;
    }
    private JsonArray sequences()throws SQLException {
        var items=new JsonArray();
        each("SELECT sequence_name,TO_CHAR(min_value),TO_CHAR(max_value),TO_CHAR(increment_by),cycle_flag,order_flag,cache_size FROM all_sequences WHERE sequence_owner=? AND sequence_name NOT LIKE 'ISEQ$$%' ORDER BY sequence_name",
            r->items.add(object("name",r.getString(1),"min",r.getString(2),"max",r.getString(3),"increment",r.getString(4),"cycle","Y".equals(r.getString(5)),"order","Y".equals(r.getString(6)),"cache",r.getInt(7))));
        return items;
    }
    private JsonArray synonyms()throws SQLException {
        var items=new JsonArray();
        each("SELECT synonym_name,table_owner,table_name,db_link FROM all_synonyms WHERE owner=? ORDER BY synonym_name",r->items.add(object("name",r.getString(1),"targetOwner",r.getString(2),"targetName",r.getString(3),"dbLink",r.getString(4))));
        return items;
    }
    private JsonArray sources()throws SQLException {
        var items=new JsonArray();var text=new StringBuilder();String[] current={null,null};int[] lines={0};
        Runnable finish=()->{if(current[0]!=null)items.add(object("name",current[0],"type",current[1],"lines",lines[0],"hash",hash(normalize(HEADER.matcher(text).replaceFirst(""),owner))));text.setLength(0);lines[0]=0;};
        each("SELECT name,type,text FROM all_source WHERE owner=? AND type IN ('PROCEDURE','FUNCTION','PACKAGE','PACKAGE BODY','TRIGGER','TYPE','TYPE BODY') ORDER BY type,name,line",r->{
            if(!r.getString(1).equals(current[0])||!r.getString(2).equals(current[1])){finish.run();current[0]=r.getString(1);current[1]=r.getString(2);}
            text.append(Objects.toString(r.getString(3),""));lines[0]++;
        });
        finish.run();return items;
    }
    // Type and name are compared on their own; how the first line spells them says nothing about the code.
    private static final Pattern HEADER=Pattern.compile("^\\s*(?:(?:NON)?EDITIONABLE\\s+)?(?:PACKAGE\\s+BODY|TYPE\\s+BODY|PROCEDURE|FUNCTION|PACKAGE|TRIGGER|TYPE)\\s+(?:(?:\"[^\"]+\"|[\\p{L}][\\p{L}\\p{N}_$#]*)\\s*\\.\\s*)?(?:\"[^\"]+\"|[\\p{L}][\\p{L}\\p{N}_$#]*)\\s*",Pattern.CASE_INSENSITIVE);
    /** Two schemas hold the same source even when one was created with its schema name in front of the object name. */
    static String normalize(String source,String owner) {
        String text=source.replace("\r\n","\n").replaceAll("[ \\t]+(?=\\n|$)","").strip();
        return Pattern.compile("(?i)(\"?)"+Pattern.quote(owner)+"\\1\\s*\\.\\s*").matcher(text).replaceAll("");
    }
    private static String hash(String value){return SourceFiles.version(value.getBytes(StandardCharsets.UTF_8)).toString();}
}
