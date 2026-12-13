package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import cn.xiaobingkuai123.mcai.adapter.ApiRequestOptions;
import cn.xiaobingkuai123.mcai.adapter.CacheUsageParser;
import cn.xiaobingkuai123.mcai.adapter.TokenUsageParser;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.io.IOException;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

public class ChatManager {
    private final McAI plugin;
    private final EconomyManager economyManager;

    public ChatManager(McAI plugin, EconomyManager economyManager) {
        this.plugin = plugin;
        this.economyManager = economyManager;
    }

    void stop(Player player) {
        plugin.schedulerAdapter.runTask(player, () -> {
            UUID id = player.getUniqueId();
            PlayerStreamOutput output;
            synchronized (plugin.playerHistoryLock(id)) {
                if (!plugin.activePlayerRequests.containsKey(id)) {
                    player.sendMessage(plugin.languageManager.get(player, "stream-stop-idle"));
                    return;
                }
                plugin.invalidatePlayerRequests(id);
                output = plugin.activeStreamOutputs.remove(id);
            }
            if (output != null) output.closeNow();
            player.sendMessage(plugin.languageManager.get(player, "stream-stop-success"));
        });
    }

    boolean personalEnabled() {
        return plugin.getConfig().getBoolean("ai.personal.enabled", true);
    }

    public void askPlayer(Player player, String question, String mode) {
        plugin.schedulerAdapter.runTask(player, () -> {
            if (player.isOnline()) askPlayerOnEntity(player, question, mode);
        });
    }

