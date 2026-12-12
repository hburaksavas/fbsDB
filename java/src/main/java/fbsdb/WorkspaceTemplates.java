package fbsdb;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import static fbsdb.Contract.*;

final class WorkspaceTemplates {
    static String folderNameError(String name) {
        if(name.isBlank())return "Enter a folder name.";
        if(name.length()>255)return "Use at most 255 characters.";
        if(name.endsWith(".")||name.endsWith(" "))return "Remove the trailing space or period.";
        if(name.chars().anyMatch(c->c<32||"<>:\"/\\|?*".indexOf(c)>=0))return "Remove control characters and these symbols: < > : \" / \\ | ? *";
        String base=name.split("\\.",2)[0].stripTrailing();
        return base.matches("(?i)CON|PRN|AUX|NUL|CONIN\\$|CONOUT\\$|(?:COM|LPT)[1-9¹²³]")
            ?"Windows reserves this device name. Choose another name.":"";
    }
    static void create(Path path,String template,com.google.gson.JsonObject rules)throws IOException {
        if(!Set.of("blank","oracle-package","migrations").contains(template))throw new IOException("Unknown workspace template.");
        path=path.toAbsolutePath().normalize();Files.createDirectory(path);
        if(template.equals("blank"))return;
        // Keep partial output on failure so files added by another process cannot be removed.
        for(String area:List.of("packages","scripts","migrations","tests",".fbsdb"))Files.createDirectory(path.resolve(area));
        rules=rules.deepCopy();rules.add("packagePairs",new com.google.gson.Gson().toJsonTree(List.of(object("specification","packages/{name}.pks","body","packages/{name}.pkb"))));rules.add("testPatterns",new com.google.gson.Gson().toJsonTree(List.of("tests/{name}_test.sql")));
        Files.writeString(path.resolve(".fbsdb/workspace.json"),object("projectRules",rules).toString(),StandardOpenOption.CREATE_NEW);
        var files=new LinkedHashMap<String,String>();
        files.put("scripts/session.sql","-- Review your connection before running. This file is not run on creation.\nSELECT SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA') AS current_schema FROM dual;\n");
        files.put("README.md","# Oracle workspace\n\nGenerated locally; no SQL has been executed and no connection is configured.\n\nUse Project rules to set saved profile references and run defaults.\nReview source comparisons before compiling packages. Tests are drafts and run only on explicit request.\n");
        if(template.equals("oracle-package"))files.put("packages/example_api.pks","CREATE OR REPLACE PACKAGE example_api AS\n  -- A public no-op example. Replace it with your API.\n  PROCEDURE ping;\nEND example_api;\n/\n");
        if(template.equals("oracle-package"))files.put("packages/example_api.pkb","CREATE OR REPLACE PACKAGE BODY example_api AS\n  PROCEDURE ping IS\n  BEGIN\n    NULL;\n  END ping;\nEND example_api;\n/\n");
        if(template.equals("oracle-package"))files.put("tests/example_api_test.sql","-- Example call draft; this is not a configured test framework.\n-- Compile the reviewed specification and body before explicitly running.\nBEGIN\n  example_api.ping;\nEND;\n/\n");
        if(template.equals("migrations"))files.put("migrations/V001__initial.sql","-- Initial migration draft. Add and review schema changes here.\n-- No migration tracking or application is performed by this template.\n");
        for(var entry:files.entrySet())Files.writeString(path.resolve(entry.getKey()),entry.getValue(),StandardOpenOption.CREATE_NEW);
    }
}
