package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter.CompletionStatus;
import cn.xiaobingkuai123.mcai.adapter.GeminiAdapter;
import org.junit.jupiter.api.Test;
import java.net.http.HttpTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class GeminiContinuationTest {
    private final GeminiAdapter adapter = new GeminiAdapter(5);

    private String payload(String text, String reason, String token, int count) {
        return "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"%s\",\"thoughtSignature\":\"sig\"}]},\"finishReason\":\"%s\"}],\"usageMetadata\":{\"promptTokenCount\":3,\"candidatesTokenCount\":%d,\"totalTokenCount\":%d}%s}"
                .formatted(text, reason, count, count + 3, token == null ? "" : ",\"continuationToken\":\"" + token + "\"");
    }

    @Test void mergesTextAndCumulativeUsageWithoutReplayingDeltas() throws Exception {
        var received = new ArrayList<String>();
        var lifecycle = new RequestLifecycle();
        var result = GeminiContinuation.run(10, 5, lifecycle, () -> true, (token, timeout, listener) -> {
            assertTrue(timeout.toNanos() > 0);
            if (token != null) assertEquals("opaque-id", token);
            String text = token == null ? "first" : "second";
            listener.accept(new AiStreamClient.Delta("", text, AiStreamClient.EventType.FINAL_ANSWER));
            return adapter.parseResponse(payload(text, token == null ? "CONTINUATION" : "STOP",
                    token == null ? "opaque-id" : null, token == null ? 2 : 4));
        }, delta -> received.add(delta.content()));
        assertEquals(List.of("first", "second"), received);
        assertEquals("firstsecond", result.content());
        assertEquals(CompletionStatus.COMPLETED, result.completionStatus());
        assertEquals(4L, result.tokenUsage().outputTokens());
        assertEquals(2, result.contentBlocks().size());
        assertEquals("sig", result.contentBlocks().getLast().signature());
        assertFalse(result.providerMetadataJson().contains("opaque-id"));
    }

    @Test void timeoutRetainsUsageAndPreviouslyGeneratedText() throws Exception {
        var result = GeminiContinuation.run(10, 5, new RequestLifecycle(), () -> true, (token, timeout, listener) -> {
            if (token != null) throw new HttpTimeoutException("timeout");
            return adapter.parseResponse(payload("partial", "CONTINUATION", "next", 2));
        }, null);
        assertEquals(CompletionStatus.INCOMPLETE, result.completionStatus());
        assertEquals("CONTINUATION_TIMEOUT", result.finishReason());
        assertEquals("partial", result.content());
        assertEquals(2L, result.tokenUsage().outputTokens());
    }

    @Test void maxRoundsAndMissingTokenEndAsIncomplete() throws Exception {
        var calls = new AtomicInteger();
        var result = GeminiContinuation.run(10, 5, new RequestLifecycle(), () -> true, (token, timeout, listener) ->
                adapter.parseResponse(payload("p", "CONTINUATION", "token" + calls.incrementAndGet(), 1)), null);
        assertEquals(4, calls.get());
        assertEquals("CONTINUATION_LIMIT", result.finishReason());
        assertEquals("pppp", result.content());
        assertEquals("CONTINUATION_TOKEN_INVALID", GeminiContinuation.run(10, 5, new RequestLifecycle(), () -> true,
                (token, timeout, listener) -> adapter.parseResponse(payload("p", "CONTINUATION", null, 1)), null).finishReason());
    }
}