    private void askPlayerOnEntity(Player player, String question, String mode) {
        var generation=plugin.runtime;
        var acceptedConfig=generation.configuration()!=null?generation.configuration():plugin.getConfig();
        if (!acceptedConfig.getBoolean("ai.personal.enabled",true)) {
            player.sendMessage(plugin.languages().get(player, "personal-ai-disabled"));return;
        }
        McAI.PersonalMode configured=(generation.configuration()!=null?generation.requests():plugin.requestModes()).get(mode);
        if(!player.hasPermission("mcai.use") || configured==null || !generation.accessible(generation.plan(player::hasPermission),generation.options.get(mode))) {player.sendMessage(plugin.languageManager.get(player,"no-permission"));return;}
        final var requestLanguage=generation.languages!=null?generation.languages:plugin.languages();
        final var requestSounds=generation.sounds!=null?generation.sounds:plugin.sounds();
        final var requestPlan=generation.plan(player::hasPermission);
        final var requestConfig=configured.configuration();
        final var policy=PrivateConversationPolicy.resolve(generation,requestPlan);
        final var requestHistoryMode=policy.mode();
        final var titleSettings=ConversationTitleService.Settings.read(requestConfig);
        final var requestClient=generation.http!=null?generation.http:plugin.getHttpClient();
        final var requestCache=generation.cache!=null?generation.cache:plugin.geminiCachedContentManager;
        if (!economyManager.performPreChecks(player, question, mode,generation,requestPlan)) return;
        UUID playerId = player.getUniqueId();
        final String playerName = player.getName();
        final RequestLifecycle requestToken = new RequestLifecycle();
        final long historyGeneration;

        synchronized (plugin.playerHistoryLock(playerId)) {
            historyGeneration = plugin.playerHistoryGeneration(playerId);
            if (plugin.activePlayerRequests.putIfAbsent(playerId, requestToken) != null) {
                player.sendMessage(requestLanguage.get(player, "stream-busy"));
                return;
            }
        }

        boolean streaming = requestConfig.getBoolean("ai.request.streaming", true)
                && requestConfig.getBoolean("ai.personal.streaming.enabled", true);

        final int maxHist = policy.rounds();
        final int modeCost = configured.cost();
        final EconomyManager.Charge charge;
        try {
            charge = economyManager.consumePoints(player, modeCost,EconomyManager.groupConfig(requestPlan),requestConfig.getBoolean("daily-limit.enabled",true));
        } catch (RuntimeException e) {
            plugin.activePlayerRequests.remove(playerId, requestToken);
            throw e;
        }

        if (charge == null) {
            plugin.activePlayerRequests.remove(playerId, requestToken);
            return;
        }

        requestSounds.playThinkingStart(player);
        player.sendMessage(requestLanguage.get(player, "thinking"));
        final PlayerStreamOutput output = streaming ? new PlayerStreamOutput(plugin, player,requestConfig,requestLanguage,requestSounds) : null;
        if (output != null) {
            plugin.activeStreamOutputs.put(playerId, output);
            // Show the BossBar immediately while waiting for the first stream delta.
            output.start();
        }

        if (requestConfig.getBoolean("ai.personal.console.log-to-console",false)) {
            plugin.getLogger().info("[" + requestLanguage.get("log-request-prefix") + "] "
                    + playerName + " [" + mode + "]: " + redactLog(question));
        }

        final int modeCostFinal = modeCost;
        Runnable worker = () -> {
            ConversationTitleService.Claim title = null;
            boolean titleScheduled = false;
            try {
                ConversationOwner owner = ConversationOwner.player(playerId);
                ConversationRepository.Session session = plugin.sessions.loadActiveSession(owner).join();
                long sessionId = session.ref().id();
                ConversationHistory memory = policy.restore(session.messages());
                if (!memory.canAddRound()) {
                    economyManager.refundPoints(charge, modeCostFinal);
                    if(output!=null)plugin.schedulerAdapter.runTask(player,output::closeNow,output::closeOnDisable);
                    plugin.schedulerAdapter.runTask(player, () -> {
                        if (player.isOnline()) {
                            player.sendMessage(requestLanguage.get(player, "round-limit-reached", "limit", String.valueOf(maxHist)));
                            plugin.openNextRoundPrompt(player);
                        }
                    });
                    return;
                }
                synchronized (plugin.playerHistoryLock(playerId)) {
                    ensureActive(playerId, requestToken);
                    plugin.activeSessionIds.put(playerId, sessionId);
                }
                java.util.function.BooleanSupplier active = () -> plugin.isEnabled()
                        && plugin.activePlayerRequests.get(playerId) == requestToken
                        && plugin.playerHistoryGeneration(playerId) == historyGeneration
                        && Objects.equals(plugin.activeSessionIds.get(playerId), sessionId);

                boolean nativeTitleRequested = ConversationTitleService.requestsNativeTitle(
                        titleSettings, session.ref(), configured.adapter());
                ApiAdapter.AdapterResponse response = callPersonalApi(memory, configured, question, mode,
                        output == null ? null : output::accept, active, nativeTitleRequested, requestToken, requestClient, requestCache);

                if (output != null && output.isClosed()) throw new CancellationException("Player stream closed");
                requireAccepted(response);
                String answer = visibleContent(response);
                String reasoning = response.reasoning();
                if (answer == null || answer.isBlank()) throw new IOException("AI returned an empty answer");

                List<ApiAdapter.Message> completedRound = completedRound(replayScope(configured.connection(),configured.provider(),configured.model()), configured.adapter(), question, answer, response);
                long now = System.currentTimeMillis();
                List<ConversationHistory.Message> rows = completedRound.stream()
                        .map(message -> new ConversationHistory.Message(message, now)).toList();
                java.util.concurrent.CompletableFuture<Void> write;
                synchronized (plugin.playerHistoryLock(playerId)) {
                    ensureActive(playerId, requestToken);
                    write = plugin.sessions.appendRound(owner, sessionId, rows, configured.provider(), configured.model(), active, audit(configured,mode,charge.refundable));
                }
                try {
                    write.join();
                } catch (java.util.concurrent.CompletionException failure) {
                    if (failure.getCause() instanceof CancellationException canceled) throw canceled;
                    plugin.getLogger().log(java.util.logging.Level.WARNING, "Unable to save conversation round", failure);
                    plugin.schedulerAdapter.runTask(player, () -> {
                        if (player.isOnline() && plugin.playerHistoryGeneration(playerId) == historyGeneration) {
                            PlayerStreamOutput.sendText(requestLanguage, player, "answer-label", answer, ChatColor.WHITE);
                            player.sendMessage(requestLanguage.get(player, "session-save-failed"));
                        }
                    });
                    if (output != null) plugin.schedulerAdapter.runTask(player, () -> output.fail(requestLanguage.get(player, "session-save-failed")));
                    return;
                }
                synchronized (plugin.playerHistoryLock(playerId)) {
                    ensureActive(playerId, requestToken);
                    memory.addRound(completedRound);
                    plugin.conversationMemories.put(playerId, memory);
                }
                title = claimTitle(owner, session.ref(), question, titleSettings);
                generateTitle(title, titleSettings, configured, question, answer, nativeTitleRequested, response.generatedTitle(), requestClient);
                titleScheduled = true;
                String displayAnswer = answer;
                if (requestHistoryMode == ConversationHistory.Mode.ACCUMULATE) {
                    int roundLimit = maxHist;
                    int roundCount = Math.min(roundLimit, memory.roundCount());
                    displayAnswer += " (" + roundCount + "/" + roundLimit + ")";
                }


                if (requestConfig.getBoolean("ai.personal.console.log-to-console",false)) {
                    plugin.getLogger().info("[" + requestLanguage.get("log-response-prefix")
                            + "] -> " + playerName + ": " + redactLog(ChatColor.stripColor(answer)));
                }

                ensureActive(playerId, requestToken);
                if (output != null) {
                    output.finish(displayAnswer, !"none".equals(configured.display()) ? reasoning : null);
                } else {
                    final String finalReasoning = reasoning;
                    final String finalAnswer = displayAnswer;
                    plugin.schedulerAdapter.runTask(player, () -> {
                        if (!player.isOnline() || plugin.playerHistoryGeneration(playerId) != historyGeneration) return;
                        if (!"none".equals(configured.display()) && finalReasoning != null && !finalReasoning.isBlank()) {
                            requestSounds.playReasoningDone(player);
                            PlayerStreamOutput.sendText(requestLanguage, player,
                                    "reasoning-summary-label", finalReasoning, ChatColor.GRAY);
                            plugin.schedulerAdapter.runTaskLater(player, () -> {
                                if (!player.isOnline() || plugin.playerHistoryGeneration(playerId) != historyGeneration) return;
                                requestSounds.playAnswer(player);
                                PlayerStreamOutput.sendText(requestLanguage, player,
                                        "answer-label", finalAnswer, ChatColor.WHITE);
                            }, Math.max(0, requestConfig.getInt("ai.personal.streaming.answer-delay-ticks",20)));
                        } else {
                            requestSounds.playAnswer(player);
                            PlayerStreamOutput.sendText(requestLanguage, player,
                                    "answer-label", finalAnswer, ChatColor.WHITE);
                        }
                    });
                }
                if (requestHistoryMode == ConversationHistory.Mode.ACCUMULATE && memory.capped()) {
                    plugin.schedulerAdapter.runTask(player, () -> {
                        if (player.isOnline() && plugin.playerHistoryGeneration(playerId) == historyGeneration) plugin.openNextRoundPrompt(player);
                    });
                }
            } catch (Exception e) {
                if (requestToken.claimRefund(e)) economyManager.refundPoints(charge, modeCostFinal);

                if (!requestToken.cancelled() && !(e instanceof CancellationException)) {
                    plugin.getLogger().warning(requestLanguage.get(
                            "log-api-request-exception", "error", e.getClass().getSimpleName()));
                    plugin.schedulerAdapter.runTask(player, () -> {
                        if (!player.isOnline() || plugin.playerHistoryGeneration(playerId) != historyGeneration) return;
                        String message = playerErrorMessage(player, e, streaming);
                        if (output != null) output.fail(message);
                        else player.sendMessage(message);
                    });
                }
            } finally {
                if (!titleScheduled) plugin.titles.finish(title, "");
                Runnable cleanup = () -> {
                    if (output != null) plugin.activeStreamOutputs.remove(playerId, output);
                    plugin.activePlayerRequests.remove(playerId, requestToken);
                };

                if (!plugin.isEnabled()) {
                    cleanup.run();
                } else {
                    try {
                        plugin.schedulerAdapter.runTask(player, cleanup, cleanup);
                    } catch (RuntimeException schedulingFailure) {
                        cleanup.run();
                    }
                }
            }
        };

        try {
            plugin.schedulerAdapter.runAsync(worker);
        } catch (RuntimeException e) {
            if (requestToken.claimRefund(e)) economyManager.refundPoints(charge, modeCost);
            if (output != null) {
                plugin.activeStreamOutputs.remove(playerId, output);
                output.closeNow();
            }
            plugin.activePlayerRequests.remove(playerId, requestToken);
            throw e;
        }
    }

