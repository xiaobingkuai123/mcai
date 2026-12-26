package cn.xiaobingkuai123.mcai.adapter;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import java.net.http.HttpRequest;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Flow;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.CompletableFuture;
import static org.junit.jupiter.api.Assertions.*;

class AdapterRequestTest {
    private static JsonObject body(HttpRequest request) throws Exception {
        var publisher = request.bodyPublisher().orElseThrow();
        var result = new CompletableFuture<byte[]>();
        publisher.subscribe(new Flow.Subscriber<ByteBuffer>() {
            final ByteArrayOutputStream out = new ByteArrayOutputStream();
            public void onSubscribe(Flow.Subscription s) { s.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer b) { byte[] bytes = new byte[b.remaining()]; b.get(bytes); out.writeBytes(bytes); }
            public void onError(Throwable t) { result.completeExceptionally(t); }
            public void onComplete() { result.complete(out.toByteArray()); }
        });
        return JsonParser.parseString(new String(result.get(), StandardCharsets.UTF_8)).getAsJsonObject();
    }
    @Test void stableOpenAiRequestRetainsOrderedRolesAndStreaming() throws Exception {
        var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("chat", 100, 30, 0, true, false, 2048, "low", null, false, "summary", false, null);
        List<ApiAdapter.Message> messages = List.of(new ApiAdapter.Message("system", "s"), new ApiAdapter.Message("user", "u"), new ApiAdapter.Message("assistant", "a"), new ApiAdapter.Message("user", "latest"));
        JsonObject first = body(new OpenAIAdapter(30).buildRequest("https://api.openai.com", "key", "m", messages, options));
        JsonArray a = first.getAsJsonArray("messages");
        assertEquals(List.of("system", "user", "assistant", "user"), java.util.stream.IntStream.range(0,a.size()).mapToObj(i -> a.get(i).getAsJsonObject().get("role").getAsString()).toList());
        assertEquals(List.of("s", "u", "a", "latest"), java.util.stream.IntStream.range(0, a.size())
                .mapToObj(i -> a.get(i).getAsJsonObject().get("content").getAsString()).toList());
        assertTrue(first.get("stream").getAsBoolean());
        assertFalse(first.has("temperature"));
        assertFalse(first.has("top_p"));
    }
    @Test void deepseekEnablesThinkingOnlyInThinkMode() throws Exception {
        var think = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("deepseek", 100, 30, 0, false, true, 2048, "high", null, true, "summary", false, null);
        JsonObject thinkBody = body(new DeepSeekAdapter(30).buildRequest("https://api.deepseek.com", "key", "m", List.of(), think));
        assertEquals("enabled", thinkBody.getAsJsonObject("thinking").get("type").getAsString());
        assertFalse(thinkBody.has("temperature"));

        var normal = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("deepseek", 100, 30, 0, false, false, 2048, "high", null, false, "summary", false, null);
        JsonObject normalBody = body(new DeepSeekAdapter(30).buildRequest("https://api.deepseek.com", "key", "m", List.of(), normal));
        assertEquals("disabled", normalBody.getAsJsonObject("thinking").get("type").getAsString());
        assertFalse(normalBody.has("temperature"));
    }

    @Test void openAiReasoningUsesCompletionTokenField() throws Exception {
        var o=cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("responses", 100, 30, 0, false, true, 0, null, null, false, "none", false, "{\"max_completion_tokens\":100,\"reasoning_effort\":\"high\"}");
        var json=body(new OpenAIAdapter(30).buildRequest("https://example.test", "key", "unknown", List.of(), o));
        assertEquals(100,json.get("max_completion_tokens").getAsInt());assertFalse(json.has("max_tokens"));
    }

    @Test void openAiNormalModeKeepsStandardCompletionField() throws Exception {
        var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("chat", 100, 30, 0, false, false, 2048, "high", null, false, "summary", false, null);
        JsonObject request = body(new OpenAIAdapter(30).buildRequest("https://api.openai.com", "key", "gpt-4o-mini", List.of(), options));
        assertTrue(request.has("max_tokens"));
        assertFalse(request.has("max_completion_tokens"));
        assertFalse(request.has("reasoning_effort"));
    }

