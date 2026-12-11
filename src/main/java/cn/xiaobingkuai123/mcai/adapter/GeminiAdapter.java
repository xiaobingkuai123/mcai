package cn.xiaobingkuai123.mcai.adapter;

import cn.xiaobingkuai123.mcai.ProviderResponseMetadata;

import cn.xiaobingkuai123.mcai.ProviderMetadataFilter;
import com.google.gson.*;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.*;

/** GenerateContent protocol; thought summaries and opaque signatures are separate parts. */
public class GeminiAdapter implements ApiAdapter {
    @Override
    public String protocolId() { return "generate-content"; }

    private final int timeoutSeconds;
    public GeminiAdapter(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }

    @Override public HttpRequest buildRequest(String baseUrl, String key, String model, int max,
            List<Message> messages, boolean thinking) throws Exception {
        return buildRequest(baseUrl, key, model, messages,
                new ApiRequestOptions(.7, 1, max, timeoutSeconds, 0, false, thinking, 4096, "medium"));
    }

    @Override public HttpRequest buildRequest(String baseUrl, String key, String model,
            List<Message> messages, ApiRequestOptions options) {
        return buildRequest(baseUrl, key, model, messages, options, null, Duration.ofSeconds(options.timeoutSeconds()));
    }

    public HttpRequest buildRequest(String baseUrl, String key, String model, List<Message> messages,
            ApiRequestOptions options, String continuationToken, Duration timeout) {
        JsonArray systemParts = new JsonArray();
        JsonArray contents = new JsonArray();
        JsonObject previous = null;
        for (Message original : messages) {
            Message message = original.provider() == null && original.protocol() == null ? original
                    : ProviderMetadataFilter.filter(original, "gemini", protocolId());
            JsonObject part = new JsonObject();
            part.addProperty("text", message.content());
            if ("system".equals(message.role())) {
                systemParts.add(part);
                continue;
            }
            if ("gemini_thought".equals(message.blockType())) part.addProperty("thought", true);
            if (message.signature() != null) part.addProperty("thoughtSignature", message.signature());
            String role = "assistant".equals(message.role()) ? "model" : "user";
            // Preserve part boundaries and signature attachment when replaying a model turn.
            if (previous == null || !"model".equals(role) || !message.blockType().startsWith("gemini_")
                    || !role.equals(previous.get("role").getAsString())) {
                previous = new JsonObject(); previous.addProperty("role", role);
                previous.add("parts", new JsonArray()); contents.add(previous);
            }
            JsonElement raw = ProviderResponseMetadata.replay(message);
            JsonArray requestParts = previous.getAsJsonArray("parts");
            if ("model".equals(role) && ProviderResponseMetadata.hasObjectItems(raw)) {
                requestParts.addAll(raw.getAsJsonArray());
            } else {
                requestParts.add(part);
            }
        }
        JsonObject generation = new JsonObject();
        if (continuationToken == null) generation.addProperty("maxOutputTokens", options.maxTokens());
        generation.addProperty("temperature", options.temperature());
        generation.addProperty("topP", options.topP());
        generation.add("thinkingConfig", thinkingConfig(model, options));
        JsonObject body = new JsonObject();
        if (continuationToken != null) body.addProperty("continuationToken", continuationToken);
        if (options.cachedContent() != null && !options.cachedContent().isBlank()) {
            body.addProperty("cachedContent", options.cachedContent());
            JsonArray current = new JsonArray();
            if (!contents.isEmpty()) current.add(contents.get(contents.size() - 1));
            contents = current;
        } else if (!systemParts.isEmpty()) {
            JsonObject system = new JsonObject();
            system.add("parts", systemParts);
            body.add("systemInstruction", system);
        }
        body.add("contents", contents); body.add("generationConfig", generation);
        String url = baseUrl.replaceAll("/$", "") + "/v1beta/models/"
                + (model.startsWith("models/") ? model.substring(7) : model) + ":generateContent";
        return HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json")
                .header("x-goog-api-key", key).timeout(timeout)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
    }

