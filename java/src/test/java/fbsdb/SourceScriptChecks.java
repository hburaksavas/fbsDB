package fbsdb;

import java.util.*;
import static fbsdb.Contract.*;

public final class SourceScriptChecks {
    private static void require(boolean value,String message){if(!value)throw new AssertionError(message);}
    public static void main(String[] args)throws Exception {
        var target=OracleSqlUnit.target("/* header */ CREATE OR REPLACE NONEDITIONABLE PACKAGE BODY \"Mixed Owner\".\"A\"\"B\" AS END;\n/");require(target.owner().equals("Mixed Owner")&&target.name().equals("A\"B")&&target.type().equals("PACKAGE BODY"),"quoted source identity and editionability");
        target=OracleSqlUnit.target("ALTER TYPE app.t COMPILE BODY");require(target.type().equals("TYPE BODY")&&target.owner().equals("APP"),"ALTER COMPILE BODY identity");
        require(OracleSqlUnit.normalize("SELECT 'semi;' FROM dual; -- tail\n/* more */").equals("SELECT 'semi;' FROM dual  -- tail\n/* more */"),"SQL terminator removed before trailing comments without altering a literal");
        require(OracleSqlUnit.normalize("BEGIN NULL; END;\n/\n").equals("BEGIN NULL; END;"),"block semicolon retained while slash terminator removed");require(OracleSqlUnit.verb("-- lead\n<<block_name>> DECLARE n NUMBER; BEGIN NULL; END;").equals("DECLARE"),"labeled block classification");
        OracleSqlUnit.reviewable("CREATE OR REPLACE PROCEDURE p AS v VARCHAR2(100):=q'[CREATE x;\n/\n]'; BEGIN NULL; END;\n/");
        for(String sql:List.of("SELECT 1 FROM dual","ALTER PROCEDURE p COMPILE","CREATE PROCEDURE p AS BEGIN NULL; END;\n/\nCREATE PROCEDURE q AS BEGIN NULL; END;","CREATE PROCEDURE p AS BEGIN NULL; END; CREATE PROCEDURE q AS BEGIN NULL; END;"))try{OracleSqlUnit.reviewable(sql);throw new AssertionError("Expected single-source review refusal");}catch(java.sql.SQLException expected){}
        for(String sql:List.of("CREATE TABLE t(n NUMBER)","-- lead\nCOMMENT ON TABLE t IS 'x'","ALTER SESSION SET CURRENT_SCHEMA=APP","GRANT SELECT ON t TO PUBLIC"))require(OracleSqlUnit.ddl(sql),"DDL classification");
        var tab=new SqlTab();var reply=tab.sourceReviews;require(!reply.matches("missing","CREATE PROCEDURE p AS BEGIN NULL; END;"),"unknown review capability is refused");require(!tab.script.approve(tab,object("scriptRequestId","late","index",0,"reviewNonce","old","reviewId","old")),"late script approval does not create a pending review");
        System.out.println("Passed source identity/normalization, literal/comment preservation, single-unit review refusal, DDL classification and late-approval checks.");
    }
}
