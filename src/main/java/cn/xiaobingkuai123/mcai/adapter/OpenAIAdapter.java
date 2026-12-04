package cn.xiaobingkuai123.mcai.adapter;
import com.google.gson.*;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;

public class OpenAIAdapter implements ApiAdapter {
    @Override
    public String protocolId() { return "chat-completions"; }

    private final int timeoutSeconds;
    public OpenAIAdapter(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
    @Override public HttpRequest buildRequest(String baseUrl, String key, String model, int max, List<Message> messages, boolean thinking) throws Exception {
        return buildRequest(baseUrl, key, model, messages, new ApiRequestOptions(0.7, 1.0, max, timeoutSeconds, 0, false, thinking, 4096, "medium"));
    }
    @Override public HttpRequest buildRequest(String baseUrl, String key, String model, List<Message> messages, ApiRequestOptions o) {
        JsonArray a = ChatCompletionMessages.build(messages, "openai", protocolId(), o.thinkingEnabled());
        JsonObject b = new JsonObject(); b.addProperty("model", model); b.add("messages", a);
        String family = model.toLowerCase(java.util.Locale.ROOT);
        boolean reasoningModel = family.matches("o[1-9](?:-.*)?") || family.startsWith("gpt-5");
        boolean reasoning = reasoningModel || o.thinkingEnabled();
        b.addProperty(reasoning ? "max_completion_tokens" : "max_tokens", o.maxTokens());
        b.addProperty("stream", o.streaming());
        if (o.thinkingEnabled()) b.addProperty("reasoning_effort", o.reasoningEffort()); else if (!reasoningModel) { b.addProperty("temperature", o.temperature()); b.addProperty("top_p", o.topP()); }
        if (o.streaming()) { JsonObject usage = new JsonObject(); usage.addProperty("include_usage", true); b.add("stream_options", usage); }
        return HttpRequest.newBuilder().uri(URI.create(ApiUrls.v1(baseUrl, "/chat/completions"))).header("Content-Type", "application/json").header("Authorization", "Bearer " + key).timeout(Duration.ofSeconds(o.timeoutSeconds())).POST(HttpRequest.BodyPublishers.ofString(b.toString())).build();
    }
    @Override public AdapterResponse parseResponse(String text) throws cn.xiaobingkuai123.mcai.AiStreamClient.ProtocolException {
        return CompletionReasons.chatResponse(text, false);
    }
}
