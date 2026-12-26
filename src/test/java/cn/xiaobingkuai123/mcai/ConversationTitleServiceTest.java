package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.*;
import com.google.gson.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ConversationTitleServiceTest {
    @TempDir Path data;

    @Test void closeFinalizesAnOutstandingClaimWithoutHttp() {
        var owner = ConversationOwner.console();
        try (var sessions = new ConversationRepository(new java.io.File(data.toFile(), "sessions.db"), 5000, 100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1))) {
            long id = sessions.getActiveConversation(owner).join().id();
            try (var titles = new ConversationTitleService(sessions,
                    Logger.getLogger(getClass().getName()))) {
                assertNotNull(titles.claim(owner, id, "  first\n message ", 28).join());
                assertNull(titles.claim(owner, id, "second", 28).join());
            }
            var ref = sessions.getConversation(owner, id).join();
            assertEquals("FALLBACK", ref.titleStatus());
            assertEquals("first message", ref.title());
        }
    }

    @Test void normalizesWhitespaceAndCountsUnicodeCodePoints() {
        assertEquals("😀".repeat(28), ConversationTitleService.normalize("😀".repeat(40), 100));
        assertEquals("hello world", ConversationTitleService.normalize("`hello\nworld`", 28));
    }

    record Wire(String method, String path, com.sun.net.httpserver.Headers headers, JsonObject body) {}
    record Example(String provider, ApiAdapter adapter, String model, String path, String messages,
                   String tokenKey, String auth, String json) {}

    @Test void titleHttpAcrossProtocols() throws Exception {
        String title = "😀".repeat(38);
        var examples = List.of(
            new Example("openai", new OpenAIAdapter(5), "o4-mini", "/v1/chat/completions", "messages",
                    "max_completion_tokens", "Authorization", chat(title, false)),
            new Example("openai", new OpenAIResponsesAdapter(5), "gpt-5-mini", "/v1/responses", "input",
                    "max_output_tokens", "Authorization", "{\"status\":\"completed\",\"output\":[{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"" + title + "\"}]}]}"),
            new Example("anthropic", new AnthropicAdapter(5, "2023-06-01"), "claude-sonnet-4", "/v1/messages", "messages",
                    "max_tokens", "x-api-key", "{\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"text\",\"text\":\"" + title + "\"}]}"),
            new Example("gemini", new GeminiAdapter(5), "gemini-2.5-flash", "/v1beta/models/gemini-2.5-flash:generateContent", "contents",
                    "maxOutputTokens", "x-goog-api-key", "{\"candidates\":[{\"finishReason\":\"STOP\",\"content\":{\"parts\":[{\"text\":\"" + title + "\"}]}}]}"));
        try (var sessions = new ConversationRepository(new java.io.File(data.toFile(), "sessions.db"), 5000, 100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1)); var http = HttpClient.newHttpClient();
             var titles = new ConversationTitleService(sessions, Logger.getAnonymousLogger())) {
            var owner = ConversationOwner.console();
            for (var ex : examples) {
                var captured = new CompletableFuture<Wire>();
                var server = serve(200, "application/json", ex.json(), captured);
                try {
                    long id = sessions.createConversation(owner).join().id();
                    var claim = titles.claim(owner, id, "Question", 12).join();
                    titles.generate(claim, new ConversationTitleService.Settings(ConversationTitleService.Mode.SAME_MODEL, 12, 100, null, null, java.util.Map.of()),
                            new ConversationTitleService.Target(ex.provider(), ex.adapter(), url(server), "test-key", ex.model(), null),
                            "Question", "Answer", false, null, http);
                    var req = captured.get(5, TimeUnit.SECONDS);
                    checkWire(req, ex.path(), ex.auth());
                    var payload = req.body();
                    var prompt = payload.getAsJsonArray(ex.messages()).get(0).getAsJsonObject();
                    assertEquals("user", prompt.get("role").getAsString());
                    assertTrue(prompt.toString().contains("Question"));
                    assertTrue(prompt.toString().contains("Answer"));
                    boolean gemini = ex.provider().equals("gemini");
                    var params = gemini ? payload.getAsJsonObject("generationConfig") : payload;
                    assertEquals(100, params.get(ex.tokenKey()).getAsInt());
                    if (!gemini) {
                        assertEquals(ex.model(), payload.get("model").getAsString());
                        assertFalse(payload.get("stream").getAsBoolean());
                    }
                    assertEquals(ex.provider().equals("anthropic"), payload.has("system"));
                    assertFalse(payload.has("temperature"));
                    assertFalse(payload.has("thinking"));
                    if (gemini) assertFalse(params.has("temperature"));
                    for (String key : List.of("title", "reasoning", "reasoning_effort", "cachedContent", "stream_options")) {
                        assertFalse(payload.has(key), key);
                    }
                    assertEquals(title.substring(0, 24), finished(sessions, owner, id, "READY").title());
                } finally { server.stop(0); }
            }
        }
    }

    @Test void sameModelProtocolOverridesUseActualAdapterProtocolIds() throws Exception {
        var settings=new ConversationTitleService.Settings(ConversationTitleService.Mode.SAME_MODEL,28,80,null,"{}",java.util.Map.of(
            "chat","{\"reasoning_effort\":\"none\"}","responses","{\"reasoning\":{\"effort\":\"none\"}}",
            "messages","{\"thinking\":{\"type\":\"disabled\"}}","generate-content","{\"generationConfig\":{\"thinkingConfig\":{\"thinkingBudget\":0}}}"));
        assertEquals(80,JsonParser.parseString(settings.parametersFor("chat-completions","deepseek")).getAsJsonObject().get("max_tokens").getAsInt());
        for(ApiAdapter adapter:List.of(new OpenAIAdapter(5),new OpenAIResponsesAdapter(5),new AnthropicAdapter(5, "2023-06-01"),new GeminiAdapter(5))) {
            String protocol=adapter.protocolId();settings.validateTarget(protocol,"generic");
            var request=adapter.buildRequest("http://127.0.0.1:1", "", "unknown-title-model", List.of(new ApiAdapter.Message("user","title")), cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("anthropic", 80, 5, 0, false, false, 0, null, null, false, "none", false, settings.parametersFor(protocol, "generic")));
            var body=NativeConfigurationTest.body(request);
            switch(protocol) {
                case "chat-completions"->{assertEquals("none",body.get("reasoning_effort").getAsString());assertEquals(80,body.get("max_completion_tokens").getAsInt());}
                case "responses"->{assertEquals("none",body.getAsJsonObject("reasoning").get("effort").getAsString());assertEquals(80,body.get("max_output_tokens").getAsInt());}
                case "messages"->{assertEquals("disabled",body.getAsJsonObject("thinking").get("type").getAsString());assertEquals(80,body.get("max_tokens").getAsInt());}
                case "generate-content"->{assertEquals(0,body.getAsJsonObject("generationConfig").getAsJsonObject("thinkingConfig").get("thinkingBudget").getAsInt());assertEquals(80,body.getAsJsonObject("generationConfig").get("maxOutputTokens").getAsInt());}
                default->fail(protocol);
            }
        }
    }

    @Test void deepSeekNativeTitleThroughStreamingAndJson() throws Exception {
        for (boolean streaming : List.of(false, true)) {
            String json = chat("😀 Adventure", true);
            String sse = """
                    event: chunk
                    data: {"choices":[{"delta":{"role":"assistant","title":"\ud83d\ude00 "}}]}

                    data: {"choices":[{"delta":{"content":"Answer"}}]}

                    data: {"choices":[{"delta":{"title":"Adventure"},"finish_reason":"stop"}]}

                    data: {"choices":[],"usage":{"prompt_tokens":9}}

                    data: [DONE]

                    """;
            var captured = new CompletableFuture<Wire>();
            var server = serve(200, streaming ? "text/event-stream" : "application/json", streaming ? sse : json, captured);
            try (var http = HttpClient.newHttpClient();
                 var sessions = new ConversationRepository(new java.io.File(data.toFile(), "sessions.db"), 5000, 100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1));
                 var titles = new ConversationTitleService(sessions, Logger.getAnonymousLogger())) {
                var adapter = new DeepSeekAdapter(5);
                var options = cn.xiaobingkuai123.mcai.adapter.RequestOptionsFixture.options("deepseek", 128, 5, 0, streaming, true, 0, "high", null, false, "none", true, null);
                var request = adapter.buildRequest(url(server), "test-key", "deepseek-v4-pro", List.of(new ApiAdapter.Message("user", "Question")), options);
                var visible = new java.util.ArrayList<AiStreamClient.Delta>();
                var response = streaming ? AiStreamClient.send(http, adapter, request, visible::add, usage -> {}, new RequestLifecycle())
                        : adapter.parseResponse(http.send(request, HttpResponse.BodyHandlers.ofString()).body());
                var req = captured.get(5, TimeUnit.SECONDS);
                checkWire(req, "/chat/completions", "Authorization");
                assertEquals("deepseek-v4-pro", req.body().get("model").getAsString());
                assertEquals("enabled", req.body().getAsJsonObject("thinking").get("type").getAsString());
                assertEquals("high", req.body().get("reasoning_effort").getAsString());
                assertEquals(128, req.body().get("max_tokens").getAsInt());
                assertFalse(req.body().has("temperature"));
                assertEquals(streaming, req.body().has("stream_options"));
                assertEquals(streaming, req.body().get("stream").getAsBoolean());
                assertEquals("Answer", response.content());
                assertEquals("😀 Adventure", response.generatedTitle());
                if (streaming) {
                    assertEquals(1, visible.size());
                    assertEquals(AiStreamClient.EventType.FINAL_ANSWER, visible.getFirst().type());
                }
                var owner = ConversationOwner.console();
                long id = sessions.createConversation(owner).join().id();
                var claim = titles.claim(owner, id, "Question", 5).join();
                titles.generate(claim, new ConversationTitleService.Settings(ConversationTitleService.Mode.SAME_MODEL, 5, 20, null, null, java.util.Map.of()),
                        new ConversationTitleService.Target("deepseek", adapter, url(server), "test-key", "deepseek-v4-pro", null),
                        "Question", response.content(), true, response.generatedTitle(), (HttpClient) null);
                assertEquals("😀 Adv", finished(sessions, owner, id, "READY").title());
                var metadata = JsonParser.parseString(response.providerMetadataJson()).getAsJsonObject();
                assertEquals("deepseek", metadata.get("provider").getAsString());
                assertTrue(metadata.has("replay_payload"));
                if (streaming) {
                    var events = metadata.getAsJsonArray("raw_events");
                    assertEquals(5, events.size());
                    assertEquals("chunk", events.get(0).getAsJsonObject().get("event").getAsString());
                    assertEquals(9, events.get(3).getAsJsonObject().getAsJsonObject("data").getAsJsonObject("usage").get("prompt_tokens").getAsInt());
                    assertEquals("[DONE]", events.get(4).getAsString());
                } else assertEquals(JsonParser.parseString(json), metadata.get("raw_response"));
                var messages = List.of(new ConversationHistory.Message("user", "Question", 1),
                        new ConversationHistory.Message(new ApiAdapter.Message("assistant", "Answer", "text", null,
                                "deepseek", adapter.protocolId(), response.providerMetadataJson()), 2));
                sessions.appendRound(owner, id, messages, "deepseek", "deepseek-v4-pro", () -> true, null).join();
                assertEquals(messages, sessions.loadMessages(owner, id).join());
            } finally { server.stop(0); }
        }
    }

    @Test void titleFailuresKeepSavedRoundAndFallback() throws Exception {
        try (var sessions = new ConversationRepository(new java.io.File(data.toFile(), "sessions.db"), 5000, 100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1)); var http = HttpClient.newHttpClient();
             var titles = new ConversationTitleService(sessions, Logger.getAnonymousLogger())) {
            var owner = ConversationOwner.console();
            for (String body : List.of("", "{", chat("   ", false), "HTTP error")) {
                var server = serve(body.equals("HTTP error") ? 503 : 200, "application/json", body, new CompletableFuture<>());
                try {
                    long id = sessions.createConversation(owner).join().id();
                    var round = List.of(new ConversationHistory.Message("user", "Original question", 1),
                            new ConversationHistory.Message("assistant", "Original answer", 2));
                    sessions.appendRound(owner, id, round, "openai", "gpt-4o-mini", () -> true, null).join();
                    var claim = titles.claim(owner, id, "Original question", 28).join();
                    titles.generate(claim, new ConversationTitleService.Settings(ConversationTitleService.Mode.SAME_MODEL, 28, 20, null, null, java.util.Map.of()),
                            new ConversationTitleService.Target("openai", new OpenAIAdapter(5), url(server), "test-key", "gpt-4o-mini", null),
                            "Original question", "Original answer", false, null, http);
                    assertEquals("Original question", finished(sessions, owner, id, "FALLBACK").title());
                    assertEquals(round, sessions.loadMessages(owner, id).join());
                } finally { server.stop(0); }
            }
        }
    }

    @Test void configuredTitleModesRouteRequestsAndLeaveDisabledSessionsUntitled() throws Exception {
        var config = new org.bukkit.configuration.file.YamlConfiguration();
        var owner = ConversationOwner.console();
        var captured = new CompletableFuture<Wire>();
        var server = serve(200, "application/json", chat("Generated", false), captured);
        try (var sessions = new ConversationRepository(new java.io.File(data.toFile(), "sessions.db"), 5000, 100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1)); var http = HttpClient.newHttpClient();
             var titles = new ConversationTitleService(sessions, Logger.getAnonymousLogger())) {
            var current = new ConversationTitleService.Target("openai", new OpenAIAdapter(5),
                    url(server), "unused", "current-model", null);
            String mode = "ai.sessions.title.mode";
            assertSame(current, ConversationTitleService.Settings.read(config, java.util.Map.of()).target(current));
            config.set(mode, "none");
            var disabled = ConversationTitleService.Settings.read(config, java.util.Map.of());
            assertFalse(disabled.enabled());
            var untouched = sessions.createConversation(owner).join();
            titles.generate(null, disabled, current, "Question", "Answer", true, "Ignored", (HttpClient) null);
            assertEquals("NOT_STARTED", sessions.getConversation(owner, untouched.id()).join().titleStatus());
            assertFalse(captured.isDone());

            config.set(mode, "connection");
            assertThrows(IllegalArgumentException.class, () -> ConversationTitleService.Settings.read(config, java.util.Map.of()));
            config.set("ai.adapters.deepseek.base-url", url(server));
            config.set("ai.adapters.deepseek.api-key", "test-key");
            config.set("ai.sessions.title.adapter","custom-titles");
            config.set("ai.sessions.title.model", "title-model");
            config.set("ai.adapters.custom-titles.provider","deepseek");
            config.set("ai.adapters.custom-titles.api-type","chat");
            config.set("ai.adapters.custom-titles.base-url",url(server));
            config.set("ai.adapters.custom-titles.api-key","test-key");
            var connection = RuntimeConfiguration.readConnection("custom-titles",
                    RuntimeConfiguration.section(config, "ai.adapters.custom-titles"));
            var settings = ConversationTitleService.Settings.read(config, java.util.Map.of("custom-titles", connection));
            var claim = titles.claim(owner, untouched.id(), "Question", settings.maxLength()).join();
            titles.generate(claim, settings, current, "Question", "Answer", false, null, http);
            var request = captured.get(5, TimeUnit.SECONDS);
            checkWire(request, "/chat/completions", "Authorization");
            assertEquals("title-model", request.body().get("model").getAsString());
            assertFalse(request.body().has("title"));
            assertEquals("Generated", finished(sessions, owner, untouched.id(), "READY").title());
        } finally { server.stop(0); }
    }

    @Test void nativeTitleFallbackAndManualTitleProtectionAcrossConversationOwners() throws Exception {
        var adapter = new DeepSeekAdapter(5);
        var target = new ConversationTitleService.Target("deepseek", adapter, "http://localhost", "test-key", "chat-model", null);
        try (var sessions = new ConversationRepository(new java.io.File(data.toFile(), "sessions.db"), 5000, 100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1));
             var titles = new ConversationTitleService(sessions, Logger.getAnonymousLogger())) {
            for (var owner : List.of(ConversationOwner.console(), ConversationOwner.publicAi(),
                    ConversationOwner.player(java.util.UUID.randomUUID()))) {
                for (var mode : List.of(ConversationTitleService.Mode.SAME_MODEL, ConversationTitleService.Mode.CONNECTION)) {
                    var settings = new ConversationTitleService.Settings(mode, 28, 20, target, null, java.util.Map.of());
                    for (String missing : java.util.Arrays.asList(null, "   ", "***")) {
                        var ref = sessions.deleteAllConversations(owner).join();
                        assertTrue(ConversationTitleService.requestsNativeTitle(settings, ref, adapter));
                        var claim = titles.claim(owner, ref.id(), "First question", 28).join();
                        titles.generate(claim, settings, target, "First question", "Answer", true, missing, (HttpClient) null);
                        var saved = finished(sessions, owner, ref.id(), "FALLBACK");
                        assertEquals("First question", saved.title());
                        assertFalse(ConversationTitleService.requestsNativeTitle(settings, saved, adapter));
                        assertNull(titles.claim(owner, ref.id(), "Second question", 28).join());
                    }
                    var ref = sessions.deleteAllConversations(owner).join();
                    var claim = titles.claim(owner, ref.id(), "Question", 28).join();
                    var renamed = sessions.renameConversation(owner, ref.id(), "My title").join();
                    titles.generate(claim, settings, target, "Question", "Answer", true, "Automatic title", (HttpClient) null);
                    assertFalse(ConversationTitleService.requestsNativeTitle(settings, renamed, adapter));
                    assertEquals("My title", sessions.getConversation(owner, ref.id()).join().title());
                }
            }
        }
    }

    @Test void nativeTitleRequestUsesActualAdapterAcrossAllTitleModes() {
        try (var sessions = new ConversationRepository(new java.io.File(data.toFile(), "sessions.db"), 5000, 100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1))) {
            for (var owner : List.of(ConversationOwner.console(), ConversationOwner.publicAi(),
                    ConversationOwner.player(java.util.UUID.randomUUID()))) {
                var ref = sessions.getActiveConversation(owner).join();
                for (var mode : ConversationTitleService.Mode.values()) {
                    var settings = new ConversationTitleService.Settings(mode, 28, 20, null, null, java.util.Map.of());
                    assertEquals(mode != ConversationTitleService.Mode.NONE,
                            ConversationTitleService.requestsNativeTitle(settings, ref, new DeepSeekAdapter(5)));
                    assertFalse(ConversationTitleService.requestsNativeTitle(settings, ref, new OpenAIAdapter(5)));
                }
            }
        }
    }

    private static String chat(String title, boolean nativeTitle) {
        return "{\"id\":\"response-1\",\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\""
                + (nativeTitle ? "Answer\",\"title\":\"" : "") + title + "\"}}]}";
    }

    private static void checkWire(Wire request, String path, String auth) {
        assertEquals("POST", request.method());
        assertEquals(path, request.path());
        assertEquals("application/json", request.headers().getFirst("Content-Type"));
        assertEquals(auth.equals("Authorization") ? "Bearer test-key" : "test-key", request.headers().getFirst(auth));
        assertEquals(auth.equals("x-api-key") ? "2023-06-01" : null, request.headers().getFirst("anthropic-version"));
    }

    private static HttpServer serve(int status, String mime, String body, CompletableFuture<Wire> captured) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                var request = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                captured.complete(new Wire(exchange.getRequestMethod(), exchange.getRequestURI().getPath(), exchange.getRequestHeaders(), request));
                var bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", mime);
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        return server;
    }

    private static String url(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    static ConversationRef finished(ConversationRepository db, ConversationOwner owner, long id, String status) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        ConversationRef ref;
        do {
            ref = db.getConversation(owner, id).join();
            if (!ref.titleStatus().equals("GENERATING")) break;
            Thread.sleep(20);
        } while (System.nanoTime() < deadline);
        assertEquals(status, ref.titleStatus());
        return ref;
    }
}