    String redactLog(String text) {
        if (text == null) return "";
        String safe = text;
        var adapters=plugin.getConfig().getConfigurationSection("ai.adapters");
        for(String provider:adapters.getKeys(false)) {
            String key=adapters.getString(provider+".api-key",""); if(!key.isBlank()) safe=safe.replace(key,"[REDACTED]");
            var headers=adapters.getConfigurationSection(provider+".headers");
            if(headers!=null) for(String name:headers.getKeys(false)) {String value=headers.getString(name,"");if(!value.isBlank())safe=safe.replace(value,"[REDACTED]");}
        }
        return redactCredentials(safe);
    }

    static String redactCredentials(String text) {
        String quoted = text.replaceAll("(?i)(authorization|api[-_ ]?key|access[-_]?token|token)(\\\"\\s*:\\s*\\\")([^\\\"]*)(\\\")", "$1$2[REDACTED]$4");
        return quoted.replaceAll("(?i)(authorization|api[-_ ]?key|access[-_]?token|token)\\s*[:=]\\s*(?:bearer\\s+)?[^\\s,;\\\"]+", "$1=[REDACTED]")
                .replaceAll("(?i)bearer\\s+[^\\s,;\\\"]+", "Bearer [REDACTED]")
                .replaceAll("sk-(?:ant-)?[A-Za-z0-9_-]+|AIza[A-Za-z0-9_-]+", "[REDACTED]");
    }

    private void logCacheUsage(ApiAdapter.CacheUsage usage) {
        logCacheUsage(plugin.getConfig(), usage, plugin.languageManager::get, plugin.getLogger()::info);
    }

    static void logCacheUsage(org.bukkit.configuration.ConfigurationSection config, ApiAdapter.CacheUsage usage,
                              java.util.function.BiFunction<String, String[], String> localize, Consumer<String> logger) {
        if (!config.getBoolean("ai.request.log-cache-usage", true)) return;
        if (usage == null) {
            logger.accept(localize.apply("log-cache-unreported", new String[0]));
            return;
        }
        logger.accept(localize.apply(usage.hitTokens() > 0 ? "log-cache-hit" : "log-cache-miss",
                new String[]{"field", usage.field(), "hit", String.valueOf(usage.hitTokens()), "miss", String.valueOf(usage.missTokens())}));
    }

