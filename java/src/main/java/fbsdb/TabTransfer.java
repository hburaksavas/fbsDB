package fbsdb;

import com.google.gson.*;
import java.util.*;
import static fbsdb.Contract.*;

final class TabTransfer {
    static List<String> validate(String from,String tabId,JsonObject payload) {
        var transfer=JsonParser.parseString(payload.get("transfer").getAsString()).getAsJsonObject();
        var ids=new LinkedHashSet<String>();
        ids.add(tabId);
        if(payload.has("tabIds"))for(var id:payload.getAsJsonArray("tabIds"))ids.add(id.getAsString());
        var declared=new ArrayList<String>();
        for(var id:transfer.getAsJsonArray("sessionIds"))declared.add(id.getAsString());
        if(transfer.get("version").getAsInt()!=1||!from.equals(identity(transfer,"from"))||
            ids.size()!=declared.size()||!ids.equals(new HashSet<>(declared)))
            throw new IllegalStateException("Tab ownership does not match the transfer.");
        var documents=new HashSet<String>();
        var owners=new HashSet<String>();
        for(var value:transfer.getAsJsonArray("documents")){
            var document=value.getAsJsonObject();
            String id=identity(document,"id");
            if(!documents.add(id)||!document.get("name").getAsJsonPrimitive().isString())
                throw new IllegalStateException("Invalid document in tab transfer.");
            String origin=text(document,"metadataOriginTabId","");
            owners.add(origin.isEmpty()?id:origin);
        }
        if(!owners.equals(ids)||!documents.contains(identity(transfer,"activeId")))
            throw new IllegalStateException("The transferred documents do not match the selected tabs.");
        for(String key:List.of("sessions","results","metadata"))
            if(!ids.containsAll(transfer.getAsJsonObject(key).keySet()))
                throw new IllegalStateException("Unexpected session data in transfer.");
        return List.copyOf(ids);
    }
}
