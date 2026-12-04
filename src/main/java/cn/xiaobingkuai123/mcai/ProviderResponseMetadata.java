package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import com.google.gson.*;

public final class ProviderResponseMetadata {
    private ProviderResponseMetadata() {}

    public static String encode(String provider, String protocol, JsonObject response,
                                JsonArray events, JsonElement replay) {
        JsonObject metadata = new JsonObject();
        metadata.addProperty("provider", provider);
        metadata.addProperty("protocol", protocol);
        if (response != null) metadata.add("raw_response", response);
        if (events != null) metadata.add("raw_events", events);
        if (replay != null) metadata.add("replay_payload", replay);
        return metadata.toString();
    }

    public static JsonElement replay(ApiAdapter.Message message) {
        try {
            JsonElement value = JsonParser.parseString(message.providerMetadataJson());
            if (!value.isJsonObject()) return value;
            JsonObject metadata = value.getAsJsonObject();
            if (!metadata.has("raw_response") && !metadata.has("raw_events")
                    && !metadata.has("replay_payload") && !metadata.has("protocol")) return value;
            if (!matches(metadata.get("provider"), message.provider())
                    || !matches(metadata.get("protocol"), message.protocol())) return JsonNull.INSTANCE;
            JsonElement replay = metadata.get("replay_payload");
            return replay == null ? JsonNull.INSTANCE : replay;
        } catch (RuntimeException invalidMetadata) {
            return JsonNull.INSTANCE;
        }
    }

    public static boolean hasObjectItems(JsonElement replay) {
        if (!(replay instanceof JsonArray items) || items.isEmpty()) return false;
        for (JsonElement item : items) if (!item.isJsonObject()) return false;
        return true;
    }

    private static boolean matches(JsonElement value, String expected) {
        return value instanceof JsonPrimitive primitive && primitive.isString()
                && primitive.getAsString().equalsIgnoreCase(expected);
    }
}