    static final class ResponseStatusException extends IOException {
        final ApiAdapter.CompletionStatus status;
        ResponseStatusException(ApiAdapter.CompletionStatus status) { super("AI response status: " + status); this.status = status; }
    }
    static void requireAccepted(ApiAdapter.AdapterResponse response) throws ResponseStatusException {
        if (!response.accepted()) throw new ResponseStatusException(response.completionStatus());
    }
    static String visibleContent(ApiAdapter.AdapterResponse response) {
        return response.completionStatus() == ApiAdapter.CompletionStatus.REFUSED && (response.content() == null || response.content().isBlank())
                ? "AI declined this request." : response.content();
    }
    private void ensureActive(UUID id, Object token) {
        if (!plugin.isEnabled() || plugin.activePlayerRequests.get(id) != token) throw new CancellationException("Stale private request");
    }
    private void diagnoseStatus(ApiAdapter.AdapterResponse response) {
        if (response.completionStatus() == ApiAdapter.CompletionStatus.UNSUPPORTED)
            plugin.getLogger().warning(plugin.languageManager.get("log-provider-unsupported-state"));
    }
    private void logTokenUsage(ApiAdapter.TokenUsage usage) {
        plugin.getLogger().info(formatTokenUsage(usage, plugin.languageManager::get));
    }

    static String formatTokenUsage(ApiAdapter.TokenUsage usage,
                                   java.util.function.BiFunction<String, String[], String> localize) {
        if (usage == null) return localize.apply("log-token-unreported", new String[0]);
        String missing = localize.apply("log-token-not-reported", new String[0]);
        return localize.apply("log-token-usage", new String[]{
                "input", Objects.toString(usage.inputTokens(), missing),
                "output", Objects.toString(usage.outputTokens(), missing),
                "total", Objects.toString(usage.totalTokens(), missing),
                "cached", Objects.toString(usage.cachedInputTokens(), missing),
                "created", Objects.toString(usage.cacheCreationInputTokens(), missing),
                "reasoning", Objects.toString(usage.reasoningTokens(), missing),
                "source", Objects.toString(usage.source(), missing),
                "complete", localize.apply(usage.complete() ? "log-token-complete" : "log-token-incomplete", new String[0])
        });
    }

    private String playerErrorMessage(Player player, Exception error, boolean streaming) {
        if (error instanceof ResponseStatusException state) return plugin.languageManager.get(player, "api-response-status", "status", state.status.name());
        if (error instanceof HttpTimeoutException
                || error instanceof java.util.concurrent.TimeoutException) {
            return plugin.languageManager.get(player, "stream-timeout");
        }
        if (error instanceof AiStreamClient.ApiHttpException) {
            int code = ((AiStreamClient.ApiHttpException) error).statusCode();
            if (code == 401) return plugin.languageManager.get(player, "api-401");
            if (code == 429) return plugin.languageManager.get(player, "api-429");
            return plugin.languageManager.get(player, "api-unknown", "code", String.valueOf(code));
        }
        return plugin.languageManager.get(player, streaming ? "stream-failed" : "api-error");
    }

    private final java.util.concurrent.atomic.AtomicReference<Object> consoleRequest = new java.util.concurrent.atomic.AtomicReference<>();

    void invalidateConsoleRequest() {
        consoleRequest.set(null);
    }

