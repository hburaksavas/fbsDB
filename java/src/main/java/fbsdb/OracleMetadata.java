package fbsdb;

import com.google.gson.*;
import java.sql.*;
import java.util.*;
import static fbsdb.Contract.*;

/** Dictionary reads borrow the tab's connection and lock; they never own or commit a transaction. */
final class OracleMetadata {
    static final class Operation {
        volatile boolean cancelled;
        long deadline=Long.MAX_VALUE;
        volatile Statement statement;
        /** A read of the same request in another session; it is cancelled with this one. */
        volatile Operation beside;
        void cancel() throws SQLException {
            cancelled=true;Operation other=beside;
            try{Statement running=statement;if(running!=null)running.cancel();}finally{if(other!=null)other.cancel();}
        }
        void check() throws SQLException {if(deadline!=Long.MAX_VALUE&&System.nanoTime()>=deadline)throw new SQLException("Metadata request timed out.");if(cancelled)throw new SQLException("Metadata loading cancelled.","57014",1013);}
    }
    private final SqlTab tab;
    private final Operation operation;
    OracleMetadata(SqlTab tab,Operation operation){this.tab=tab;this.operation=operation;}
    interface Read {void row(ResultSet row)throws SQLException;}
    void read(String sql,List<String> parameters,Read consume)throws SQLException {
        read(sql,parameters,consume,12);
    }
    void read(String sql,List<String> parameters,Read consume,int timeout)throws SQLException {read(sql,parameters,consume,timeout,200);}
    private void read(String sql,List<String> parameters,Read consume,int timeout,int fetch)throws SQLException {
        operation.check();
        try(var command=tab.connection.prepareStatement(sql)) {
            operation.statement=command;command.setQueryTimeout(operation.deadline==Long.MAX_VALUE?timeout:Math.min(timeout,(int)Math.max(1,java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(operation.deadline-System.nanoTime())+1)));command.setFetchSize(fetch);
            for(int i=0;i<parameters.size();i++)command.setString(i+1,parameters.get(i));
            operation.check();try(var rows=command.executeQuery()){while(rows.next()){operation.check();consume.row(rows);}}
        }finally{operation.statement=null;}
    }
    String currentSchema()throws SQLException {
        String[] owner={""};read("SELECT SYS_CONTEXT('USERENV','CURRENT_SCHEMA') FROM dual",List.of(),r->owner[0]=r.getString(1));return owner[0];
    }
    JsonObject dispatch(String command,JsonObject data)throws SQLException {
        if(command.equals("completion.objectAnalysis"))operation.deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(60);
        if(tab.connection==null)throw new SQLException("Connect this tab before loading Oracle metadata.");
        if(command.equals("completion.vocabulary")) {
            var words=new JsonArray();String error=null;
            try{read("SELECT keyword FROM v$reserved_words WHERE keyword IS NOT NULL ORDER BY keyword",List.of(),r->words.add(r.getString(1)));}
            catch(SQLException e){if(operation.cancelled)throw e;error="Server keyword catalog unavailable; local reference remains available (Oracle code "+e.getErrorCode()+").";}
            return object("type",command,"profileId",tab.profileId,"version",tab.connection.getMetaData().getDatabaseMajorVersion(),"words",words,"error",error);
        }
        String owner=text(data,"owner","");if(owner.isEmpty())owner=currentSchema();
        String name=text(data,"name",text(data,"tableName","")),type=text(data,"objectType",text(data,"type","TABLE"));
        JsonElement result;
        if(command.equals("completion.definition"))result=definition(owner,name,type,data.has("body")&&data.get("body").getAsBoolean());
        else if(command.equals("completion.objectAnalysis"))result=analysis(owner,name,type);
        else if(command.equals("completion.objectDraftMetadata"))result=draft(owner,name,type);
        else if(command.equals("completion.plscope"))result=plscope(owner,name,type,text(data,"member",name));
        else if(Set.of("completion.metadata","schema.tableDetails","schema.objectDetails").contains(command))result=metadata(owner,name,type);
        else if(command.equals("completion.systemObjects")) {
            var objects=new JsonArray();
            read("SELECT owner,object_name,object_type FROM all_objects WHERE owner='SYS' AND object_type IN ('PACKAGE','FUNCTION','PROCEDURE','TYPE') ORDER BY object_name",List.of(),r->objects.add(object("owner",r.getString(1),"name",r.getString(2),"type",r.getString(3),"columns",List.of())));
            result=objects;
        }else throw new SQLException(command+" is unavailable in the Java preview.");
        if(command.startsWith("schema.")) {
            result.getAsJsonObject().addProperty("key",owner+"."+type+"."+name);
            new SchemaDetails(this,result.getAsJsonObject()).load();
            return object("type",command.equals("schema.tableDetails")?"schema.table":"schema.object","item",result);
        }
        return object("type","completion.reply","epoch",data.has("epoch")?data.get("epoch"):new JsonPrimitive(0),"result",result);
    }
    /** A large database lists hundreds of thousands of names: many rows a round trip, and time enough to send them. */
    private void list(JsonArray objects,String sql)throws SQLException {
        read(sql,List.of(),r->objects.add(object("owner",r.getString(1),"name",r.getString(2),"type",r.getString(3),"key",r.getString(1)+"."+r.getString(3)+"."+r.getString(2),"targetOwner",r.getString(4),"targetName",r.getString(5),"dbLink",r.getString(6),"columns",List.of(),"details",List.of())),LIST_SECONDS,LIST_ROWS);
    }
    /** Below the 120 seconds after which a silent connection counts as lost. */
    private static final int LIST_SECONDS=100,LIST_ROWS=2000;
    /** What an object list is still without. */
    record Names(JsonArray objects,List<String> missing){}
    /** Tables, packages and the like: what is shown first. */
    Names objects()throws SQLException {
        var objects=new JsonArray();
        list(objects,"""
            SELECT owner,object_name,object_type,NULL,NULL,NULL FROM all_objects
            WHERE object_type IN ('TABLE','VIEW','MATERIALIZED VIEW','PACKAGE','PROCEDURE','FUNCTION','TRIGGER','SEQUENCE','INDEX','TYPE')
            AND owner IN (SELECT username FROM all_users WHERE oracle_maintained='N')
            """);
        return timed("objects",new Names(objects,List.of()));
    }
    Names synonymsAndLinks()throws SQLException {
        var objects=new JsonArray();
        list(objects,"""
            SELECT owner,synonym_name,'SYNONYM',table_owner,table_name,db_link FROM all_synonyms
            WHERE owner=USER OR (owner='PUBLIC' AND (db_link IS NOT NULL OR table_owner IN (SELECT username FROM all_users WHERE oracle_maintained='N')))
            """);
        // Suggestions work without these, so a slow or failing read of them does not cost the tables and packages.
        var missing=new ArrayList<String>();
        optional(objects,missing,"database links","SELECT owner,db_link,'DATABASE LINK',NULL,NULL,db_link FROM all_db_links WHERE owner IN (USER,'PUBLIC')");
        return timed("synonyms and links",new Names(objects,missing));
    }
    /** Only the explorer shows these. The first reading after a database start takes longer than all the rest together. */
    Names constraints()throws SQLException {
        var objects=new JsonArray();var missing=new ArrayList<String>();
        optional(objects,missing,"constraints","""
            SELECT owner,constraint_name,'CONSTRAINT',owner,table_name,NULL FROM all_constraints
            WHERE constraint_type IN ('P','R','U','C') AND owner IN (SELECT username FROM all_users WHERE oracle_maintained='N')
            """);
        return timed("constraints",new Names(objects,missing));
    }
    private final long started=System.nanoTime();
    /** Tells which part of a slow list is slow; the log gets counts and times, never names. */
    private Names timed(String part,Names names) {
        DiagnosticLog.info("schema","Object list: "+names.objects.size()+" "+part+(names.missing.isEmpty()?"":" (incomplete)")+" after "+(System.nanoTime()-started)/1_000_000+" ms");
        return names;
    }
    static JsonObject schema(String schema,Names... parts) {
        var sorted=new ArrayList<JsonElement>();var missing=new ArrayList<String>();
        for(var part:parts){sorted.addAll(part.objects.asList());missing.addAll(part.missing);}
        sorted.sort(Comparator.comparing((JsonElement o)->o.getAsJsonObject().get("owner").getAsString()).thenComparing(o->o.getAsJsonObject().get("type").getAsString()).thenComparing(o->o.getAsJsonObject().get("name").getAsString()));
        var ordered=new JsonArray(sorted.size());sorted.forEach(ordered::add);
        return object("type","schema.loaded","schema",schema,"objects",ordered,"message",missing.isEmpty()?null:"Oracle did not list the "+String.join(" and ",missing)+".");
    }
    private void optional(JsonArray objects,List<String> missing,String what,String sql)throws SQLException {
        var found=new JsonArray();
        try{list(found,sql);objects.addAll(found);}
        catch(SQLException e){if(operation.cancelled||tab.connectionLost(e))throw e;missing.add(what);}
    }
    private JsonObject metadata(String originalOwner,String originalName,String originalType)throws SQLException {
        String owner=originalOwner,name=originalName,type=originalType;
        var seen=new HashSet<String>();
        if(type.equals("SYNONYM"))for(int hop=0;hop<8;hop++) {
            if(!seen.add(owner+"."+name))throw new SQLException("Synonym chain contains a cycle.");
            String[] target={null,null,null};read("SELECT table_owner,table_name,db_link FROM all_synonyms WHERE owner=? AND synonym_name=?",List.of(owner,name),r->{target[0]=r.getString(1);target[1]=r.getString(2);target[2]=r.getString(3);});
            if(target[0]==null)break;if(target[2]!=null)throw new SQLException("Remote synonym metadata is unavailable.");
            owner=target[0];name=target[1];
            String[] found={null};read("SELECT object_type FROM all_objects WHERE owner=? AND object_name=? AND object_type IN ('TABLE','VIEW','MATERIALIZED VIEW','PACKAGE','PROCEDURE','FUNCTION','TYPE')",List.of(owner,name),r->found[0]=r.getString(1));
            if(found[0]!=null){type=found[0];break;}
        }
        var columns=new JsonArray();var members=new JsonArray();var foreignKeys=new JsonArray();String[] comment={null};
        if(Set.of("TABLE","VIEW","MATERIALIZED VIEW","SYNONYM").contains(type)) {
            read("""
                SELECT c.column_name,c.data_type,c.nullable,c.data_length,c.char_length,c.char_used,c.data_precision,c.data_scale,m.comments,
                CASE WHEN EXISTS(SELECT 1 FROM all_ind_columns i WHERE i.table_owner=c.owner AND i.table_name=c.table_name AND i.column_name=c.column_name) THEN 1 ELSE 0 END
                FROM all_tab_columns c LEFT JOIN all_col_comments m ON m.owner=c.owner AND m.table_name=c.table_name AND m.column_name=c.column_name
                WHERE c.owner=? AND c.table_name=? ORDER BY c.column_id
                """,List.of(owner,name),r->columns.add(object("name",r.getString(1),"type",r.getString(2),"nullable",r.getString(3).equals("Y"),"length",r.getObject(4),"characterLength",r.getObject(5),"lengthUnit","C".equals(r.getString(6))?"CHAR":"BYTE","precision",r.getObject(7),"scale",r.getObject(8),"comment",r.getString(9),"indexed",r.getInt(10)==1)));
            if(columns.isEmpty())throw new SQLException("No accessible column metadata was found for this object.");
            read("SELECT comments FROM all_tab_comments WHERE owner=? AND table_name=?",List.of(owner,name),r->comment[0]=r.getString(1));
            read("""
                SELECT c.owner,c.table_name,c.constraint_name,cc.column_name,r.owner,r.table_name,rc.column_name,cc.position
                FROM all_constraints c JOIN all_constraints r ON r.owner=c.r_owner AND r.constraint_name=c.r_constraint_name
                JOIN all_cons_columns cc ON cc.owner=c.owner AND cc.constraint_name=c.constraint_name
                JOIN all_cons_columns rc ON rc.owner=r.owner AND rc.constraint_name=r.constraint_name AND rc.position=cc.position
                WHERE c.constraint_type='R' AND c.status='ENABLED' AND ((c.owner=? AND c.table_name=?) OR (r.owner=? AND r.table_name=?))
                ORDER BY c.owner,c.constraint_name,cc.position
                """,List.of(owner,name,owner,name),r->foreignKeys.add(object("owner",r.getString(1),"table",r.getString(2),"name",r.getString(3),"column",r.getString(4),"targetOwner",r.getString(5),"targetTable",r.getString(6),"targetColumn",r.getString(7),"position",r.getInt(8))));
        } else if(Set.of("PACKAGE","PROCEDURE","FUNCTION","TYPE").contains(type)) {
            var routines=new LinkedHashMap<Integer,JsonObject>();
            read("SELECT procedure_name,subprogram_id,overload FROM all_procedures WHERE owner=? AND object_name=? ORDER BY subprogram_id",List.of(owner,name),r->{String routine=r.getString(1);routines.put(r.getInt(2),object("name",routine==null?originalName:routine,"subprogramId",r.getInt(2),"overload",r.getString(3),"returnType",null,"parameters",List.of()));});
            read("SELECT subprogram_id,argument_name,data_type,in_out,defaulted,position FROM all_arguments WHERE owner=? AND (package_name=? OR (package_name IS NULL AND object_name=?)) AND data_level=0 ORDER BY subprogram_id,sequence",List.of(owner,name,name),r->{var routine=routines.get(r.getInt(1));if(routine!=null){if(r.getInt(6)==0)routine.addProperty("returnType",r.getString(3));else routine.getAsJsonArray("parameters").add(object("name",r.getString(2),"type",r.getString(3),"mode",r.getString(4),"optional","Y".equals(r.getString(5)),"position",r.getInt(6)));}});
            routines.values().forEach(members::add);
        }
        var types=new LinkedHashMap<String,JsonObject>();
        if(type.equals("TYPE")) {
            read("SELECT attr_name,attr_type_owner,attr_type_name FROM all_type_attrs WHERE owner=? AND type_name=? ORDER BY attr_no",List.of(owner,name),r->columns.add(object("name",r.getString(1),"type",typeReference(r.getString(2),null,r.getString(3)),"nullable",true,"indexed",false)));
            read("SELECT elem_type_owner,elem_type_name FROM all_coll_types WHERE owner=? AND type_name=?",List.of(owner,name),r->types.put(originalName,object("name",originalName,"kind","collection","fields",List.of(),"elementType",typeReference(r.getString(1),null,r.getString(2)))));
        }
        if(type.equals("PACKAGE"))try {
            read("SELECT type_name,attr_name,attr_type_owner,attr_type_package,attr_type_name FROM all_plsql_type_attrs WHERE owner=? AND package_name=? ORDER BY type_name,attr_no",List.of(owner,name),r->{var record=types.computeIfAbsent(r.getString(1),n->object("name",n,"kind","record","fields",List.of(),"elementType",null));record.getAsJsonArray("fields").add(object("name",r.getString(2),"type",typeReference(r.getString(3),r.getString(4),r.getString(5)),"nullable",true,"indexed",false));});
            read("SELECT type_name,elem_type_owner,elem_type_package,elem_type_name FROM all_plsql_coll_types WHERE owner=? AND package_name=? ORDER BY type_name",List.of(owner,name),r->types.put(r.getString(1),object("name",r.getString(1),"kind","collection","fields",List.of(),"elementType",typeReference(r.getString(2),r.getString(3),r.getString(4)))));
        }catch(SQLException e){if(operation.cancelled||e.getErrorCode()!=942&&e.getErrorCode()!=1031)throw e;comment[0]="Package routines are available; this account cannot read PL/SQL type metadata.";}
        return object("owner",originalOwner,"name",originalName,"type",originalType,"columns",columns,"members",members,"foreignKeys",foreignKeys,"comment",comment[0],"targetOwner",owner,"targetName",name,"types",types.values());
    }
    private static String typeReference(String owner,String packageName,String name) {
        if(owner==null&&packageName==null)return name;var parts=new ArrayList<String>();for(String part:new String[]{owner,packageName,name})if(part!=null&&!part.isBlank())parts.add(part.matches("[A-Z][A-Z0-9_$#]*")?part:"\""+part.replace("\"","\"\"")+"\"");return String.join(".",parts);
    }
    JsonObject editIdentity(JsonObject data)throws SQLException {
        String owner=text(data,"schema","");if(owner.isBlank())owner=currentSchema();String table=text(data,"table","");var columns=new JsonArray();
        read("SELECT k.column_name FROM all_constraints c JOIN all_cons_columns k ON k.owner=c.owner AND k.constraint_name=c.constraint_name WHERE c.owner=? AND c.table_name=? AND c.constraint_type='P' AND c.status='ENABLED' AND c.validated='VALIDATED' ORDER BY k.position",List.of(owner,table),r->columns.add(r.getString(1)));
        JsonObject privileges=null;
        try {
            int[] found={0};read("SELECT COUNT(*) FROM all_objects WHERE owner=? AND object_name=? AND object_type IN ('TABLE','VIEW','MATERIALIZED VIEW')",List.of(owner,table),r->found[0]=r.getInt(1));
            if(found[0]>0){var whole=new HashSet<String>();var updates=new JsonArray();var inserts=new JsonArray();String grantee="(grantee IN (USER,'PUBLIC') OR grantee IN (SELECT role FROM session_roles)) AND privilege IN ('UPDATE','INSERT','DELETE')";
                read("SELECT privilege,CAST(NULL AS VARCHAR2(128)) FROM all_tab_privs WHERE table_schema=? AND table_name=? AND "+grantee+" UNION ALL SELECT privilege,column_name FROM all_col_privs WHERE table_schema=? AND table_name=? AND "+grantee+" UNION ALL SELECT SUBSTR(privilege,1,6),NULL FROM session_privs WHERE privilege IN ('UPDATE ANY TABLE','INSERT ANY TABLE','DELETE ANY TABLE') UNION ALL SELECT p.column_value,NULL FROM TABLE(sys.odcivarchar2list('UPDATE','INSERT','DELETE')) p WHERE ?=USER",List.of(owner,table,owner,table,owner),r->{String privilege=r.getString(1),column=r.getString(2);if(column==null)whole.add(privilege);else if(privilege.equals("UPDATE"))updates.add(column);else if(privilege.equals("INSERT"))inserts.add(column);});
                try{read("SELECT SUBSTR(privilege,1,6) FROM session_schema_privs WHERE schema=? AND privilege IN ('UPDATE ANY TABLE','INSERT ANY TABLE','DELETE ANY TABLE')",List.of(owner),r->whole.add(r.getString(1)));}catch(SQLException e){if(e.getErrorCode()!=942)throw e;}
                privileges=object("update",whole.contains("UPDATE"),"insert",whole.contains("INSERT"),"delete",whole.contains("DELETE"),"updateColumns",updates,"insertColumns",inserts);
            }
        }catch(SQLException e){if(operation.cancelled||tab.connectionLost(e))throw e;}
        return object("type","result.editIdentity","schema",owner,"table",table,"columns",columns,"privileges",privileges);
    }
    private JsonObject draft(String owner,String name,String type)throws SQLException {
        if(!type.equals("TABLE"))throw new SQLException("Writable column metadata is available for tables only.");var columns=new JsonArray();
        read("""
            SELECT c.column_name,c.data_type,c.identity_column,c.virtual_column,
              CASE WHEN EXISTS(SELECT 1 FROM all_constraints p JOIN all_cons_columns k ON k.owner=p.owner AND k.constraint_name=p.constraint_name
                WHERE p.owner=c.owner AND p.table_name=c.table_name AND p.constraint_type='P' AND p.status='ENABLED' AND p.validated='VALIDATED' AND k.column_name=c.column_name) THEN 1 ELSE 0 END,
              c.nullable,c.default_length
            FROM all_tab_cols c WHERE c.owner=? AND c.table_name=? AND c.hidden_column='NO' ORDER BY c.column_id
            """,List.of(owner,name),r->columns.add(object("name",r.getString(1),"type",r.getString(2),"writable",!"YES".equals(r.getString(3))&&!"YES".equals(r.getString(4)),"primaryKey",r.getInt(5)==1,"nullable","Y".equals(r.getString(6)),"hasDefault",r.getObject(7)!=null)));
        return object("owner",owner,"name",name,"columns",columns);
    }
    private JsonObject analysis(String owner,String name,String type)throws SQLException {
        var grants=new JsonArray();var dependencies=new JsonArray();var impact=new JsonArray();boolean[] truncated={false};
        read("SELECT grantee,privilege,grantable,grantor,CAST(NULL AS VARCHAR2(128)) column_name FROM all_tab_privs WHERE table_schema=? AND table_name=? UNION ALL SELECT grantee,privilege,grantable,grantor,column_name FROM all_col_privs WHERE table_schema=? AND table_name=? ORDER BY grantee,privilege,column_name FETCH FIRST 1001 ROWS ONLY",List.of(owner,name,owner,name),r->{if(grants.size()==1000){truncated[0]=true;return;}grants.add(object("grantee",r.getString(1),"privilege",r.getString(2),"grantable","YES".equals(r.getString(3)),"grantor",r.getString(4),"column",r.getString(5)));});
        for(boolean reverse:new boolean[]{false,true}) {
            var target=reverse?impact:dependencies;String sql=reverse?"SELECT owner,name,type,referenced_link_name FROM all_dependencies WHERE referenced_owner=? AND referenced_name=? AND referenced_type=? ORDER BY owner,name,type FETCH FIRST 1001 ROWS ONLY":"SELECT referenced_owner,referenced_name,referenced_type,referenced_link_name FROM all_dependencies WHERE owner=? AND name=? AND type=? ORDER BY referenced_owner,referenced_name,referenced_type FETCH FIRST 1001 ROWS ONLY";
            read(sql,List.of(owner,name,type),r->{if(target.size()==1000){truncated[0]=true;return;}target.add(object("owner",r.getString(1),"name",r.getString(2),"type",r.getString(3),"link",r.getString(4)));});
        }
        String ddl=null,error=null;try{ddl=text(definition(owner,name,type,false),"text",null);}catch(SQLException e){if(operation.cancelled)throw e;error=e.getMessage();}
        return object("owner",owner,"name",name,"type",type,"ddl",ddl,"ddlError",error,"grants",grants,"dependencies",dependencies,"impact",impact,"truncated",truncated[0]);
    }
    private JsonObject plscope(String owner,String name,String type,String member)throws SQLException {
        String[] settings={null};var references=new JsonArray();boolean[] truncated={false};
        read("SELECT plscope_settings FROM all_plsql_object_settings WHERE owner=? AND name=? AND type=?",List.of(owner,name,type),r->settings[0]=r.getString(1));
        read("""
            SELECT owner,object_name,object_type,name,type,usage,line,col FROM all_identifiers
            WHERE signature IN (SELECT signature FROM all_identifiers WHERE owner=? AND object_name=? AND object_type=? AND name=? AND usage IN ('DECLARATION','DEFINITION'))
            ORDER BY owner,object_name,object_type,line,col FETCH FIRST 2001 ROWS ONLY
            """,List.of(owner,name,type,member),r->{if(references.size()==2000){truncated[0]=true;return;}references.add(object("owner",r.getString(1),"objectName",r.getString(2),"objectType",r.getString(3),"name",r.getString(4),"type",r.getString(5),"usage",r.getString(6),"line",r.getInt(7),"column",r.getInt(8)));});
        return object("settings",settings[0],"references",references,"truncated",truncated[0]);
    }
    JsonObject definition(String owner,String name,String type,boolean body)throws SQLException {
        String sourceType=body&&Set.of("PACKAGE","TYPE").contains(type)?type+" BODY":type;
        var source=new StringBuilder();
        if(Set.of("PACKAGE","PROCEDURE","FUNCTION","TRIGGER","TYPE").contains(type))read("SELECT text FROM all_source WHERE owner=? AND name=? AND type=? ORDER BY line",List.of(owner,name,sourceType),r->{source.append(r.getString(1));if(source.length()>4_000_000)throw new SQLException("Source exceeds the navigation limit.");});
        else {
            if(!Set.of("TABLE","VIEW","MATERIALIZED VIEW","SYNONYM","SEQUENCE","INDEX").contains(type))throw new SQLException("Source navigation is unavailable for this object type.");
            read("SELECT DBMS_METADATA.GET_DDL(?,?,?) FROM dual",List.of(type.replace(' ','_'),name,owner),r->{String text=r.getString(1);if(text!=null&&text.length()>4_000_000)throw new SQLException("DDL exceeds the navigation limit.");source.append(text);},60);
        }
        if(source.isEmpty())throw new SQLException("Object source is unavailable or inaccessible.");
        return object("owner",owner,"name",name,"type",sourceType,"text",source.toString());
    }
}
