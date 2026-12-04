package cn.xiaobingkuai123.mcai.adapter;

import cn.xiaobingkuai123.mcai.ProviderResponseMetadata;

import cn.xiaobingkuai123.mcai.ProviderMetadataFilter;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.List;

final class ChatCompletionMessages {
    private ChatCompletionMessages() {}

    static JsonArray build(List<ApiAdapter.Message> messages, String provider, String protocol, boolean thinking) {
        JsonArray result = new JsonArray();
        for (ApiAdapter.Message original : messages) {
            ApiAdapter.Message message = ProviderMetadataFilter.filter(original, provider, protocol);
            JsonObject payload = new JsonObject();
            payload.addProperty("role", message.role());
            payload.addProperty("content", message.content());
            if ("assistant".equals(message.role())) {
                JsonElement metadata = ProviderResponseMetadata.replay(message);
                if (metadata.isJsonObject()) {
                    JsonObject raw = metadata.getAsJsonObject();
                    copy(raw, payload, "content");
                    copy(raw, payload, "refusal");
                    copy(raw, payload, "tool_calls");
                    if (thinking) copy(raw, payload, "reasoning_content");
                }
            }
            result.add(payload);
        }
        return result;
    }

    private static void copy(JsonObject raw, JsonObject payload, String name) {
        if (raw.has(name)) payload.add(name, raw.get(name));
    }
}