    public void askConsole(String question, String mode) {
        if (!personalEnabled()) {
            plugin.getLogger().warning(ChatColor.stripColor(plugin.languageManager.get("personal-ai-disabled")));
            return;
        }
        final var consoleGeneration=plugin.runtime;
        final var consoleConfigured=personalMode(mode);
        final var consoleConfig=consoleConfigured.configuration();
        final var consoleMode = historyMode(consoleConfig);
        final int consoleRounds=consoleConfig.getInt("ai.personal.console.max-context-rounds",30);
        final var consoleClient=plugin.getHttpClient();
        final var consoleCache=consoleGeneration!=null&&consoleGeneration.cache!=null?consoleGeneration.cache:plugin.geminiCachedContentManager;
        Object token = new Object();
        if (!consoleRequest.compareAndSet(null, token)) {
            plugin.getLogger().warning(plugin.languageManager.get("stream-busy"));
            return;
        }
        java.util.function.BooleanSupplier active = () -> plugin.isEnabled() && consoleRequest.get() == token;
        try {
            plugin.schedulerAdapter.runAsync(() -> {
                ConversationTitleService.Claim title = null;
                boolean titleScheduled = false;
                try {
                    ConversationOwner owner = ConversationOwner.console();
                    var session = plugin.sessions.loadActiveSession(owner).join();
                    var configured = consoleConfigured;
                    var memory = ConversationHistory.fromMessages(consoleMode, consoleRounds, session.messages());
                    if (!memory.canAddRound()) {
                        plugin.getLogger().warning(plugin.languageManager.get("console-round-limit-reached",
                                "limit", String.valueOf(consoleRounds)));
                        return;
                    }
                    if (!active.getAsBoolean()) return;
                    var titleSettings = ConversationTitleService.Settings.read(consoleConfig);
                    boolean nativeTitleRequested = ConversationTitleService.requestsNativeTitle(
                            titleSettings, session.ref(), configured.adapter());
                    var response = callPersonalApi(memory, configured, question, mode, null, active, nativeTitleRequested, new RequestLifecycle(), consoleClient, consoleCache);
                    requireAccepted(response);
                    String answer = visibleContent(response);
                    if (answer == null || answer.isBlank()) throw new IOException("AI returned an empty answer");
                    long now = System.currentTimeMillis();
                    var round = completedRound(replayScope(configured.connection(),configured.provider(),configured.model()), configured.adapter(), question, answer, response).stream()
                            .map(message -> new ConversationHistory.Message(message, now)).toList();
                    plugin.sessions.appendRound(owner, session.ref().id(), round,
                            configured.provider(), configured.model(), active,audit(configured,mode,0)).join();
                    title = claimTitle(owner, session.ref(), question, titleSettings);
                    generateTitle(title, titleSettings, configured, question, answer, nativeTitleRequested, response.generatedTitle(), consoleClient);
                    titleScheduled = true;
                    if (active.getAsBoolean()) {
                        plugin.getLogger().info("[" + plugin.languageManager.get("log-console-answer-prefix") + "] "
                                + redactLog(ChatColor.stripColor(answer)));
                    }
                } catch (Exception error) {
                    if (active.getAsBoolean()) plugin.getLogger().warning(plugin.languageManager.get("log-api-console-error",
                            "error", error.getClass().getSimpleName()));
                } finally {
                    if (!titleScheduled) plugin.titles.finish(title, "");
                    consoleRequest.compareAndSet(token, null);
                }
            });
        } catch (RuntimeException schedulingError) {
            consoleRequest.compareAndSet(token, null);
            throw schedulingError;
        }
    }

    private McAI.PersonalMode personalMode(String mode) {
        var selected=plugin.requestModes().get(mode); if(selected==null)throw new IllegalArgumentException("Unknown group/option: "+mode);return selected;
    }

    ConversationHistory conversationMemory(UUID userId, int maxRounds) {
        synchronized (plugin.playerHistoryLock(userId)) {
            var player = plugin.getServer().getPlayer(userId);
            var generation = plugin.runtime;
            if (player != null && generation != null) {
                var policy = PrivateConversationPolicy.resolve(generation, generation.plan(player::hasPermission));
                var current = plugin.conversationMemories.get(userId);
                if (current != null && current.mode() == policy.mode() && current.maxRounds() == policy.rounds()) {
                    return current;
                }
                // UI-only cache. The request worker restores the complete database session.
                var memory = new ConversationHistory(policy.mode(), policy.rounds());
                plugin.conversationMemories.put(userId, memory);
                return memory;
            }
            return plugin.conversationMemories.computeIfAbsent(userId, id -> {
                var config = plugin.getConfig();
                var mode = historyMode(config);
                int rounds = Math.max(0, maxRounds);
                return new ConversationHistory(mode, rounds);
            });
        }
    }

    private static ConversationHistory.Mode historyMode(org.bukkit.configuration.ConfigurationSection config) {
        return "accumulate".equals(config.getString("ai.sessions.context.mode", "sliding"))
                ? ConversationHistory.Mode.ACCUMULATE
                : ConversationHistory.Mode.SLIDING;
    }

    static ConversationRepository.Audit audit(McAI.PersonalMode configured,String key,int charged) {
        String[] parts=key.split("/",2);
        var source=com.google.gson.JsonParser.parseString(configured.nativeParameters()==null?"{}":configured.nativeParameters()).getAsJsonObject();
        var safe=safeAuditParameters(source);
        return new ConversationRepository.Audit(parts[0],parts.length>1?parts[1]:"",configured.provider(),configured.adapter().protocolId(),configured.model(),configured.version(),configured.cost(),charged,safe.toString());
    }
    static com.google.gson.JsonObject safeAuditParameters(com.google.gson.JsonObject source) {
        var safe=new com.google.gson.JsonObject();
        // Allowlist only recognized nonsecret controls; arbitrary extensions and headers are excluded.
        for(String field:List.of("thinking","reasoning","reasoning_effort","output_config","max_tokens","max_completion_tokens","max_output_tokens","generationConfig"))
            if(source.has(field))copyAuditControl(safe,field,source.get(field));
        return safe;
    }
    private static void copyAuditControl(com.google.gson.JsonObject target,String field,com.google.gson.JsonElement value) {
        if(value.isJsonObject()) {
            var child=new com.google.gson.JsonObject();
            for(String key:List.of("type","effort","summary","budget_tokens","display","thinkingConfig","thinkingBudget","thinkingLevel","includeThoughts","maxOutputTokens"))
                if(value.getAsJsonObject().has(key))copyAuditControl(child,key,value.getAsJsonObject().get(key));
            target.add(field,child);
        } else if(value.isJsonPrimitive())target.add(field,value.deepCopy());
    }

