package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.*;
import com.google.gson.*;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ProviderMetadataFilterTest {
    @Test void filtersOnBothProviderAndProtocolWithoutChangingHistory() {
        var message = new ConversationHistory.Message("assistant", "Answer", 200, "thinking", "opaque",
                "openai", "responses", "{\"encrypted_content\":\"opaque\"}");
        var rows = List.of(new ConversationHistory.Message("user", "Question", 100), message);
        var history = ConversationHistory.fromMessages(ConversationHistory.Mode.SLIDING, 10, rows);
        var prompt = history.promptMessages().getLast();
        assertSame(prompt, ProviderMetadataFilter.filter(prompt, "openai", "responses"));
        var expected = new ApiAdapter.Message("assistant", "");
        assertEquals(expected, ProviderMetadataFilter.filter(prompt, "openai", "chat-completions"));
        assertEquals(expected, ProviderMetadataFilter.filter(prompt, "gemini", "responses"));
        assertEquals(expected, ProviderMetadataFilter.filter(prompt, null, null));
        assertEquals(rows, history.persistedMessages());
        assertEquals(message.providerMetadataJson(), prompt.providerMetadataJson());
    }

    @Test void connectionAndModelScopesAreCaseSensitiveAndDoNotLeakThoughts() {
        var original=new ApiAdapter.Message("assistant","private thought","thinking","signature","openai-a@ModelA","responses","{}");
        assertSame(original,ProviderMetadataFilter.filter(original,"openai-a@ModelA","responses"));
        for(String scope:List.of("openai-b@ModelA","openai-a@modela","openai-a@ModelB")) {
            var projected=ProviderMetadataFilter.filter(original,scope,"responses");
            assertEquals("",projected.content());assertNull(projected.signature());assertEquals("{}",projected.providerMetadataJson());
        }
        assertEquals("private thought",original.content());
    }

    @Test void archivesProviderResponsesAndReplaysOnlyMatchingProtocolFields() throws Exception {
        record Case(String provider, ApiAdapter adapter, String model, String json, String replayMarker) {}
        for (var entry : List.of(
                new Case("openai", new OpenAIAdapter(5), "gpt-4o", """
                    {"id":"archive-only","choices":[{"finish_reason":"stop","message":{"content":"wire text"}}]}
                    """, "wire text"),
                new Case("openai", new OpenAIResponsesAdapter(5), "gpt-5", """
                    {"id":"archive-only","status":"completed","output":[{"type":"message","content":[{"type":"output_text","text":"wire text"}]}]}
                    """, "wire text"),
                new Case("anthropic", new AnthropicAdapter(5, "2023-06-01"), "claude-sonnet-4", """
                    {"id":"archive-only","stop_reason":"end_turn","content":[{"type":"text","text":"wire text"}]}
                    """, "wire text"),
                new Case("gemini", new GeminiAdapter(5), "gemini-2.5-flash", """
                    {"responseId":"archive-only","candidates":[{"finishReason":"STOP","content":{"parts":[{"text":"wire text"}]}}]}
                    """, "wire text"))) {
            var original = JsonParser.parseString(entry.json()).getAsJsonObject();
            original.add("vendor_extension", JsonParser.parseString("{\"unknown\":[null,1e100,\"x\"]}"));
            var result = entry.adapter().parseResponse(original.toString());
            var metadata = JsonParser.parseString(result.providerMetadataJson()).getAsJsonObject();
            assertEquals(original, metadata.get("raw_response"));
            assertEquals(entry.provider(), metadata.get("provider").getAsString());
            String protocol = entry.adapter().protocolId();
            assertEquals(protocol, metadata.get("protocol").getAsString());
            assertTrue(metadata.has("replay_payload"));
            var matching = new ApiAdapter.Message("assistant", "fallback text", "text", null, entry.provider(), protocol, metadata.toString());
            String request = request(entry.adapter(), entry.model(), matching);
            assertTrue(request.contains(entry.replayMarker()));
            assertFalse(request.contains("archive-only"));
            assertFalse(request.contains("vendor_extension"));
            for (var message : List.of(
                    new ApiAdapter.Message("assistant", "fallback text", "text", null, entry.provider(), "wrong-protocol", metadata.toString()),
                    new ApiAdapter.Message("assistant", "fallback text", "text", null, "wrong-provider", protocol, metadata.toString()),
                    new ApiAdapter.Message("assistant", "fallback text", "text", null, entry.provider(), protocol, "{"))) {
                String fallback = request(entry.adapter(), entry.model(), message);
                assertTrue(fallback.contains("fallback text"));
                assertFalse(fallback.contains(entry.replayMarker()));
                assertFalse(fallback.contains("archive-only"));
            }
            metadata.addProperty("provider", "wrong-envelope-provider");
            var wrongEnvelope = new ApiAdapter.Message("assistant", "fallback text", "text", null,
                    entry.provider(), protocol, metadata.toString());
            assertTrue(request(entry.adapter(), entry.model(), wrongEnvelope).contains("fallback text"));
        }
    }

    private static String request(ApiAdapter adapter, String model, ApiAdapter.Message message) throws Exception {
        return BatchFixRegressionTest.body(adapter.buildRequest("http://localhost", "key", model, List.of(new ApiAdapter.Message("user", "Question"), message), cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("chat", 100, 5, 0, false, false, 4096, "medium", null, false, "none", false, null)));
    }
}
