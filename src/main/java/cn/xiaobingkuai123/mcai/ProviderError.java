package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import cn.xiaobingkuai123.mcai.adapter.TokenUsageParser;
import com.google.gson.*;
import java.io.ByteArrayOutputStream;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.regex.Pattern;

/** Treat provider diagnostics as untrusted and retain only recognized error fields. */
public record ProviderError(String type, String code, String message, ApiAdapter.TokenUsage usage) {
    static final int LIMIT = 16 * 1024;
    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?i)(\\b(?:authorization|x-api-key|x-goog-api-key|api[-_ ]?key|(?:access|refresh|continuation)[-_ ]?token|token|password|secret)\\b[\\s\"']*[:=]\\s*)(?:bearer\\s+|basic\\s+)?(?:\"[^\"]*\"|'[^']*'|[^\\s,;]+)");
    private static final Pattern BEARER = Pattern.compile("(?i)\\b(?:bearer|basic)\\s+[A-Za-z0-9_.+/=-]+");

    public static ProviderError parse(JsonObject root, HttpRequest request) {
        JsonElement value = root.get("error");
        JsonObject fields = value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
        String message = value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString() : field(fields, "message");
        return new ProviderError(clean(field(fields, "type"), request), clean(field(fields, "code"), request),
                clean(message, request), TokenUsageParser.parse(root));
    }

    static ProviderError parse(String body, HttpRequest request) {
        try {
            JsonElement json = JsonParser.parseString(body);
            if (json.isJsonObject()) return parse(json.getAsJsonObject(), request);
        } catch (RuntimeException ignored) {
            // Truncated and malformed bodies may contain unstructured credentials.
        }
        return new ProviderError(null, null, null, null);
    }

    private static String field(JsonObject fields, String key) {
        JsonElement value = fields.get(key);
        return value != null && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static String clean(String text, HttpRequest request) {
        if (text == null) return null;
        if (request != null) {
            for (String header : List.of("Authorization", "x-api-key", "x-goog-api-key")) {
                for (String credential : request.headers().allValues(header)) {
                    if (!credential.isBlank()) text = text.replace(credential, "[redacted]");
                    int separator = credential.indexOf(' ');
                    if (separator >= 0 && separator < credential.length() - 1)
                        text = text.replace(credential.substring(separator + 1), "[redacted]");
                }
            }
        }
        text = CREDENTIAL.matcher(text).replaceAll("$1[redacted]");
        text = BEARER.matcher(text).replaceAll("[redacted]");
        return text.replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " ");
    }

    String responseBody() {
        JsonObject fields = new JsonObject();
        if (type != null) fields.addProperty("type", type);
        if (code != null) fields.addProperty("code", code);
        if (message != null) fields.addProperty("message", message);
        if (fields.size() == 0) return "";
        JsonObject root = new JsonObject();
        root.add("error", fields);
        return root.toString();
    }

    static HttpResponse.BodySubscriber<String> boundedSubscriber() {
        return new HttpResponse.BodySubscriber<>() {
            private final CompletableFuture<String> result = new CompletableFuture<>();
            private final ByteArrayOutputStream body = new ByteArrayOutputStream();
            private Flow.Subscription subscription;

            @Override public CompletionStage<String> getBody() { return result; }
            @Override public void onSubscribe(Flow.Subscription next) {
                subscription = next;
                next.request(Long.MAX_VALUE);
            }
            @Override public void onNext(List<ByteBuffer> buffers) {
                for (ByteBuffer buffer : buffers) {
                    byte[] bytes = new byte[Math.min(buffer.remaining(), LIMIT + 1 - body.size())];
                    buffer.get(bytes);
                    body.writeBytes(bytes);
                    if (body.size() > LIMIT) {
                        result.complete("");
                        subscription.cancel();
                        return;
                    }
                }
            }
            @Override public void onError(Throwable error) { result.completeExceptionally(error); }
            @Override public void onComplete() { result.complete(body.toString(StandardCharsets.UTF_8)); }
        };
    }
}