    static String replayScope(RuntimeConfiguration.Connection connection,String id,String model) {
        if(connection==null)return replayScope(id,model);
        try {
            var digest=java.security.MessageDigest.getInstance("SHA-256");
            String identity=connection.base()+"\n"+connection.protocol()+"\n"+connection.version();
            return id+"#"+java.util.HexFormat.of().formatHex(digest.digest(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8)))+"@"+model;
        } catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    static String replayScope(String connection,String model) {return connection+"@"+model;}

    static List<ApiAdapter.Message> completedRound(String provider, ApiAdapter adapter, String question,
            String answer, ApiAdapter.AdapterResponse response) {
        String normalized = provider;
        String protocol = adapter.protocolId();
        return List.of(new ApiAdapter.Message("user", question, "text", null, normalized, protocol, "{}"),
                new ApiAdapter.Message("assistant", answer, "text", null, normalized, protocol, response.providerMetadataJson()));
    }

    private ConversationTitleService.Claim claimTitle(ConversationOwner owner, ConversationRef ref, String question,
            ConversationTitleService.Settings settings) {
        if (!ConversationTitleService.canGenerate(settings, ref)) return null;
        return plugin.titles.claim(owner, ref.id(), question, settings.maxLength()).join();
    }

    private void generateTitle(ConversationTitleService.Claim claim, ConversationTitleService.Settings settings,
            McAI.PersonalMode mode, String question, String answer, boolean nativeTitleRequested, String nativeTitle,HttpClient acceptedClient) {
        if (claim == null) return;
        plugin.titles.generate(claim, settings, new ConversationTitleService.Target(
                mode.provider(), mode.adapter(), mode.baseUrl(), mode.apiKey(), mode.model(),mode.connection()),
                question, answer, nativeTitleRequested, nativeTitle,acceptedClient);
    }

    private ApiAdapter.AdapterResponse callPersonalApi(ConversationHistory memory, McAI.PersonalMode configured,
            String question, String mode, Consumer<AiStreamClient.Delta> streamListener,
            java.util.function.BooleanSupplier active, boolean titleEnabled, RequestLifecycle lifecycle, HttpClient requestClient, GeminiCachedContentManager requestCache) throws Exception {
        ApiRequestProfile profile = new ApiRequestProfile(configured.provider(), configured.adapter(),
                configured.apiKey(), configured.baseUrl(), configured.model(), configured.maxTokens(),
                configured.configuration().getString("ai.personal.prompt.system", ""), configured.thinking(),
                configured.strengthType(), configured.thinkingBudget(), configured.reasoningEffort(),
                configured.configuration().getDouble("ai.request.temperature", 0.7),
                configured.configuration().getDouble("ai.request.top-p", 1.0),
                configured.configuration().getInt("ai.request.timeout-seconds", 120),
                configured.configuration().getInt("ai.request.max-retries", 1),
                configured.configuration().getBoolean("ai.request.streaming", true)
                        && configured.configuration().getBoolean("ai.personal.streaming.enabled", true),
                configured.configuration().getBoolean("ai.adapters."+configured.provider()+".generate-content.cached-content.enabled", false),
                "summary".equals(configured.display()), configured.display(),configured.nativeParameters(),configured.connection());
        Consumer<AiStreamClient.Delta> filtered = streamListener == null ? null : delta -> {
            if (delta.type() == AiStreamClient.EventType.FINAL_ANSWER || !"none".equals(configured.display())
                    && ("summary".equals(configured.display()) && delta.type() == AiStreamClient.EventType.OPENAI_REASONING_SUMMARY
                    || "summary".equals(configured.display()) && delta.type() == AiStreamClient.EventType.GEMINI_THOUGHT_SUMMARY
                    || "reasoning".equals(configured.display()) && (delta.type() == AiStreamClient.EventType.DEEPSEEK_REASONING || delta.type() == AiStreamClient.EventType.RAW_REASONING)
                    || "summary".equals(configured.display()) && delta.type() == AiStreamClient.EventType.ANTHROPIC_THINKING))
                streamListener.accept(delta);
        };
        return callApi(profile, memory, question, filtered, active, titleEnabled, lifecycle,requestClient,requestCache);
    }

