package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import com.google.gson.*;

public final class ProviderResponseMetadata {
    public static final int MAX_BYTES = 1024 * 1024;

    private ProviderResponseMetadata() {}

    public static String encode(String provider, String protocol, JsonObject response,
                                JsonArray events, JsonElement replay) {
        return encode(provider, protocol, response, events, replay, false);
    }

    static String encode(String provider, String protocol, JsonObject response,
                         JsonArray events, JsonElement replay, boolean rawTruncated) {
        JsonObject metadata = new JsonObject();
        metadata.addProperty("provider", provider);
        metadata.addProperty("protocol", protocol);
        if (replay != null) metadata.add("replay_payload", replay);
        requireWithinLimit(metadata.toString());
        if (rawTruncated) metadata.addProperty("truncated", true);
        if (!rawTruncated && response != null) metadata.add("raw_response", response);
        if (!rawTruncated && events != null) metadata.add("raw_events", events);
        String encoded = metadata.toString();
        if (fits(encoded)) return encoded;

        // Raw diagnostics are optional. Drop them together so a partial capture cannot look complete.
        metadata.remove("raw_response");
        metadata.remove("raw_events");
        metadata.addProperty("truncated", true);
        encoded = metadata.toString();
        requireWithinLimit(encoded);
        return encoded;
    }

    static void requireWithinLimit(String encoded) {
        if (encoded != null && !fits(encoded)) {
            throw new IllegalArgumentException("Provider response metadata exceeds " + MAX_BYTES + " UTF-8 bytes");
        }
    }

    private static boolean fits(String encoded) {
        return encoded.length() <= MAX_BYTES
                && encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_BYTES;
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
