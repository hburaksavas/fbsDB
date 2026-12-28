package fbsdb;

import com.google.gson.*;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;
import static fbsdb.Contract.*;

/** Checks and normalizes project rules before they are written to .fbsdb/workspace.json. */
final class ProjectRules {
    private static final Set<String> SOURCE_TYPES = Set.of("SQL","PACKAGE","PACKAGE BODY","PROCEDURE","FUNCTION","TRIGGER");
    private static final Set<String> BIND_TYPES = Set.of("VARCHAR2","NUMBER","DATE","TIMESTAMP","CLOB","REFCURSOR");
    private static final Set<String> AREAS = Set.of("packages","migrations","scripts","tests");
    private static final Set<Integer> PAGE_SIZES = Set.of(100,500,1000,5000,10000);
    private static final Set<String> STYLES = Set.of("snake","camel","pascal","upper");
    private static final Set<String> GENERATED = Set.of("bin","obj","node_modules");
    private static final Pattern EXTENSION = Pattern.compile("\\.[A-Za-z0-9_]{1,12}");
    private static final Pattern BIND_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,127}");
    private static final Pattern WORD = Pattern.compile("[A-Za-z][A-Za-z0-9]{0,63}");
    private static final Pattern FORBIDDEN = Pattern.compile("[<>:\"|?*\\\\\\p{Cntrl}]");

    private ProjectRules() {}

    static JsonObject validate(JsonObject input) throws IOException {
        Contract.validateModel(input,"ProjectRules");
        var rules = input.deepCopy();
        if (rules.get("version").getAsInt()!=1) throw new IOException("Unsupported project rules version.");
        var associations = rules.getAsJsonArray("associations");
        var pairs = rules.getAsJsonArray("packagePairs");
        var tests = rules.getAsJsonArray("testPatterns");
        if (associations.isEmpty() || associations.size()>32 || pairs.size()>16 || tests.size()>32)
            throw new IOException("Unsupported project rules or too many entries.");

        var extensions = new HashSet<String>();
        boolean sql = false;
        for (var item : associations) {
            var association = item.getAsJsonObject();
            String extension = text(association,"extension",""), type = text(association,"type","");
            if (!EXTENSION.matcher(extension).matches() || !SOURCE_TYPES.contains(type) || !extensions.add(lower(extension)))
                throw new IOException("Use unique extensions and supported Oracle types. Keep .sql associated with SQL.");
            association.addProperty("extension",lower(extension));
            sql |= lower(extension).equals(".sql") && type.equals("SQL");
        }
        if (!sql) throw new IOException("Use unique extensions and supported Oracle types. Keep .sql associated with SQL.");

        for (var item : pairs) {
            var pair = item.getAsJsonObject();
            for (String side : List.of("specification","body")) pair.addProperty(side,sourcePattern(text(pair,side,""),extensions));
        }
        var patterns = new JsonArray();
        var seen = new HashSet<String>();
        for (var item : tests) {
            String pattern = sourcePattern(item.getAsString(),extensions);
            if (seen.add(lower(pattern))) patterns.add(pattern);
        }
        rules.add("testPatterns",patterns);
        if (rules.get("project") instanceof JsonObject project) validateProject(project);
        return rules;
    }

    private static void validateProject(JsonObject project) throws IOException {
        var areas = project.getAsJsonObject("areas");
        var connections = project.getAsJsonArray("connectionIds");
        var variables = project.getAsJsonArray("variables");
        if (!areas.keySet().equals(AREAS) || connections.size()>64 || variables.size()>128)
            throw new IOException("Invalid project areas, connections, variables or run settings.");
        for (String area : AREAS) {
            String path = text(areas,area,"").replace('\\','/');
            if (path.length()>240 || !visibleRelative(path)) throw new IOException("Project areas must be visible relative workspace folders.");
            areas.addProperty(area,path);
        }

        var ids = new HashSet<String>();
        for (var item : connections) {
            String id = item.getAsString();
            if (id.isBlank() || id.length()>250 || id.chars().anyMatch(Character::isISOControl) || !ids.add(lower(id)))
                throw new IOException("Choose unique saved profile IDs and a default from the project connections.");
        }
        String standard = text(project,"defaultConnectionId","");
        if (standard.isEmpty()) project.add("defaultConnectionId",JsonNull.INSTANCE);
        else if (!ids.contains(lower(standard))) throw new IOException("Choose unique saved profile IDs and a default from the project connections.");

        var names = new HashSet<String>();
        for (var item : variables) {
            var variable = item.getAsJsonObject();
            String name = text(variable,"name","").toUpperCase(Locale.ROOT);
            if (!BIND_NAME.matcher(name).matches() || !BIND_TYPES.contains(text(variable,"type","")) || text(variable,"description","").length()>1000 || !names.add(name))
                throw new IOException("Project variables require unique bind names, supported types and descriptions up to 1000 characters. Values are entered at execution.");
            variable.addProperty("name",name);
        }

        var run = project.getAsJsonObject("run");
        int timeout = run.get("timeoutSeconds").getAsInt();
        if (timeout<0 || timeout>86400 || !PAGE_SIZES.contains(run.get("pageSize").getAsInt()))
            throw new IOException("Project run settings have an unsupported timeout or page size.");
        if (project.get("dictionary") instanceof JsonObject dictionary) validateDictionary(dictionary);
    }

    private static void validateDictionary(JsonObject dictionary) throws IOException {
        var terms = dictionary.getAsJsonArray("terms");
        if (!STYLES.contains(text(dictionary,"style","")) || terms.size()>100)
            throw new IOException("Project dictionary needs a supported style and at most 100 terms.");
        var spellings = new HashSet<String>();
        for (var item : terms) {
            var term = item.getAsJsonObject();
            String name = text(term,"name",""), abbreviation = text(term,"abbreviation",""), aliases = text(term,"aliases","");
            if (!WORD.matcher(name).matches() || !WORD.matcher(abbreviation).matches() || aliases.length()>500)
                throw new IOException("Dictionary terms and abbreviations need letters or digits and may be up to 64 characters.");
            var words = Arrays.stream(aliases.split(",")).map(String::strip).filter(word -> !word.isEmpty()).toList();
            if (words.size()>10 || !words.stream().allMatch(word -> WORD.matcher(word).matches()))
                throw new IOException("Use at most 10 comma-separated aliases per dictionary term.");
            var all = new ArrayList<>(List.of(name,abbreviation));
            all.addAll(words);
            for (String word : all) if (!spellings.add(lower(word))) throw new IOException("Dictionary spellings must be unique across terms.");
        }
    }

    private static String sourcePattern(String input,Set<String> extensions) throws IOException {
        String pattern = input.replace('\\','/');
        if (pattern.isBlank() || pattern.length()>240) throw new IOException("Enter a relative source pattern up to 240 characters.");
        int directories = count(pattern,"{directory}");
        if (count(pattern,"{name}")!=1 || directories>1 || directories==1 && !pattern.startsWith("{directory}/"))
            throw new IOException("Patterns require one {name}; optional {directory}/ must appear at the start.");
        String sample = pattern.replace("{name}","example").replace("{directory}","folder");
        int dot = sample.lastIndexOf('.');
        if (!visibleRelative(sample) || sample.contains("{") || sample.contains("}") || dot<=sample.lastIndexOf('/') || !extensions.contains(lower(sample.substring(dot))))
            throw new IOException("Patterns must stay inside visible workspace folders and use an associated extension.");
        return pattern;
    }

    private static boolean visibleRelative(String path) {
        // The split keeps empty parts, so a leading, doubled or trailing slash is refused as well.
        for (String part : path.split("/",-1))
            if (part.isBlank() || part.startsWith(".") || part.endsWith(".") || part.endsWith(" ") || GENERATED.contains(part) || FORBIDDEN.matcher(part).find()) return false;
        return true;
    }

    private static int count(String text,String part) { return (text.length()-text.replace(part,"").length())/part.length(); }
    private static String lower(String text) { return text.toLowerCase(Locale.ROOT); }
}