    /** Immutable session-specific settings; transport/retry/sampling settings remain shared. */
    record ApiRequestProfile(String providerName, ApiAdapter adapter, String apiKey, String baseUrl,
            String model, int maxTokens, String systemPrompt, boolean thinkingEnabled, String strengthType,
            int thinkingBudget, String reasoningEffort, double temperature, double topP,
            int timeoutSeconds, int maxRetries, boolean streamingEnabled,
            boolean geminiCacheEnabled, boolean includeThoughts, String display, String nativeParameters, RuntimeConfiguration.Connection connection) {
        ApiRequestProfile(String providerName, ApiAdapter adapter, String apiKey, String baseUrl,String model,int maxTokens,String systemPrompt,boolean thinkingEnabled,String strengthType,int thinkingBudget,String reasoningEffort,double temperature,double topP,int timeoutSeconds,int maxRetries,boolean streamingEnabled,boolean geminiCacheEnabled,boolean includeThoughts,String display,String nativeParameters) {
            this(providerName,adapter,apiKey,baseUrl,model,maxTokens,systemPrompt,thinkingEnabled,strengthType,thinkingBudget,reasoningEffort,temperature,topP,timeoutSeconds,maxRetries,streamingEnabled,geminiCacheEnabled,includeThoughts,display,nativeParameters,null);
        }
        ApiRequestProfile(String providerName, ApiAdapter adapter, String apiKey, String baseUrl,String model,int maxTokens,String systemPrompt,boolean thinkingEnabled,String strengthType,int thinkingBudget,String reasoningEffort,double temperature,double topP,int timeoutSeconds,int maxRetries,boolean streamingEnabled,boolean geminiCacheEnabled,boolean includeThoughts,String display) {
            this(providerName,adapter,apiKey,baseUrl,model,maxTokens,systemPrompt,thinkingEnabled,strengthType,thinkingBudget,reasoningEffort,temperature,topP,timeoutSeconds,maxRetries,streamingEnabled,geminiCacheEnabled,includeThoughts,display,null,null);
        }
    }

    ApiAdapter.AdapterResponse callApi(ApiRequestProfile profile, ConversationHistory memory,
            String question, Consumer<AiStreamClient.Delta> streamListener,
            java.util.function.BooleanSupplier active, boolean titleEnabled) throws Exception {
        return callApi(profile, memory, question, streamListener, active, titleEnabled, new RequestLifecycle());
    }

    ApiAdapter.AdapterResponse callApi(ApiRequestProfile profile, ConversationHistory memory,
            String question, Consumer<AiStreamClient.Delta> streamListener,
            java.util.function.BooleanSupplier active, boolean titleEnabled, RequestLifecycle lifecycle) throws Exception {
        var generation=plugin.runtime;
        return callApi(profile,memory,question,streamListener,active,titleEnabled,lifecycle,plugin.getHttpClient(),generation!=null&&generation.cache!=null?generation.cache:plugin.geminiCachedContentManager);
    }
    ApiAdapter.AdapterResponse callApi(ApiRequestProfile profile, ConversationHistory memory,
            String question, Consumer<AiStreamClient.Delta> streamListener,
            java.util.function.BooleanSupplier active, boolean titleEnabled, RequestLifecycle lifecycle,
            HttpClient client, GeminiCachedContentManager cache) throws Exception {
        ApiAdapter adapter = profile.adapter();
        String apiBaseUrl = profile.baseUrl();
        String apiKey = profile.apiKey();
        String model = profile.model();
        List<ApiAdapter.Message> apiMessages = new ArrayList<>();
        apiMessages.add(new ApiAdapter.Message("system", profile.systemPrompt()));

        memory.promptMessages().stream().map(message -> {
            var filtered=ProviderMetadataFilter.filter(message,replayScope(profile.connection(),profile.providerName(),profile.model()),adapter.protocolId());
            String canonical=switch(adapter.protocolId()){case "responses"->"openai";case "messages"->"anthropic";case "generate-content"->"gemini";default->adapter instanceof cn.xiaobingkuai123.mcai.adapter.DeepSeekAdapter?"deepseek":"openai";};
            return new ApiAdapter.Message(filtered.role(),filtered.content(),filtered.blockType(),filtered.signature(),canonical,adapter.protocolId(),filtered.providerMetadataJson());
        }).forEach(apiMessages::add);
        apiMessages.add(new ApiAdapter.Message("user", question));

        String cachedContent = null;
        if (profile.geminiCacheEnabled() && adapter instanceof cn.xiaobingkuai123.mcai.adapter.GeminiAdapter
                && cache != null && apiMessages.size() > 1) {
            cachedContent = cache.getOrCreate(apiBaseUrl, apiKey, model,
                    apiMessages.subList(0, apiMessages.size() - 1),profile.connection());
        }
        ApiRequestOptions options = new ApiRequestOptions(profile.temperature(), profile.topP(), profile.maxTokens(),
                profile.timeoutSeconds(), profile.maxRetries(),
                streamListener != null && profile.streamingEnabled(),
                profile.thinkingEnabled(), profile.thinkingBudget(), profile.reasoningEffort(), cachedContent, profile.includeThoughts(), profile.display(), titleEnabled,profile.nativeParameters());
        if (client == null) throw new CancellationException("Plugin is shutting down");
        var emitted = new java.util.concurrent.atomic.AtomicBoolean();
        Consumer<AiStreamClient.Delta> observed = streamListener == null ? null : delta -> { emitted.set(true); streamListener.accept(delta); };
        GeminiCachedContentManager.CachedOperation<ApiAdapter.AdapterResponse> operation = resource -> {
            ApiRequestOptions attempt = new ApiRequestOptions(options.temperature(), options.topP(), options.maxTokens(),
                    options.timeoutSeconds(), options.maxRetries(), options.streaming(), options.thinkingEnabled(),
                    options.thinkingBudget(), options.reasoningEffort(), resource, options.includeThoughts(), options.display(), options.titleEnabled(),options.nativeParameters());
            HttpRequest request = RequestAuthentication.apply(adapter.buildRequest(apiBaseUrl, apiKey, model, apiMessages, attempt),profile.connection());
            if (!active.getAsBoolean()) throw new CancellationException("AI request cancelled");
            lifecycle.submit();
            try {
                var response = adapter instanceof cn.xiaobingkuai123.mcai.adapter.GeminiAdapter gemini
                        ? GeminiContinuation.run(attempt.maxTokens(), attempt.timeoutSeconds(), lifecycle, active,
                                (token, remaining, listener) -> executeRequest(client, adapter,
                                        token == null ? request : RequestAuthentication.apply(gemini.buildRequest(apiBaseUrl, apiKey, model,
                                                apiMessages, attempt, token, remaining),profile.connection()),
                                        attempt, listener, active, lifecycle), observed)
                        : executeRequest(client, adapter, request, attempt, observed, active, lifecycle);
                lifecycle.complete(response);
                return response;
            } finally {
                lifecycle.detach();
            }
        };
        return cachedContent == null ? operation.run(null)
                : cache.withFallback(cachedContent, operation, emitted::get);
    }

