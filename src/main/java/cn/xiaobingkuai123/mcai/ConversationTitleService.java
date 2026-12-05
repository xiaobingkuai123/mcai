package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import cn.xiaobingkuai123.mcai.adapter.ApiRequestOptions;
import cn.xiaobingkuai123.mcai.adapter.DeepSeekAdapter;
import org.bukkit.configuration.ConfigurationSection;

import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.logging.Logger;

final class ConversationTitleService implements AutoCloseable {
    private static final String TITLE_PATH = "ai.sessions.title.";

    enum Mode { DEEPSEEK, SAME_MODEL, NONE }

    record Settings(Mode mode, int maxLength, int maxTokens, Target deepSeek) {
        static Settings read(ConfigurationSection config) {
            Mode mode = switch (config.getString(TITLE_PATH + "mode", "same-model").strip().toLowerCase(Locale.ROOT)) {
                case "deepseek" -> Mode.DEEPSEEK;
                case "same-model" -> Mode.SAME_MODEL;
                case "none" -> Mode.NONE;
                default -> throw new IllegalArgumentException("Invalid " + TITLE_PATH + "mode");
            };
            Target deepSeek = null;
            if (mode == Mode.DEEPSEEK) {
                String baseUrl = config.getString("ai.adapters.deepseek.base-url", "").strip();
                String key = config.getString("ai.adapters.deepseek.api-key", "").strip();
                String model = config.getString(TITLE_PATH + "deepseek-model", "deepseek-flash").strip();
                if (baseUrl.isEmpty() || key.isEmpty() || model.isEmpty()) {
                    throw new IllegalArgumentException("DeepSeek title mode requires ai.adapters.deepseek and a title model");
                }
                deepSeek = new Target("deepseek", new DeepSeekAdapter(15), baseUrl, key, model);
            }
            return new Settings(mode, config.getInt(TITLE_PATH + "max-length", 28),
                    config.getInt(TITLE_PATH + "max-output-tokens", 64), deepSeek);
        }

        boolean enabled() { return mode != Mode.NONE; }

        Target target(Target current) { return mode == Mode.DEEPSEEK ? deepSeek : current; }
    }

    static boolean canGenerate(Settings settings, ConversationRef ref) {
        return settings.enabled() && "NOT_STARTED".equals(ref.titleStatus());
    }

    static boolean requestsNativeTitle(Settings settings, ConversationRef ref, ApiAdapter adapter) {
        return adapter instanceof DeepSeekAdapter && canGenerate(settings, ref);
    }

    record Target(String provider, ApiAdapter adapter, String baseUrl, String apiKey, String model) {}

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

    synchronized void generate(Claim claim, Settings settings, Target current, String question, String answer,
            boolean nativeTitleRequested, String nativeTitle) {
        if (!settings.enabled() || claim == null || closed || !claim.equals(pending.get(claim.id()))) return;
        if (nativeTitleRequested) {
            finish(claim, normalize(nativeTitle, settings.maxLength()));
            return;
        }
        Target target = settings.target(current);
        int maxLength = settings.maxLength();
        int maxTokens = settings.maxTokens();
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
                if ("anthropic".equalsIgnoreCase(target.provider())) {
                    messages = List.of(new ApiAdapter.Message("system", "你是一个对话标题生成器，只输出标题。"), messages.getFirst());
                }
                var request = target.adapter().buildRequest(target.baseUrl(), target.apiKey(), target.model(), messages, options);
                var response = http.get().send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    var parsed = target.adapter().parseResponse(response.body());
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
