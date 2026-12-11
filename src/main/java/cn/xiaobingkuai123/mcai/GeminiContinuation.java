package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import cn.xiaobingkuai123.mcai.adapter.ApiAdapter.AdapterResponse;
import cn.xiaobingkuai123.mcai.adapter.ApiAdapter.CompletionStatus;
import cn.xiaobingkuai123.mcai.adapter.TokenUsageParser;
import com.google.gson.JsonArray;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class GeminiContinuation {
    private static final int MAX_CONTINUATIONS = 3;

    @FunctionalInterface interface Round {
        AdapterResponse request(String token, Duration remaining, Consumer<AiStreamClient.Delta> listener) throws Exception;
    }

    private GeminiContinuation() {}

    static AdapterResponse run(int maxOutputTokens, int timeoutSeconds, RequestLifecycle lifecycle,
            BooleanSupplier active, Round round, Consumer<AiStreamClient.Delta> listener) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(timeoutSeconds).toNanos();
        StringBuilder answer = new StringBuilder();
        StringBuilder thoughts = new StringBuilder();
        var blocks = new ArrayList<ApiAdapter.Message>();
        var replay = new JsonArray();
        var usedTokens = new HashSet<String>();
        String token = null;
        String reason = "CONTINUATION_LIMIT";
        CompletionStatus status = CompletionStatus.INCOMPLETE;
        ApiAdapter.CacheUsage cache = null;
        ApiAdapter.TokenUsage usage = null;
        for (int i = 0; i <= MAX_CONTINUATIONS; i++) {
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) { reason = "CONTINUATION_TIMEOUT"; break; }
            if (!active.getAsBoolean()) throw new java.util.concurrent.CancellationException("AI request cancelled");
            int roundIndex = i;
            StringBuilder roundAnswer = new StringBuilder();
            StringBuilder roundThoughts = new StringBuilder();
            Consumer<AiStreamClient.Delta> observed = listener == null ? null : delta -> {
                if (delta.content() != null) roundAnswer.append(delta.content());
                if (delta.reasoning() != null) roundThoughts.append(delta.reasoning());
                listener.accept(new AiStreamClient.Delta(delta.reasoning(), delta.content(), delta.type(),
                        delta.segmentId() == null ? null : roundIndex + ":" + delta.segmentId()));
            };
            AdapterResponse response;
            try {
                response = round.request(token, Duration.ofNanos(remaining), observed);
            } catch (InterruptedException | java.util.concurrent.CancellationException cancelled) {
                throw cancelled;
            } catch (Exception failure) {
                if (i == 0) throw failure;
                usage = TokenUsageParser.merge(usage, lifecycle.usage());
                answer.append(roundAnswer);
                thoughts.append(roundThoughts);
                reason = failure instanceof java.net.http.HttpTimeoutException ? "CONTINUATION_TIMEOUT" : "CONTINUATION_FAILED";
                break;
            }
            if (i == 0 && response.completionStatus() != CompletionStatus.CONTINUATION) return response;
            if (response.content() != null) answer.append(response.content());
            if (response.reasoning() != null) thoughts.append(response.reasoning());
            blocks.addAll(response.contentBlocks());
            var raw = ProviderResponseMetadata.replay(new ApiAdapter.Message("assistant", "", "gemini_text", null,
                    "gemini", "generate-content", response.providerMetadataJson()));
            if (raw != null && raw.isJsonArray()) replay.addAll(raw.getAsJsonArray());
            cache = response.cacheUsage() == null ? cache : response.cacheUsage();
            // Gemini continuation usage is treated as a cumulative snapshot, including prompt tokens.
            usage = TokenUsageParser.merge(usage, response.tokenUsage());
            lifecycle.observe(usage);
            if (System.nanoTime() - deadline >= 0) { reason = "CONTINUATION_TIMEOUT"; break; }
            if (usage != null && usage.outputTokens() != null && (usage.outputTokens() > maxOutputTokens
                    || (usage.outputTokens() == maxOutputTokens && response.completionStatus() == CompletionStatus.CONTINUATION))) {
                reason = "CONTINUATION_TOKEN_LIMIT";
                break;
            }
            if (response.completionStatus() != CompletionStatus.CONTINUATION) {
                status = response.completionStatus();
                reason = response.finishReason();
                break;
            }
            token = response.continuationToken();
            if (token == null || token.isBlank() || !usedTokens.add(token)) {
                reason = "CONTINUATION_TOKEN_INVALID";
                break;
            }
        }
        return new AdapterResponse(answer.toString(), thoughts.isEmpty() ? null : thoughts.toString(), cache,
                null, blocks, status, reason, TokenUsageParser.complete(usage, status == CompletionStatus.COMPLETED), null,
                ProviderResponseMetadata.encode("gemini", "generate-content", null, null, replay));
    }
}
