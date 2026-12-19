package cn.xiaobingkuai123.mcai.adapter;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Objects;

/** Transport controls are independent of the protocol's native JSON parameters. */
public record ApiRequestOptions(int timeoutSeconds, int maxRetries, boolean streaming,
        boolean thinkingEnabled, String cachedContent, boolean titleEnabled, JsonObject nativeParameters) {
    public ApiRequestOptions {
        nativeParameters = Objects.requireNonNull(nativeParameters, "nativeParameters").deepCopy();
    }
    public static ApiRequestOptions nativeRequest(int timeout, int retries, boolean streaming,
            boolean thinking, String cache, boolean title, String json) {
        return new ApiRequestOptions(timeout, retries, streaming, thinking, cache, title,
                JsonParser.parseString(Objects.requireNonNull(json, "native parameters")).getAsJsonObject());
    }
    public JsonObject parameters() { return nativeParameters.deepCopy(); }
    @Override public JsonObject nativeParameters() { return parameters(); }
    public ApiRequestOptions withCachedContent(String resource) {
        return new ApiRequestOptions(timeoutSeconds, maxRetries, streaming, thinkingEnabled, resource, titleEnabled, nativeParameters);
    }
    public int maxTokens() {
        var json = nativeParameters;
        if (json.has("generationConfig")) json = json.getAsJsonObject("generationConfig");
        for (String key : java.util.List.of("maxOutputTokens", "max_output_tokens", "max_completion_tokens", "max_tokens"))
            if (json.has(key)) return json.get(key).getAsInt();
        return 32768;
    }
}
