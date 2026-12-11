package fbsdb;

import com.google.gson.*;
import java.nio.file.*;

public final class BridgeFixtures {
    public static void main(String[] args) throws Exception {
        var fixtures = JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonArray();
        for (var item : fixtures) {
            var f = item.getAsJsonObject();
            boolean valid = true;
            try {
                if ("command".equals(f.get("direction").getAsString())) Contract.command(f.getAsJsonObject("message"));
                else Contract.reply(f.getAsJsonObject("message"));
            } catch (IllegalArgumentException e) { valid = false; }
            if (valid != f.get("valid").getAsBoolean()) throw new AssertionError(f.get("name").getAsString());
        }
        System.out.println("Passed " + fixtures.size() + " bridge fixtures.");
    }
}
