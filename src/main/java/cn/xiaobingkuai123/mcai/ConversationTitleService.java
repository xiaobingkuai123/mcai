package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import cn.xiaobingkuai123.mcai.adapter.ApiRequestOptions;

import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.logging.Logger;

final class ConversationTitleService implements AutoCloseable {
    record Claim(ConversationOwner owner, long id, String fallback) {}
    private final ConversationRepository sessions;
    private final Supplier<HttpClient> http;
    private final Logger logger;
    private final ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentHashMap<Long, Claim> pending = new ConcurrentHashMap<>();
    private boolean closed;

    ConversationTitleService(ConversationRepository sessions, Supplier<HttpClient> http, Logger logger) {
        this.sessions = sessions;
        this.http = http;
        this.logger = logger;
    }

    synchronized CompletableFuture<Claim> claim(ConversationOwner owner, long id, String question, int maxLength) {
        if (closed) return CompletableFuture.completedFuture(null);
        String fallback = normalize(question, maxLength);
        Claim claim = new Claim(owner, id, fallback.isEmpty() ? normalize("新会话", maxLength) : fallback);
        return sessions.claimTitleGeneration(owner, id, claim.fallback()).handle((won, error) -> {
            if (error != null) {
                logger.warning("Unable to claim conversation title generation");
                return null;
            }
            if (!won) return null;
            synchronized (this) {
                if (closed) store(claim, "");
                else pending.put(id, claim);
            }
            return claim;
        });
    }

    void generate(Claim claim, McAI.PersonalMode mode, String question, String answer,
            String nativeTitle, int maxLength, int maxTokens) {
        generate(claim, mode.provider(), mode.adapter(), mode.baseUrl(), mode.apiKey(), mode.model(),
                question, answer, nativeTitle, maxLength, maxTokens);
    }

    synchronized void generate(Claim claim, String provider, ApiAdapter adapter, String baseUrl, String key,
            String model, String question, String answer,
            String nativeTitle, int maxLength, int maxTokens) {
        if (claim == null || closed || !pending.containsKey(claim.id())) return;
        if ("deepseek".equalsIgnoreCase(provider)) {
            finish(claim, normalize(nativeTitle, maxLength));
            return;
        }
        worker.submit(() -> {
            String title = "";
            try {
                String prompt = """
                        你是一个对话标题生成器。
                        请根据下面的对话内容生成一个简洁、准确的标题。
                        规则：
                        1. 使用用户消息的语言。
                        2. 只输出标题，不要解释。
                        3. 不要加引号。
                        4. 不要使用 Markdown。
                        5. 标题应准确概括对话主题。
                        6. 尽量控制在 2～8 个词。
                        7. 不超过 28 个 Unicode code points。
                        用户消息：
                        %s
                        AI 回答：
                        %s
                        """.formatted(question, answer);
                var options = new ApiRequestOptions(.2, 1, Math.clamp(maxTokens, 1, 64), 15,
                        0, false, false, 0, "low", null, false, "none");
                var messages = List.of(new ApiAdapter.Message("user", prompt));
                if ("anthropic".equalsIgnoreCase(provider)) {
                    messages = List.of(new ApiAdapter.Message("system", "你是一个对话标题生成器，只输出标题。"), messages.getFirst());
                }
                var request = adapter.buildRequest(baseUrl, key, model, messages, options);
                var response = http.get().send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    var parsed = adapter.parseResponse(response.body());
                    if (parsed.completionStatus() == ApiAdapter.CompletionStatus.COMPLETED) title = normalize(parsed.content(), maxLength);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                logger.fine("Title request failed: " + e.getClass().getSimpleName());
            } finally {
                finish(claim, title);
            }
        });
    }

    synchronized void finish(Claim claim, String title) {
        if (claim != null && pending.remove(claim.id(), claim)) store(claim, title);
    }

    private void store(Claim claim, String title) {
        sessions.updateTitle(claim.owner(), claim.id(), title.isBlank() ? claim.fallback() : title,
                title.isBlank() ? "FALLBACK" : "READY").exceptionally(error -> {
            if (!(error.getCause() instanceof java.util.NoSuchElementException)) logger.warning("Unable to save conversation title");
            return false;
        });
    }

    static String normalize(String title, int maxLength) {
        if (title == null) return "";
        String text = title.replaceAll("(?U)\\s+", " ").strip()
                .replaceAll("^[#*`\\p{Pi}\\p{Pf}\"']+|[#*`\\p{Pi}\\p{Pf}\"']+$", "").strip();
        int length = Math.min(text.codePointCount(0, text.length()), Math.clamp(maxLength, 1, 28));
        return text.substring(0, text.offsetByCodePoints(0, length)).strip();
    }

    @Override public synchronized void close() {
        closed = true;
        worker.shutdownNow();
        pending.values().forEach(claim -> store(claim, ""));
        pending.clear();
    }
}