    private ApiAdapter.AdapterResponse executeRequest(HttpClient client, ApiAdapter adapter, HttpRequest request,
            ApiRequestOptions options, Consumer<AiStreamClient.Delta> streamListener,
            java.util.function.BooleanSupplier active, RequestLifecycle lifecycle) throws Exception {
        try {
            return executeWithRetry(client, adapter, request, options, streamListener, active, lifecycle);
        } catch (AiStreamClient.ApiHttpException error) {
            lifecycle.observe(error.error().usage());
            logTokenUsage(error.error().usage());
            throw error;
        } catch (AiStreamClient.ProviderProtocolException error) {
            lifecycle.observe(error.error().usage());
            if (!options.streaming()) logTokenUsage(error.error().usage());
            throw error;
        }
    }

    private ApiAdapter.AdapterResponse executeWithRetry(HttpClient client, ApiAdapter adapter, HttpRequest request,
            ApiRequestOptions options, Consumer<AiStreamClient.Delta> streamListener,
            java.util.function.BooleanSupplier active, RequestLifecycle lifecycle) throws Exception {
        ApiRequestRetry retry = new ApiRequestRetry(active, Thread::sleep, lifecycle);
        if (options.streaming()) {
            ApiAdapter.AdapterResponse streamed = retry.stream(
                    client, adapter, request, streamListener, options.maxRetries(), usage -> {
                        lifecycle.observe(usage);
                        logTokenUsage(usage);
                    });
            logCacheUsage(streamed.cacheUsage());
            logTokenUsage(streamed.tokenUsage());
            diagnoseStatus(streamed);
            return streamed;
        }

        HttpResponse<String> httpResponse = retry.send(client, request, options.maxRetries());
        int status = httpResponse.statusCode();
        if (status >= 200 && status < 300) {
            String body = httpResponse.body();
            try {
                if (adapter instanceof cn.xiaobingkuai123.mcai.adapter.DeepSeekAdapter) {
                    var root = com.google.gson.JsonParser.parseString(body).getAsJsonObject();
                    if (root.has("error")) throw new AiStreamClient.ProviderProtocolException(ProviderError.parse(root, request));
                }
                ApiAdapter.AdapterResponse response = adapter.parseResponse(body);
                ApiAdapter.CacheUsage cacheUsage = CacheUsageParser.parse(
                        new com.google.gson.JsonParser().parse(body).getAsJsonObject());
                if (response.cacheUsage() != null) cacheUsage = response.cacheUsage();
                ApiAdapter.TokenUsage tokenUsage = response.tokenUsage() != null ? response.tokenUsage()
                        : TokenUsageParser.parse(com.google.gson.JsonParser.parseString(body).getAsJsonObject());
                logCacheUsage(cacheUsage); logTokenUsage(tokenUsage); diagnoseStatus(response);
                return new ApiAdapter.AdapterResponse(response.content(), response.reasoning(),
                        cacheUsage, response.reasoningSignature(), response.contentBlocks(), response.completionStatus(), response.finishReason(), tokenUsage, response.generatedTitle(), response.providerMetadataJson(), response.continuationToken());
            } catch (com.google.gson.JsonParseException | IllegalStateException e) {
                plugin.getLogger().warning(plugin.languageManager.get("log-provider-invalid-response",
                        "length", Integer.toString(body.length())));
                throw new AiStreamClient.ProtocolException("AI provider returned an invalid response", e);
            }
        }
        throw new AiStreamClient.ApiHttpException(status);
    }

    private IOException providerError(int status) {
        String errorMessage;
        if (status == 401) {
            errorMessage = plugin.languageManager.get("api-401");
        } else if (status == 429) {
            errorMessage = plugin.languageManager.get("api-429");
        } else {
            errorMessage = plugin.languageManager.get("api-unknown",
                    "code", String.valueOf(status));
        }
        return new IOException(errorMessage);
    }
}
