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
        b.addProperty("stream", o.streaming());
        if (o.parameters() != null) NativeParameters.merge(b, o.parameters());
        else {
            b.addProperty("max_tokens", o.maxTokens());
            if (o.thinkingEnabled() && o.reasoningEffort() != null) b.addProperty("reasoning_effort", o.reasoningEffort());
        }
        if (o.streaming()) { JsonObject usage = new JsonObject(); usage.addProperty("include_usage", true); b.add("stream_options", usage); }
        return authenticated(HttpRequest.newBuilder().uri(URI.create(ApiUrls.v1(baseUrl, "/chat/completions"))), key).header("Content-Type", "application/json").timeout(Duration.ofSeconds(o.timeoutSeconds())).POST(HttpRequest.BodyPublishers.ofString(b.toString())).build();
    }
    private static HttpRequest.Builder authenticated(HttpRequest.Builder builder,String key) {
        if(key!=null&&!key.isBlank())builder.header("Authorization","Bearer "+key);
        return builder;
    }
    @Override public AdapterResponse parseResponse(String text) throws cn.xiaobingkuai123.mcai.AiStreamClient.ProtocolException {
        return CompletionReasons.chatResponse(text, false);
    }
}
