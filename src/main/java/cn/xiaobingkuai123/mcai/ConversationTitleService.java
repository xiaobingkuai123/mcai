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

    enum Mode { CONNECTION, SAME_MODEL, NONE }

    record Settings(Mode mode, int maxLength, int maxTokens, Target deepSeek, String parameters, java.util.Map<String,String> protocolParameters) {
        Settings(Mode mode,int maxLength,int maxTokens,Target target,String parameters){this(mode,maxLength,maxTokens,target,parameters,java.util.Map.of());}
        Settings(Mode mode,int maxLength,int maxTokens,Target target){this(mode,maxLength,maxTokens,target,null);}
        static Settings read(ConfigurationSection config) {
            return read(config, null);
        }
        static Settings read(ConfigurationSection config, java.util.Map<String, RuntimeConfiguration.Connection> connections) {
            Mode mode = switch (config.getString(TITLE_PATH + "mode", "same-model").strip().toLowerCase(Locale.ROOT)) {
                case "connection" -> Mode.CONNECTION;
                case "same-model" -> Mode.SAME_MODEL;
                case "none" -> Mode.NONE;
                default -> throw new IllegalArgumentException("Invalid " + TITLE_PATH + "mode");
            };
            Target deepSeek = null;
            if (mode == Mode.CONNECTION) {
                String id=RuntimeConfiguration.text(config,TITLE_PATH+"adapter");
                var connection = connections == null ? RuntimeConfiguration.readConnection(id,
                        RuntimeConfiguration.section(config, "ai.adapters." + id)) : connections.get(id);
                if (connection == null) throw RuntimeConfiguration.error("config.yml:" + TITLE_PATH + "adapter", "unknown connection");
                var adapter = McAI.createAdapter(connection, 15);
                deepSeek=new Target(id,adapter,connection.base(),connection.key(),RuntimeConfiguration.text(config,TITLE_PATH+"model"),connection);
            }
            var overrides=new java.util.LinkedHashMap<String,String>();
            for(String protocol:List.of("chat","responses","messages","generate-content")) {
                String path=TITLE_PATH+"protocol-parameters."+protocol;
                if(config.contains(path)&&!config.isConfigurationSection(path))throw RuntimeConfiguration.error("config.yml:"+path,"expected mapping");
                var section=config.getConfigurationSection(path);
                if(section!=null)overrides.put(protocol,RuntimeConfiguration.json(section).toString());
            }
            if(config.contains(TITLE_PATH+"parameters")&&!config.isConfigurationSection(TITLE_PATH+"parameters"))throw RuntimeConfiguration.error("config.yml:"+TITLE_PATH+"parameters","expected mapping");
            int budget=config.getInt(TITLE_PATH+"max-output-tokens",4096);
            if(!(config.get(TITLE_PATH+"max-output-tokens",4096) instanceof Integer)||budget<1)throw RuntimeConfiguration.error("config.yml:"+TITLE_PATH+"max-output-tokens","expected positive integer");
            if(!(config.get(TITLE_PATH+"max-length",28) instanceof Integer n)||n<1||n>28)throw RuntimeConfiguration.error("config.yml:"+TITLE_PATH+"max-length","expected integer 1..28");
            return new Settings(mode, config.getInt(TITLE_PATH + "max-length", 28),
                    config.getInt(TITLE_PATH + "max-output-tokens", 4096), deepSeek, config.getConfigurationSection(TITLE_PATH+"parameters")==null?"{}":RuntimeConfiguration.json(config.getConfigurationSection(TITLE_PATH+"parameters")).toString(),java.util.Map.copyOf(overrides));
        }

        String parametersFor(String protocol) {return parametersFor(protocol,"generic");}
        String parametersFor(String protocol,String provider) {
            if(protocol.equals("chat-completions"))protocol="chat";
            var json=parameters==null?new com.google.gson.JsonObject():com.google.gson.JsonParser.parseString(parameters).getAsJsonObject();
            if(protocolParameters.containsKey(protocol))cn.xiaobingkuai123.mcai.adapter.NativeParameters.merge(json,com.google.gson.JsonParser.parseString(protocolParameters.get(protocol)).getAsJsonObject());
            String key=switch(protocol){case "responses"->"max_output_tokens";case "messages"->"max_tokens";case "generate-content"->"maxOutputTokens";default->"deepseek".equals(provider)?"max_tokens":"max_completion_tokens";};
            var target=json;
            if(protocol.equals("generate-content")) {
                if(!json.has("generationConfig"))json.add("generationConfig",new com.google.gson.JsonObject());
                if(!json.get("generationConfig").isJsonObject())throw RuntimeConfiguration.error("config.yml:"+TITLE_PATH+"parameters.generationConfig","expected mapping");
                target=json.getAsJsonObject("generationConfig");
            }
            // A single authoritative title budget; conflicting native budgets fail at load time.
            for(String budgetKey:List.of("max_tokens","max_completion_tokens","max_output_tokens","maxOutputTokens")) {
                if(target.has(budgetKey)) {
                    var value=target.get(budgetKey);
                    if(!value.isJsonPrimitive()||!value.getAsJsonPrimitive().isNumber()||!value.getAsString().equals(Integer.toString(maxTokens)))throw RuntimeConfiguration.error("config.yml:"+TITLE_PATH+"parameters."+budgetKey,"use max-output-tokens as the authoritative budget");
                    target.remove(budgetKey);
                }
            }
            target.addProperty(key,maxTokens);
            return json.toString();
        }
        void validateTarget(String protocol,String provider) {
            if(protocol.equals("chat-completions"))protocol="chat";
            var json=com.google.gson.JsonParser.parseString(parametersFor(protocol,provider)).getAsJsonObject();
            // Title thinking semantics must be explicitly declared when controls are present.
            String state="provider-default";
            if(protocol.equals("chat")&&"none".equals(cn.xiaobingkuai123.mcai.adapter.NativeParameters.value(json,"reasoning_effort"))||protocol.equals("chat")&&"disabled".equals(cn.xiaobingkuai123.mcai.adapter.NativeParameters.value(json,"thinking.type"))||protocol.equals("messages")&&"disabled".equals(cn.xiaobingkuai123.mcai.adapter.NativeParameters.value(json,"thinking.type"))||protocol.equals("responses")&&"none".equals(cn.xiaobingkuai123.mcai.adapter.NativeParameters.value(json,"reasoning.effort"))||protocol.equals("generate-content")&&"0".equals(cn.xiaobingkuai123.mcai.adapter.NativeParameters.value(json,"generationConfig.thinkingConfig.thinkingBudget")))state="disabled";
            if(state.equals("provider-default")) {
                boolean controls=switch(protocol){case "chat"->json.has("thinking")||json.has("reasoning_effort");case "responses"->cn.xiaobingkuai123.mcai.adapter.NativeParameters.value(json,"reasoning.effort")!=null;case "messages"->json.has("thinking")||json.has("output_config");default->cn.xiaobingkuai123.mcai.adapter.NativeParameters.value(json,"generationConfig.thinkingConfig.thinkingLevel")!=null||cn.xiaobingkuai123.mcai.adapter.NativeParameters.value(json,"generationConfig.thinkingConfig.thinkingBudget")!=null;};
                if(controls)state="enabled";
            }
            cn.xiaobingkuai123.mcai.adapter.NativeParameters.validate(protocol,provider,json,state,"config.yml:"+TITLE_PATH+"parameters");
        }
        boolean enabled() { return mode != Mode.NONE; }

        Target target(Target current) { return mode == Mode.CONNECTION ? deepSeek : current; }
    }

    static boolean canGenerate(Settings settings, ConversationRef ref) {
        return settings.enabled() && "NOT_STARTED".equals(ref.titleStatus());
    }

    static boolean requestsNativeTitle(Settings settings, ConversationRef ref, ApiAdapter adapter) {
        return adapter instanceof DeepSeekAdapter && canGenerate(settings, ref);
    }

    record Target(String provider, ApiAdapter adapter, String baseUrl, String apiKey, String model,RuntimeConfiguration.Connection connection) {
        Target(String provider,ApiAdapter adapter,String baseUrl,String apiKey,String model){this(provider,adapter,baseUrl,apiKey,model,null);}
        @Override public String toString(){return "TitleTarget["+provider+", "+model+"]";}
    }

    record Claim(ConversationOwner owner, long id, String fallback) {}
    private final ConversationRepository sessions;
    private final Supplier<HttpClient> http;
    private final Logger logger;
    private final ExecutorService worker = Executors.newVirtualThreadPerTaskExecutor();
    private final ConcurrentHashMap<Long, Claim> pending = new ConcurrentHashMap<>();
    private boolean closed;
    private final java.util.Set<AutoCloseable> resources = ConcurrentHashMap.newKeySet();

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
        generate(claim,settings,current,question,answer,nativeTitleRequested,nativeTitle,nativeTitleRequested?null:http.get());
    }
    synchronized void generate(Claim claim, Settings settings, Target current, String question, String answer,
            boolean nativeTitleRequested, String nativeTitle, RuntimeConfiguration generation) {
        var lease = generation.retain();
        try {
            generateOwned(claim, settings, current, question, answer, nativeTitleRequested, nativeTitle, generation.http, lease);
        } catch (RuntimeException failure) {
            lease.close();
            finish(claim, "");
            throw failure;
        }
    }
    synchronized void generate(Claim claim, Settings settings, Target current, String question, String answer,
            boolean nativeTitleRequested,String nativeTitle,HttpClient acceptedClient) {
        generateOwned(claim, settings, current, question, answer, nativeTitleRequested, nativeTitle, acceptedClient, () -> {});
    }
    private void generateOwned(Claim claim, Settings settings, Target current, String question, String answer,
            boolean nativeTitleRequested, String nativeTitle, HttpClient acceptedClient, AutoCloseable lease) {
        if (!settings.enabled() || claim == null || closed || !claim.equals(pending.get(claim.id()))) {
            release(lease);
            return;
        }
        if (nativeTitleRequested) {
            release(lease);
            finish(claim, normalize(nativeTitle, settings.maxLength()));
            return;
        }
        Target target = settings.target(current);
        int maxLength = settings.maxLength();
        int maxTokens = settings.maxTokens();
        resources.add(lease);
        try {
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
                var options = ApiRequestOptions.nativeRequest(15, 0, false, false, null, false,settings.parametersFor(target.adapter().protocolId(),target.connection()!=null?target.connection().provider():target.provider()));
                var messages = List.of(new ApiAdapter.Message("user", prompt));
                if ("messages".equals(target.adapter().protocolId())) {
                    messages = List.of(new ApiAdapter.Message("system", "你是一个对话标题生成器，只输出标题。"), messages.getFirst());
                }
                var request = RequestAuthentication.apply(target.adapter().buildRequest(target.baseUrl(), target.apiKey(), target.model(), messages, options),target.connection());
                var response = acceptedClient.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() >= 200 && response.statusCode() < 300) {
                    var parsed = target.adapter().parseResponse(response.body());
                    if (parsed.completionStatus() == ApiAdapter.CompletionStatus.COMPLETED) title = normalize(parsed.content(), maxLength);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                logger.fine("Title request failed: " + e.getClass().getSimpleName());
            } finally {
                resources.remove(lease);
                release(lease);
                finish(claim, title);
            }
        });
        } catch (RuntimeException failure) {
            resources.remove(lease);
            release(lease);
            finish(claim, "");
            throw failure;
        }
    }

    private static void release(AutoCloseable lease) {
        try { lease.close(); } catch (Exception impossible) { throw new IllegalStateException(impossible); }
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
        resources.forEach(ConversationTitleService::release);
        resources.clear();
        pending.values().forEach(claim -> store(claim, ""));
        pending.clear();
    }
}