    static JsonObject thinkingConfig(String model, ApiRequestOptions options) {
        JsonObject config = new JsonObject();
        config.addProperty("includeThoughts", options.includeThoughts());
        var capabilities = ModelCapabilities.gemini(model);
        if (!capabilities.levels().isEmpty()) {
            String level = options.thinkingEnabled()
                    ? ModelCapabilities.normalize(options.reasoningEffort()) : capabilities.minimumLevel();
            if (!capabilities.levels().contains(level)) {
                throw new IllegalArgumentException("Unsupported thinkingLevel '" + level + "' for Gemini model '"
                        + model + "'. Supported values: " + capabilities.levels());
            }
            config.addProperty("thinkingLevel", level);
        } else {
            int budget = options.thinkingEnabled() ? Math.min(options.maxTokens(), options.thinkingBudget()) : 0;
            config.addProperty("thinkingBudget", Math.max(capabilities.minimumBudget(), budget));
        }
        return config;
    }

    /** Keep signatures on their original part; never decode or expose them as display text. */
    public static Message messagePart(JsonObject part) {
        return new Message("assistant", text(part, "text"),
                part.has("thought") && !part.get("thought").isJsonNull() && part.get("thought").getAsBoolean()
                        ? "gemini_thought" : "gemini_text", nullableText(part, "thoughtSignature"));
    }
    private static String nullableText(JsonObject object, String key) {
        return object.has(key) && object.get(key).isJsonPrimitive() ? object.get(key).getAsString() : null;
    }
    private static String text(JsonObject object, String key) {
        String value = nullableText(object, key); return value == null ? "" : value;
    }

    @Override public AdapterResponse parseResponse(String text) throws cn.xiaobingkuai123.mcai.AiStreamClient.ProtocolException {
        try { return parsePayload(text); }
        catch (cn.xiaobingkuai123.mcai.AiStreamClient.ProtocolException e) { throw e; }
        catch (RuntimeException e) { throw new cn.xiaobingkuai123.mcai.AiStreamClient.ProtocolException("Invalid provider response fields", e); }
    }
    private AdapterResponse parsePayload(String text) throws cn.xiaobingkuai123.mcai.AiStreamClient.ProtocolException {
        JsonObject root = CompletionReasons.root(text);
        JsonArray candidates = root.has("candidates") ? CompletionReasons.requiredArray(root,"candidates") : null;
        if (candidates == null || candidates.isEmpty()) {
            if(root.has("promptFeedback")) {
                JsonObject feedback=CompletionReasons.requiredObject(root,"promptFeedback");
                String reason=CompletionReasons.requiredString(feedback,"blockReason");
                return new AdapterResponse(CompletionReasons.optionalString(feedback,"blockReasonMessage"),null,CacheUsageParser.parse(root),null,List.of(),CompletionStatus.BLOCKED,reason,TokenUsageParser.parse(root),null,
                        ProviderResponseMetadata.encode("gemini", protocolId(), root, null, null));
            }
            throw new cn.xiaobingkuai123.mcai.AiStreamClient.ProtocolException("Gemini candidates missing without prompt feedback");
        }
        JsonObject candidate=CompletionReasons.first(candidates);
        String reason=CompletionReasons.requiredString(candidate,"finishReason");
        JsonObject content = candidate.getAsJsonObject("content");
        JsonArray parts = content == null ? null : content.getAsJsonArray("parts");
        StringBuilder answer = new StringBuilder(), thoughts = new StringBuilder();
        List<Message> blocks = new ArrayList<>();
        if (parts != null) for (JsonElement element : parts) {
            Message part = messagePart(element.getAsJsonObject()); blocks.add(part);
            ("gemini_thought".equals(part.blockType()) ? thoughts : answer).append(part.content());
        }
        String continuationToken = nullableText(root, "continuationToken");
        root.remove("continuationToken");
        return new AdapterResponse(answer.toString(), thoughts.isEmpty() ? null : thoughts.toString(), CacheUsageParser.parse(root), null, blocks, CompletionReasons.gemini(reason), reason, TokenUsageParser.parse(root), null, ProviderResponseMetadata.encode("gemini", protocolId(), root, null, parts), continuationToken);
    }
}
