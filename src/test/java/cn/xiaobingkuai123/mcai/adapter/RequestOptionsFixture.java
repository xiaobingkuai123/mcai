package cn.xiaobingkuai123.mcai.adapter;
import com.google.gson.*;
public final class RequestOptionsFixture {
    public static ApiRequestOptions options(String protocol, int max, int timeout, int retries, boolean stream,
            boolean thinking, int budget, String effort, String cache, boolean include, String display, boolean title, String nativeJson) {
        if (nativeJson != null) return ApiRequestOptions.nativeRequest(timeout, retries, stream, thinking, cache, title, nativeJson);
        var json = new JsonObject();
        String key = switch(protocol) { case "responses" -> "max_output_tokens"; case "gemini" -> "maxOutputTokens"; default -> "max_tokens"; };
        var controls = json;
        if (protocol.equals("gemini")) { controls = new JsonObject(); json.add("generationConfig", controls); }
        controls.addProperty(key, max);
        if (protocol.equals("deepseek") || protocol.equals("anthropic")) {
            var t = new JsonObject(); t.addProperty("type", thinking ? "enabled" : "disabled");
            if (thinking && protocol.equals("anthropic")) t.addProperty("budget_tokens", budget);
            controls.add("thinking", t);
        }
        if (thinking && effort != null && (protocol.equals("deepseek") || protocol.equals("chat"))) controls.addProperty("reasoning_effort", effort);
        if (protocol.equals("responses") && thinking) {
            var r = new JsonObject(); if(effort != null) r.addProperty("effort", effort); r.addProperty("summary", "auto"); controls.add("reasoning", r);
        }
        if (protocol.equals("gemini")) {
            var t = new JsonObject(); t.addProperty("thinkingBudget", thinking ? budget : 0); t.addProperty("includeThoughts", include); controls.add("thinkingConfig", t);
        }
        return new ApiRequestOptions(timeout, retries, stream, thinking, cache, title, json);
    }
}
