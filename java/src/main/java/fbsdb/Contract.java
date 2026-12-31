package fbsdb;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Contract {
    static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final JsonObject schema;
    static {
        try (var in = Contract.class.getResourceAsStream("/native-bridge.json")) {
            schema = JsonParser.parseReader(new InputStreamReader(Objects.requireNonNull(in), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) { throw new ExceptionInInitializerError(e); }
    }

    static JsonObject object(Object... fields) {
        JsonObject result = new JsonObject();
        for (int i = 0; i < fields.length; i += 2) result.add((String)fields[i], JSON.toJsonTree(fields[i+1]));
        return result;
    }

    /** The same text as toString, without holding it in memory. */
    static void write(JsonElement value, Writer out) throws IOException {
        var writer = new com.google.gson.stream.JsonWriter(out);
        writer.setLenient(true);
        JSON.getAdapter(JsonElement.class).write(writer, value);
        writer.flush();
    }

    static String text(JsonObject data, String key, String fallback) {
        var value = data.get(key);
        return value == null || value.isJsonNull() ? fallback : value.getAsString();
    }

    static String identity(JsonObject message, String key) {
        var value = message.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()
                || value.getAsString().isBlank() || value.getAsString().length() > 250)
            throw new IllegalArgumentException("Invalid " + key);
        return value.getAsString();
    }

    static void command(JsonObject message) {
        identity(message, "id");
        identity(message, "tabId");
        String command = identity(message, "command");
        var def = schema.getAsJsonObject("commands").getAsJsonObject(command);
        if (!"command".equals(text(message,"type","")) || def == null) throw new IllegalArgumentException("Unknown command");
        validate(message.get("payload"), def.getAsJsonObject("payload"), command);
    }

    static void reply(JsonObject message) {
        String type = identity(message, "type");
        var def = schema.getAsJsonObject("replies").getAsJsonObject(type);
        if (def == null) throw new IllegalArgumentException("Unknown reply");
        validate(message, def, type);
        if (message.has("tabId")) identity(message, "tabId");
    }
    static void validateModel(JsonElement value,String model){validate(value,schema.getAsJsonObject("models").getAsJsonObject(model),model);}

    private static void validate(JsonElement value, JsonObject rule, String path) {
        if (rule.has("$ref")) {
            validate(value, schema.getAsJsonObject("models").getAsJsonObject(rule.get("$ref").getAsString()), path);
            return;
        }
        if (value == null) throw new IllegalArgumentException("Missing " + path);
        String kind = value.isJsonNull() ? "null" : value.isJsonObject() ? "object" : value.isJsonArray() ? "array"
                : value.getAsJsonPrimitive().isBoolean() ? "boolean" : value.getAsJsonPrimitive().isNumber() ? "number" : "string";
        var types = rule.get("type");
        if (types != null) {
            List<JsonElement> allowed = types.isJsonArray() ? types.getAsJsonArray().asList() : List.of(types);
            boolean matches = allowed.contains(new JsonPrimitive(kind)) || kind.equals("number")
                    && allowed.contains(new JsonPrimitive("integer")) && value.getAsBigDecimal().stripTrailingZeros().scale() <= 0;
            if (!matches) throw new IllegalArgumentException("Invalid type for " + path);
        }
        if (rule.has("enum") && !rule.getAsJsonArray("enum").contains(value)) throw new IllegalArgumentException("Invalid " + path);
        if (kind.equals("number") && (rule.has("minimum") && value.getAsBigDecimal().compareTo(rule.get("minimum").getAsBigDecimal()) < 0
                || rule.has("maximum") && value.getAsBigDecimal().compareTo(rule.get("maximum").getAsBigDecimal()) > 0))
            throw new IllegalArgumentException("Out of range: " + path);
        if (value.isJsonObject()) {
            var obj = value.getAsJsonObject();
            if (rule.has("required")) for (var key : rule.getAsJsonArray("required"))
                if (!obj.has(key.getAsString())) throw new IllegalArgumentException("Missing " + path + "." + key.getAsString());
            if (rule.has("properties")) rule.getAsJsonObject("properties").entrySet().forEach(field -> {
                if (obj.has(field.getKey())) validate(obj.get(field.getKey()), field.getValue().getAsJsonObject(), path + "." + field.getKey());
            });
        }
        if (value.isJsonArray() && rule.has("items"))
            for (var item : value.getAsJsonArray()) validate(item, rule.getAsJsonObject("items"), path + "[]");
    }
}