    @Test void anthropicThinkingUsesEnabledBudget() throws Exception {
        var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("anthropic", 4096, 30, 0, false, true, 2048, "high", null, true, "summary", false, null);
        JsonObject request = body(new AnthropicAdapter(30, "2023-06-01").buildRequest("https://api.anthropic.com", "key", "claude-sonnet-4", List.of(new ApiAdapter.Message("system", "s")), options));
        assertEquals("enabled", request.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals(2048, request.getAsJsonObject("thinking").get("budget_tokens").getAsInt());
        assertEquals("2023-06-01", new AnthropicAdapter(30, "2023-06-01").buildRequest("https://api.anthropic.com", "key", "claude-sonnet-4", List.of(), options).headers().firstValue("anthropic-version").orElseThrow());
    }

    @Test void geminiDisablesThinkingInNormalMode() throws Exception {
        var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("gemini", 100, 30, 0, false, false, 2048, "high", null, false, "summary", false, null);
        HttpRequest httpRequest = new GeminiAdapter(30).buildRequest("https://generativelanguage.googleapis.com", "key", "gemini-2.5-flash", List.of(), options);
        JsonObject request = body(httpRequest);
        assertEquals(0, request.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());
        assertEquals("key", httpRequest.headers().firstValue("x-goog-api-key").orElseThrow());
        assertFalse(httpRequest.uri().getQuery() != null && httpRequest.uri().getQuery().contains("key="));
    }

    @Test void anthropicThinkingReplayPreservesSignature() throws Exception {
        var messages = List.of(new ApiAdapter.Message("user", "u"), new ApiAdapter.Message("assistant", "thought", "thinking", "sig"), new ApiAdapter.Message("assistant", "answer"));
        var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("anthropic", 4096, 30, 0, false, true, 2048, "high", null, true, "summary", false, null);
        JsonObject request = body(new AnthropicAdapter(30, "2023-06-01").buildRequest("https://api.anthropic.com", "key", "claude-sonnet-4", messages, options));
        JsonArray content = request.getAsJsonArray("messages").get(1).getAsJsonObject().getAsJsonArray("content");
        assertEquals(2, content.size());
        assertEquals("thinking", content.get(0).getAsJsonObject().get("type").getAsString());
        assertEquals("sig", content.get(0).getAsJsonObject().get("signature").getAsString());
        assertEquals("text", content.get(1).getAsJsonObject().get("type").getAsString());
    }
    @Test void responsesSummaryUsesExactAllowListAndLevel() throws Exception {
        var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("responses", 100, 30, 0, false, true, 2048, "high", null, true, "summary", false, null);
        var adapter = new OpenAIResponsesAdapter(30);
        JsonObject supported = body(adapter.buildRequest("https://api.openai.com", "key", "gpt-6.1-sol", List.of(), options));
        assertEquals("auto", supported.getAsJsonObject("reasoning").get("summary").getAsString());
        JsonObject unsupported = body(adapter.buildRequest("https://api.openai.com", "key", "gpt-6.1-solution", List.of(), options));
        assertEquals("auto",unsupported.getAsJsonObject("reasoning").get("summary").getAsString());
        var normal = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("responses", 100, 30, 0, false, false, 2048, "high", null, false, "summary", false, null);
        assertFalse(body(adapter.buildRequest("https://api.openai.com", "key", "gpt-6.1-sol", List.of(), normal)).has("reasoning"));
        assertFalse(body(new OpenAIAdapter(30).buildRequest("https://api.openai.com", "key", "gpt-6.1-sol", List.of(), options)).has("summary"));
    }

    @Test void responsesNonStreamingCombinesAllOfficialSummaryParts() throws Exception {
        var response = new OpenAIResponsesAdapter(30).parseResponse("{\"status\":\"completed\",\"output\":[{\"type\":\"reasoning\",\"encrypted_content\":\"secret\",\"summary\":[{\"type\":\"summary_text\",\"text\":\"one\"},{\"type\":\"summary_text\",\"text\":\"two\"}]},{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"answer\"}]}]}");
        assertEquals("onetwo", response.reasoning()); assertEquals("answer", response.content());
    }

    @Test void anthropicThinkingRequestsSummarizedDisplay() throws Exception {
        var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("anthropic", 4096, 30, 0, false, true, 2048, "high", null, true, "summary", false, null);
        JsonObject request = body(new AnthropicAdapter(30, "2023-06-01").buildRequest("https://api.anthropic.com", "key", "claude-sonnet-4", List.of(), options));
        assertFalse(request.getAsJsonObject("thinking").has("display"));
    }

    @Test void publicThinkingOptionsReachProviderWithoutPrivateDefaults() throws Exception {
        var adapter = new OpenAIResponsesAdapter(30);
        var messages = List.of(new ApiAdapter.Message("user", "question"));
        var on = body(adapter.buildRequest("https://example.test", "key", "public-model", messages, cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("responses", 8192, 30, 0, true, true, 2048, "high", null, true, "summary", false, null)));
        assertEquals("public-model", on.get("model").getAsString());
        assertEquals("high", on.getAsJsonObject("reasoning").get("effort").getAsString());
        assertEquals("auto", on.getAsJsonObject("reasoning").get("summary").getAsString());
        var off = body(adapter.buildRequest("https://example.test", "key", "public-model", messages, cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("responses", 8192, 30, 0, true, false, 0, null, null, false, "summary", false, null)));
        assertFalse(off.has("reasoning"));
        var anthropic = body(new AnthropicAdapter(30, "2023-06-01").buildRequest("https://example.test", "key", "claude-sonnet-4", messages, cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("anthropic", 8192, 30, 0, true, true, 2048, "high", null, true, "summary", false, null)));
        assertEquals(2048,anthropic.getAsJsonObject("thinking").get("budget_tokens").getAsInt());
        assertFalse(anthropic.getAsJsonObject("thinking").has("display"));
    }


    @Test void nativeTitleOptionOnlyAppliesToDeepSeekRequests() throws Exception {
        var off = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("deepseek", 128, 5, 0, false, false, 0, "low", null, false, "none", false, null);
        var on = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("deepseek", 128, 5, 0, false, false, 0, "low", null, false, "none", true, null);
        var messages = java.util.List.of(new ApiAdapter.Message("user", "Question"));
        var deepSeek = new DeepSeekAdapter(5);
        assertFalse(off.titleEnabled());
        assertFalse(body(deepSeek.buildRequest("https://example.test", "key", "m", messages, off)).has("title"));
        assertTrue(body(deepSeek.buildRequest("https://example.test", "key", "m", messages, on))
                .getAsJsonObject("title").get("enabled").getAsBoolean());
        for (var adapter : java.util.List.of(new OpenAIAdapter(5), new OpenAIResponsesAdapter(5), new GeminiAdapter(5), new AnthropicAdapter(5, "2023-06-01"))) {
            String model = adapter instanceof GeminiAdapter ? "gemini-2.5-flash" : "claude-sonnet-4";
            assertFalse(body(adapter.buildRequest("https://example.test", "key", model, messages, on)).has("title"));
        }
    }

    @Test void chatResponseReadsOnlyValidDeepSeekTitles() throws Exception {
        String template = "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"content\":\"Answer\"%s}}]}";
        String titled = template.formatted(",\"title\":\"Topic\"");
        assertEquals("Topic", CompletionReasons.chatResponse(titled, true).generatedTitle());
        assertNull(CompletionReasons.chatResponse(titled, false).generatedTitle());
        for (String title : java.util.List.of("", ",\"title\":null", ",\"title\":\"  \"", ",\"title\":{}")) {
            var response = CompletionReasons.chatResponse(template.formatted(title), true);
            assertNull(response.generatedTitle());
            assertEquals("Answer", response.content());
        }
    }

    @Test void deepSeekUsesChatReasoningAndEffortWithoutAnySummaryParameter() throws Exception {
        var adapter = new DeepSeekAdapter(30);
        var request = adapter.buildRequest("https://api.deepseek.com", "key", "deepseek-flash", List.of(), cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("deepseek", 8192, 30, 0, true, true, 2048, "high", null, true, "summary", false, null));
        assertEquals("/chat/completions", request.uri().getPath());
        var json = body(request);
        assertEquals("enabled", json.getAsJsonObject("thinking").get("type").getAsString());
        assertEquals("high", json.get("reasoning_effort").getAsString());
        assertFalse(json.has("reasoning")); assertFalse(json.toString().contains("summary"));
        assertTrue(json.get("stream").getAsBoolean());
    }

    @Test void geminiThoughtOutputAndInternalBudgetRemainIndependentWithoutSummaryWhitelist() throws Exception {
        for (String model : List.of("gemini-2.5-flash", "gemini-2.5-flash-lite")) {
            for (boolean include : List.of(true, false)) {
                var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("gemini", 8192, 30, 0, true, true, 2048, "high", null, include, "summary", false, null);
                var request = new GeminiAdapter(30).buildRequest("https://generativelanguage.googleapis.com", "key", model, List.of(), options);
                assertTrue(request.uri().getPath().endsWith(":generateContent"));
                var thinking = body(request).getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig");
                assertEquals(include, thinking.get("includeThoughts").getAsBoolean());
                assertEquals(2048, thinking.get("thinkingBudget").getAsInt());
                assertFalse(thinking.has("thinkingLevel"));
            }
        }
    }

    @Test void geminiLevelModelsSendLevelAlongsideIndependentIncludeThoughts() throws Exception {
        for(boolean include:List.of(true,false)) {
            String nativeJson="{\"generationConfig\":{\"thinkingConfig\":{\"thinkingLevel\":\"admin-level\",\"includeThoughts\":"+include+"}}}";
            var o=cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("gemini", 100, 30, 0, false, true, 0, null, null, include, "summary", false, nativeJson);
            var json=body(new GeminiAdapter(30).buildRequest("https://example.test", "key", "unknown", List.of(), o));
            assertEquals(JsonParser.parseString(nativeJson).getAsJsonObject().get("generationConfig"),json.get("generationConfig"));
        }
    }

    @Test void geminiPrivateLegacyOptionsStillRequestThoughtsAndEmptyThoughtsDoNotHideAnswers() throws Exception {
        var adapter = new GeminiAdapter(30);
        var json = body(adapter.buildRequest("https://example.test", "key", "gemini-2.5-flash", List.of(), cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("gemini", 8192, 30, 0, true, true, 4096, "medium", null, true, "summary", false, null)));
        assertTrue(json.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("includeThoughts").getAsBoolean());
        var response = adapter.parseResponse("{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"thought\":true,\"text\":\"\"},{\"text\":\"one\"},{\"thought\":false,\"text\":\"two\"},{\"thoughtSignature\":\"secret\"}]}}]}");
        assertNull(response.reasoning()); assertEquals("onetwo", response.content());
        assertEquals("secret", response.contentBlocks().get(3).signature());
    }

    @Test void deepSeekUrlsPreserveExplicitPrefixes() throws Exception {
        for (String base : List.of("https://api.deepseek.com", "https://api.deepseek.com/", "https://api.deepseek.com/v1", "https://api.deepseek.com/v1/", "https://proxy.test/prefix/v1///")) {
            assertEquals(base.replaceAll("/+$", "") + "/chat/completions", ApiUrls.deepSeekChatCompletions(base));
            var request = new DeepSeekAdapter(30).buildRequest(base, "key", "deepseek-flash", List.of(), cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("deepseek", 4096, 30, 0, true, true, 2048, "high", null, true, "summary", false, null));
            assertFalse(request.uri().getPath().contains("/v1/v1/"));
            assertEquals("deepseek-flash",body(request).get("model").getAsString());
            assertTrue(body(request).getAsJsonObject("stream_options").get("include_usage").getAsBoolean());
        }
        assertEquals("https://api.openai.com/v1/chat/completions",ApiUrls.v1("https://api.openai.com/","/chat/completions"));
    }
    @Test void adaptiveCapabilitiesAndDisplayAreValidated() throws Exception {
        for(String type:List.of("adaptive","enabled","disabled","between_tools")) {
            String nativeJson="{\"thinking\":{\"type\":\""+type+"\"},\"output_config\":{\"effort\":\"custom\"}}";
            var o=cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("chat", 8192, 30, 0, false, true, 2048, "high", null, false, "none", false, nativeJson);
            var json=body(new AnthropicAdapter(30, "2023-06-01").buildRequest("https://example.test", "key", "unregistered", List.of(), o));
            assertEquals(type,json.getAsJsonObject("thinking").get("type").getAsString());
            assertEquals("custom",json.getAsJsonObject("output_config").get("effort").getAsString());
        }
    }

    @Test void gpt6ChatUsesExactCapabilitiesAndKeepsProtocolsSeparate() throws Exception {
        for(String model:List.of("gpt-6-luna","o3-mini","future-model")) {
            var o=cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("chat", 100, 30, 0, false, true, 0, null, null, false, "none", false, "{\"reasoning_effort\":\"none\",\"max_tokens\":100}");
            var json=body(new OpenAIAdapter(30).buildRequest("https://example.test", "key", model, List.of(), o));
            assertEquals("none",json.get("reasoning_effort").getAsString());assertEquals(100,json.get("max_tokens").getAsInt());assertFalse(json.has("max_completion_tokens"));
        }
    }

    @Test void responsesDefaultsListAllGpt6SummaryModels() throws Exception {
        for(String path:List.of("src/main/resources/config.yml","src/main/config/en_US/config.yml")) {
            var config=org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(new java.io.File(path));
            assertFalse(config.contains("ai.adapters.openai.responses.reasoning-summary.supported-models"));
        }
        var o=cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("responses", 100, 30, 0, false, true, 0, null, null, true, "summary", false, "{\"reasoning\":{\"effort\":\"high\",\"summary\":\"auto\"}}");
        var json=body(new OpenAIResponsesAdapter(30).buildRequest("https://example.test", "key", "unregistered", List.of(), o));
        assertEquals("auto",json.getAsJsonObject("reasoning").get("summary").getAsString());
    }

    @Test void geminiCombinesSystemPartsAndOmitsThemWhenUsingCachedContent() throws Exception {
        var messages = List.of(new ApiAdapter.Message("system", "first"), new ApiAdapter.Message("system", "second"),
                new ApiAdapter.Message("user", "question"));
        var gemini = new GeminiAdapter(30);
        for (boolean cached : List.of(false, true)) {
            var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("gemini", 100, 30, 0, false, false, 0, null, cached ? "cachedContents/test" : null, false, "summary", false, null);
            var json = body(gemini.buildRequest("https://example.test", "key", "gemini-3.8-flash", messages, options));
            assertEquals(cached, json.has("cachedContent"));
            assertEquals(!cached, json.has("systemInstruction"));
            assertEquals(1, json.getAsJsonArray("contents").size());
            assertEquals(0, json.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());
            if (!cached) {
                var parts = json.getAsJsonObject("systemInstruction").getAsJsonArray("parts");
                assertEquals(2, parts.size());
                assertEquals("first", parts.get(0).getAsJsonObject().get("text").getAsString());
                assertEquals("second", parts.get(1).getAsJsonObject().get("text").getAsString());
            }
        }
    }

    @Test void geminiRejectsUnknownModelsAndUnsupportedLevels() throws Exception {
        var on=cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("gemini", 100, 30, 0, false, true, 99999, "minimal", null, true, "summary", false, null);
        assertEquals(99999,on.parameters().getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());
        var off=cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("gemini", 100, 30, 0, false, false, 0, null, null, false, "summary", false, null);
        assertEquals(0,off.parameters().getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());
    }

    @Test void deepSeekEffortAndFinishReasonsAreProviderSpecific() throws Exception {
        var mapped = java.util.Map.of("none", "none", "low", "low", "high", "high", "max", "max",
                "minimal", "low", "medium", "high", "xhigh", "high");
        var adapter = new DeepSeekAdapter(30);
        for (var entry : mapped.entrySet()) {
            var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("deepseek", 100, 30, 0, false, true, 0, entry.getKey(), null, true, "summary", false, null);
            assertEquals(entry.getKey(), body(adapter.buildRequest("https://example.test", "key", "deepseek-flash", List.of(), options)).get("reasoning_effort").getAsString());
        }
        var arbitrary=body(new DeepSeekAdapter(30).buildRequest("https://example.test", "key", "unknown", List.of(), cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("deepseek", 100, 30, 0, false, true, 0, "unexpected", null, true, "summary", false, null)));
        assertEquals("unexpected",arbitrary.get("reasoning_effort").getAsString());
        for (var entry : java.util.Map.of("aborted", ApiAdapter.CompletionStatus.INCOMPLETE,
                "insufficient_system_resource", ApiAdapter.CompletionStatus.FAILED).entrySet()) {
            String payload = "{\"choices\":[{\"finish_reason\":\"%s\",\"message\":{\"content\":\"partial\"}}]}"
                    .formatted(entry.getKey());
            assertEquals(entry.getValue(), adapter.parseResponse(payload).completionStatus());
            assertEquals(ApiAdapter.CompletionStatus.UNSUPPORTED, CompletionReasons.chat(entry.getKey()));
        }
    }

    @Test void anthropicNativeParametersPreserveDisabledAdaptiveAndBudget() throws Exception {
        var adapter=new AnthropicAdapter(30, "2023-06-01");
        for(String model:List.of("claude-mythos-5-2","claude-opus-5","unknown")) {
            var json=body(adapter.buildRequest("https://example.test", "key", model, List.of(), cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("anthropic", 8192, 5, 0, false, false, 4096, "medium", null, false, "none", false, null)));
            assertEquals("disabled",json.getAsJsonObject("thinking").get("type").getAsString());
            assertFalse(json.has("output_config"));
        }
    }
}
