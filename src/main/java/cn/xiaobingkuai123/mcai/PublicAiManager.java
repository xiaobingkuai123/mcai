package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.ApiAdapter;
import org.bukkit.configuration.ConfigurationSection;



import java.io.IOException;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.lang.reflect.Method;
import java.util.function.BiFunction;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

/** Owns the single public conversation. State locks never encompass external I/O. */
public final class PublicAiManager {
    private enum DecisionState { NONE, CHECKING_ADMINS, PENDING, LOCKED }
    private final McAI plugin;
    private final Object stateLock = new Object();
    private ConversationHistory history;
    private volatile Settings settings;
    private volatile DecisionState decisionState = DecisionState.NONE;
    private volatile Object activeRequestToken;
    private long sessionGeneration;
    private SessionStamp activeStamp;
    private record PendingCharge(EconomyManager.Charge charge, int cost, RequestLifecycle lifecycle) {}
    private final java.util.Map<Object, PendingCharge> pendingRefunds = new java.util.HashMap<>();
    private long decisionId;
    private final Set<UUID> decisionAdmins = ConcurrentHashMap.newKeySet();
    private volatile boolean stopped;
    private volatile boolean initialized;
    private volatile boolean loading;

    private volatile Method placeholderMethod;
    private volatile boolean placeholderAvailable;
    private final ScheduledExecutorService decisionTimer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "mcai-public-decision"); t.setDaemon(true); return t;
    });
    private ScheduledFuture<?> decisionTimeoutTask;

    record Settings(boolean enabled, String trigger, int cost, String contextTemplate,
            ConversationHistory.Mode mode, int maxRounds,
            String audience, int bufferPoints, long flushTicks, ChatManager.ApiRequestProfile profile, String display) {
        static Settings read(ConfigurationSection c, java.util.Map<String, RuntimeConfiguration.Connection> connections) {
            ConfigurationSection publicAi = required(c, "ai.public");
            String provider=requiredText(publicAi,"adapter");
            ConfigurationSection adapter=required(c,"ai.adapters."+provider);
            var connection = connections.get(provider);
            if (connection == null) throw new IllegalArgumentException("Unknown public connection");
            String display=publicAi.getString("thinking-display","none");
            if (!Set.of("none", "summary", "reasoning").contains(display)) throw new IllegalArgumentException("config.yml:ai.public.thinking-display: invalid display");
            if (publicAi.contains("parameters") && !publicAi.isConfigurationSection("parameters")) throw new IllegalArgumentException("config.yml:ai.public.parameters: expected YAML mapping");
            var params=publicAi.getConfigurationSection("parameters");
            String nativeJson=params==null?"{}":RuntimeConfiguration.json(params).toString();
            cn.xiaobingkuai123.mcai.adapter.NativeParameters.validate(connection.protocol(),connection.provider(),com.google.gson.JsonParser.parseString(nativeJson).getAsJsonObject(),publicAi.getString("thinking-state","provider-default"),"config.yml:ai.public.parameters",publicAi.isConfigurationSection("thinking-control")?RuntimeConfiguration.json(publicAi.getConfigurationSection("thinking-control")).getAsJsonObject():null);
            ChatManager.ApiRequestProfile profile=new ChatManager.ApiRequestProfile(provider,McAI.createAdapter(connection,c.getInt("ai.request.timeout-seconds",120)),connection.key(),connection.base(),requiredText(publicAi,"model"),publicAi.getString("prompt.system",""),!"disabled".equals(publicAi.getString("thinking-state")),c.getInt("ai.request.timeout-seconds",120),c.getInt("ai.request.max-retries",1),c.getBoolean("ai.request.streaming",true)&&publicAi.getBoolean("streaming.enabled",true),adapter.getBoolean("generate-content.cached-content.enabled",false),"summary".equals(display),display,nativeJson,connection);
            return new Settings(publicAi.getBoolean("enabled", true), publicAi.getString("trigger", "AI"),
                    Math.max(0, publicAi.getInt("cost-points", 1)), publicAi.getString("context.player-template", "{player}"),
                    "accumulate".equalsIgnoreCase(c.getString("ai.sessions.context.mode", "sliding"))
                            ? ConversationHistory.Mode.ACCUMULATE : ConversationHistory.Mode.SLIDING,
                    Math.max(1, publicAi.getInt("context.max-rounds", 20)),

                    "asker".equalsIgnoreCase(publicAi.getString("streaming.audience", "all")) ? "asker" : "all",
                    StreamFlushPolicy.positiveBufferPoints(publicAi, "streaming.buffer-code-points", 96),
                    readFlushTicks(publicAi), profile,
                    display);
        }
        static long readFlushTicks(ConfigurationSection publicAi) {
            return Math.max(1, publicAi.getLong("streaming.flush-interval-ticks", 4));
        }

        private static ConfigurationSection required(ConfigurationSection root, String path) {
            ConfigurationSection section = root.getConfigurationSection(path);
            if (section == null) throw new IllegalArgumentException("Missing configuration section: " + path);
            return section;
        }
        private static String requiredText(ConfigurationSection section, String path) {
            String value = section.getString(path, "");
            if (value == null || value.isBlank())
                throw new IllegalArgumentException("Missing configuration value: " + section.getCurrentPath() + "." + path);
            return value;
        }
    }

    PublicAiManager(McAI plugin) {
        this.plugin = plugin;
        settings = plugin.runtime.publicSettings;
        history = new ConversationHistory(settings.mode(), settings.maxRounds());
        cachePlaceholderMethod();
        loading = true;
        plugin.sessions.loadActiveSession(ConversationOwner.publicAi())
                .thenCombine(plugin.sessions.isLocked(ConversationOwner.publicAi()), (session, locked) -> {
                    synchronized (stateLock) {
                        if (!stopped) {
                            loadSession(session);
                            decisionState = locked ? DecisionState.LOCKED : DecisionState.NONE;
                            initialized = true;
                        }
                        loading = false;
                    }
                    return null;
                }).exceptionally(error -> {
                    loading = false;
                    plugin.getLogger().warning("Unable to load public AI session");
                    return null;
                });
    }

    private void loadSession(ConversationRepository.Session session) {
        activeStamp = session.ref().stamp();
        history = ConversationHistory.fromMessages(settings.mode(), settings.maxRounds(), session.messages());
    }
    private void cachePlaceholderMethod() {
        try {
            if (org.bukkit.Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
                Class<?> papi = Class.forName("me.clip.placeholderapi.PlaceholderAPI");
                placeholderMethod = papi.getMethod("setPlaceholders", org.bukkit.OfflinePlayer.class, String.class);
                placeholderAvailable = true;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            placeholderMethod = null;
            placeholderAvailable = false;
        }
    }

    private boolean active(Object token, long session) {
        synchronized (stateLock) {
            return !stopped && activeRequestToken == token && sessionGeneration == session;
        }
    }

    String parseTrigger(String message) {
        var current=plugin.runtime.publicSettings;
        return parseTrigger(current.trigger(), message);
    }

    static String parseTrigger(String trigger, String message) {
        if (trigger == null || trigger.isBlank()) return null;
        String prefix = "@" + trigger;
        if (!message.regionMatches(true, 0, prefix, 0, prefix.length())) return null;
        if (message.length() > prefix.length() && !Character.isWhitespace(message.codePointAt(prefix.length()))) return null;
        return message.substring(prefix.length()).trim();
    }

    enum TriggerStatus { SUCCESS, INVALID, BUSY, SAVE_FAILED, STOPPED }
    record TriggerResult(TriggerStatus status, String name) {}

    CompletableFuture<TriggerResult> setTrigger(String name) {
        if (name.startsWith("@")) name = name.substring(1);
        if (name.isBlank() || name.codePointCount(0, name.length()) > 24
                || name.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isISOControl(c)))
            return CompletableFuture.completedFuture(new TriggerResult(TriggerStatus.INVALID, null));
        if (!plugin.isEnabled() || stopped)
            return CompletableFuture.completedFuture(new TriggerResult(TriggerStatus.STOPPED, null));
        if (!plugin.isReloading.compareAndSet(false, true))
            return CompletableFuture.completedFuture(new TriggerResult(TriggerStatus.BUSY, null));
        String trigger = name;
        var result = new CompletableFuture<TriggerResult>();
        try {
            plugin.schedulerAdapter.runAsync(() -> {
                RuntimeConfiguration next = null;
                java.nio.file.Path temporary = null;
                try {
                    var candidate = RuntimeConfiguration.load(plugin.getDataFolder(), "config.yml");
                    candidate.set("ai.public.trigger", trigger);
                    next = plugin.prepareConfigurationCandidate(candidate);
                    var destination = plugin.getDataFolder().toPath().resolve("config.yml");
                    temporary = java.nio.file.Files.createTempFile(plugin.getDataFolder().toPath(), "mcai-config-", ".tmp");
                    java.nio.file.Files.writeString(temporary, candidate.saveToString(), java.nio.charset.StandardCharsets.UTF_8);
                    synchronized (plugin) {
                        if (!plugin.isEnabled() || stopped) throw new CancellationException("Plugin is stopping");
                        try {
                            java.nio.file.Files.move(temporary, destination, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                            java.nio.file.Files.move(temporary, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        }
                        plugin.publishConfiguration(next);
                    }
                    next = null; // Publication now owns the candidate.
                    result.complete(new TriggerResult(TriggerStatus.SUCCESS, trigger));
                } catch (Exception failure) {
                    plugin.getLogger().warning("Unable to update public trigger: " + failure.getClass().getSimpleName());
                    result.complete(new TriggerResult(failure instanceof CancellationException ? TriggerStatus.STOPPED : TriggerStatus.SAVE_FAILED, null));
                } finally {
                    if (next != null) next.retire();
                    if (temporary != null) try { java.nio.file.Files.deleteIfExists(temporary); }
                    catch (IOException cleanupFailure) { plugin.getLogger().warning("Unable to remove temporary configuration"); }
                    plugin.isReloading.set(false);
                }
            });
        } catch (RuntimeException submissionFailure) {
            plugin.isReloading.set(false);
            result.complete(new TriggerResult(TriggerStatus.SAVE_FAILED, null));
        }
        return result;
    }

    static String sanitizeContext(String text) {
        if (text == null) return "";
        text = text.replaceAll("%[^%\\s]+%", "").replaceAll("[\\p{Cc}\\p{Cf}]", "");
        return text.codePoints().limit(500)
                .collect(StringBuilder::new, StringBuilder::appendCodePoint, StringBuilder::append)
                .toString();
    }

    static String resolveConsoleContext(String template, String localizedName) {
        return sanitizeContext(template.replace("{player}", localizedName));
    }

    private String resolvePlayerContext(org.bukkit.entity.Player player,Settings accepted) {
        String text = accepted.contextTemplate().replace("{player}", player.getName());
        try {
            if (placeholderAvailable && placeholderMethod != null) {
                text = (String) placeholderMethod.invoke(null, player, text);
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) { }
        return sanitizeContext(text);
    }

    void submit(org.bukkit.entity.Player player, String question) {
        submit(player, question, null);
    }

    record ChatPresentation(net.kyori.adventure.text.Component message, io.papermc.paper.chat.ChatRenderer renderer,
                            Set<net.kyori.adventure.audience.Audience> viewers) {}

    void submit(Player player, String question, ChatPresentation chat) {
        plugin.schedulerAdapter.runTask(player, () -> submitOnEntity(player, question, chat), null);
    }

    private void dispatchChat(Player source, ChatPresentation chat, long session) {
        var displayName = source.displayName();
        for (var viewer : chat.viewers()) {
            Runnable deliver = () -> {
                if (!deliveryValid(session)) return;
                viewer.sendMessage(chat.renderer().render(source, displayName, chat.message(), viewer));
            };
            if (viewer instanceof Player recipient) {
                plugin.schedulerAdapter.runTask(recipient, () -> {
                    if (recipient.isOnline()) deliver.run();
                }, null);
            } else {
                plugin.schedulerAdapter.runGlobalTask(deliver);
            }
        }
    }

    private String checkRequestState() {
        if (stopped) return "public-ai-disabled";
        if (loading) return "public-ai-busy";
        return switch (decisionState) {
            case LOCKED -> "public-ai-locked";
            case PENDING, CHECKING_ADMINS -> "public-ai-pending";
            default -> activeRequestToken != null ? "public-ai-busy" : null;
        };
    }

    void submit(org.bukkit.command.ConsoleCommandSender console, String question) {
        plugin.schedulerAdapter.runGlobalTask(() -> submitOnEntity(console, question, null));
    }

    private void submitOnEntity(org.bukkit.command.CommandSender sender, String question, ChatPresentation chat) {
        org.bukkit.entity.Player player = sender instanceof org.bukkit.entity.Player p ? p : null;
        try (var reception = plugin.acquireConfiguration()) {
        var generation = reception.configuration();
        var acceptedConfig = generation.configuration();
        var acceptedPlan=player==null?null:generation.plan(player::hasPermission);
        var acceptedLanguage=generation.languages;
        Settings current = generation.publicSettings;
        if (!initialized || !current.enabled() || stopped) { tell(acceptedLanguage, sender, "public-ai-disabled"); return; }
        if (player != null && (!player.hasPermission("mcai.use") || !player.hasPermission("mcai.public.use") || !acceptedPlan.values().getBoolean("access.public",true))) {
            tell(acceptedLanguage, sender, "no-permission"); return;
        }
        String rejection;
        synchronized (stateLock) { rejection = checkRequestState(); }
        if (rejection != null) { tell(acceptedLanguage, sender, rejection); return; }

        if (question.isBlank()) { tell(acceptedLanguage, sender, "public-ai-usage"); return; }
        int limit = player == null ? 0 : EconomyManager.groupConfig(acceptedPlan).maxQuestionLength;
        if (limit > 0 && question.length() > limit) {
            sender.sendMessage(acceptedLanguage.get(sender, "question-too-long", "limit", String.valueOf(limit))); return;
        }
        var profile = current.profile();
        if (acceptedConfig.getConfigurationSection("ai.adapters." + profile.providerName()) == null
                || profile.apiKey().contains("xxx") || profile.model().isBlank()) {
            tell(acceptedLanguage, sender, "public-ai-provider-invalid"); return;
        }
        RequestLifecycle token = new RequestLifecycle();
        long session;
        synchronized (stateLock) {
            rejection = checkRequestState();


            if (rejection == null) {history.reconfigure(current.mode(),current.maxRounds());settings=current;activeRequestToken = token;}
            session = sessionGeneration;
        }
        if (rejection != null) { tell(acceptedLanguage, sender, rejection); return; }
        EconomyManager.Charge charge = null;
        try {
            if (player != null && acceptedConfig.getBoolean("rate-limit.enabled",true)&&!plugin.rateLimiter.acquire(player.getUniqueId(),acceptedPlan.values().getInt("request.per-minute",3))) { tell(acceptedLanguage, sender, "rate-limited"); return; }
            if (player != null) {
                charge = plugin.economyManager.consumePoints(player,current.cost(),EconomyManager.groupConfig(acceptedPlan),acceptedConfig.getBoolean("daily-limit.enabled",true));
                if (charge == null) { tell(acceptedLanguage, sender, "public-ai-insufficient-points"); return; }
            }
            String name = player == null ? acceptedLanguage.get("console-name") : player.getName();
            String context = player == null ? resolveConsoleContext(current.contextTemplate(), name) : resolvePlayerContext(player,current);
            String prompt = acceptedLanguage.get("public-ai-context", "player", name, "context", context, "question", question);
            EconomyManager.Charge paid = charge;
            Runnable showQuestion = chat == null || player == null
                    ? () -> dispatch(new Message("public-ai-question", "player", name, "question", question),
                            null, null, () -> deliveryValid(session),acceptedLanguage)
                    : () -> dispatchChat(player, chat, session);
            startRequest(token, session, current, player == null ? null : player.getUniqueId(), question, prompt, paid,
                    sender instanceof org.bukkit.command.ConsoleCommandSender console ? console : null, showQuestion,generation);
            charge = null;
        } finally {
            if (charge != null && token.claimRefund(null)) plugin.economyManager.refundPoints(charge, current.cost());
            // A successfully launched worker owns the token until completion.
            synchronized (stateLock) {
                if (activeRequestToken == token && !launchedTokens.contains(token)) activeRequestToken = null;
            }
        }
        }
    }

    private final java.util.Map<Object,LanguageManager> requestLanguages=new ConcurrentHashMap<>();
    private final java.util.Map<Object,Long> requestVersions=new ConcurrentHashMap<>();
    private final Set<Object> launchedTokens = ConcurrentHashMap.newKeySet();

    private void startRequest(RequestLifecycle token, long session, Settings current, UUID asker,
            String question, String prompt, EconomyManager.Charge charge, org.bukkit.command.ConsoleCommandSender console,
            Runnable showQuestion,RuntimeConfiguration acceptedGeneration) {
        requestVersions.put(token,acceptedGeneration.version);
        requestLanguages.put(token,acceptedGeneration.languages);
        var acceptedClient=acceptedGeneration.http;
        var acceptedCache=acceptedGeneration.cache;
        SessionStamp stamp;
        synchronized (stateLock) {
            if (!active(token, session)) throw new CancellationException("Stale public request");
            stamp = activeStamp; launchedTokens.add(token);
            if (charge != null) pendingRefunds.put(token, new PendingCharge(charge, current.cost(), token));
        }
        PublicStream stream = current.profile().streamingEnabled() ? new PublicStream(current, token, session, asker,requestLanguages.get(token)) : null;
        final var titleSettings=acceptedGeneration.titles;
        var workerLease = acceptedGeneration.retain();
        try {
            showQuestion.run();
            plugin.schedulerAdapter.runAsync(() -> {
                boolean success = false;
                Exception failure = null;
                ConversationTitleService.Claim title = null;
                try {
                    var profile = current.profile();

                    var owner = ConversationOwner.publicAi();
                    var stored=plugin.sessions.loadActiveSession(owner).join();
                    if(!stored.ref().stamp().equals(stamp))throw new CancellationException("Public session changed");
                    var requestMemory=ConversationHistory.fromMessages(current.mode(),current.maxRounds(),stored.messages());
                    if(!requestMemory.canAddRound()) {
                        refundIfPending(token,null);
                        dispatch(new Message("public-ai-history-full"),null,null,()->deliveryValid(session),acceptedGeneration.languages);
                        synchronized(stateLock){if(activeRequestToken==token)history=requestMemory;}
                        if(stream!=null)stream.abort();
                        handleHistoryLimit();return;
                    }
                    var ref = titleSettings.enabled() ? stored.ref() : null;
                    boolean nativeTitleRequested = ref != null && ConversationTitleService.requestsNativeTitle(
                            titleSettings, ref, profile.adapter());
                    ApiAdapter.AdapterResponse response = plugin.chatManager.callApi(profile, requestMemory, prompt,
                            stream == null ? null : stream::accept, () -> active(token, session), nativeTitleRequested, token,acceptedClient,acceptedCache,acceptedGeneration);
                    ChatManager.requireAccepted(response);
                    if (response.completionStatus() == ApiAdapter.CompletionStatus.REFUSED && (response.content() == null || response.content().isBlank()))
                        response = new ApiAdapter.AdapterResponse(ChatManager.visibleContent(response), response.reasoning(), response.cacheUsage(), response.reasoningSignature(), response.contentBlocks(), response.completionStatus(), response.finishReason(), response.tokenUsage(), response.generatedTitle(), response.providerMetadataJson());
                    if (response.content() == null || response.content().isBlank()) throw new IOException("Empty public answer");
                    completeRequest(token, session, stamp, current, prompt, response, stream, console);
                    if (active(token, session) && ref != null && ConversationTitleService.canGenerate(titleSettings, ref)) {
                        title = plugin.titles.claim(stamp, question, titleSettings.maxLength()).join();
                    }
                    if (title != null) plugin.titles.generate(title, titleSettings, new ConversationTitleService.Target(
                            profile.providerName(), profile.adapter(), profile.baseUrl(), profile.apiKey(), profile.model(),profile.connection()),
                            question, response.content(), nativeTitleRequested, response.generatedTitle(),acceptedGeneration);
                    success = true;
                } catch (Exception error) {
                    failure = error;
                    if (stream != null) stream.abort();
                    if (active(token, session)) dispatch(error instanceof ChatManager.ResponseStatusException state
                            ? new Message("api-response-status", "status", state.status.name())
                            : new Message("public-ai-request-failed"), null, null, () -> deliveryValid(session), acceptedGeneration.languages);
                } finally {
                    workerLease.close();
                    if (!success) {
                        plugin.titles.finish(title, "");
                        refundIfPending(token, failure);
                    }
                    synchronized (stateLock) {
                        if (activeRequestToken == token) activeRequestToken = null;
                    }
                    launchedTokens.remove(token);
                    requestVersions.remove(token);
                    requestLanguages.remove(token);
                }
            });
        } catch (RuntimeException failure) {
            workerLease.close();
            launchedTokens.remove(token);
            requestVersions.remove(token);
            requestLanguages.remove(token);
            refundIfPending(token, failure);
            synchronized (stateLock) {
                if (activeRequestToken == token) activeRequestToken = null;
            }
            throw failure;
        }
    }

    private void completeRequest(Object token, long session, SessionStamp stamp, Settings current, String prompt,
            ApiAdapter.AdapterResponse response, PublicStream stream, org.bukkit.command.ConsoleCommandSender console) {
        var profile = current.profile();
        var round = ChatManager.completedRound(ChatManager.replayScope(profile.connection(),profile.providerName(),profile.model()), profile.adapter(), prompt, response.content(), response);
        long now = System.currentTimeMillis();
        var rows = round.stream().map(message -> new ConversationHistory.Message(message, now)).toList();
        CompletableFuture<Void> commit;
        synchronized (stateLock) {
            if (!active(token, session)) throw new CancellationException("Stale public session");
            commit = plugin.sessions.appendRound(stamp, rows,
                    profile.providerName(), profile.model(), () -> !stopped && activeRequestToken == token,
                    new ConversationRepository.Audit("public","public",profile.providerName(),profile.adapter().protocolId(),profile.model(),
                        requestVersions.getOrDefault(token,0L),current.cost(),pendingRefunds.containsKey(token)?pendingRefunds.get(token).charge().refundable:0,ChatManager.safeAuditParameters(com.google.gson.JsonParser.parseString(profile.nativeParameters()==null?"{}":profile.nativeParameters()).getAsJsonObject()).toString()));
        }
        commit.join();
        synchronized (stateLock) {
            if (!active(token, session)) return;
            history.addRound(round);
            pendingRefunds.remove(token);
        }
        String summary = publicSummary(current, response.reasoning());
        if (stream != null) stream.finish();
        var valid = (java.util.function.BooleanSupplier) () -> deliveryValid(session);
        var acceptedLanguage = requestLanguages.get(token);
        Message summaryMessage = summary == null || summary.isBlank() ? null : new Message("public-ai-summary", "text", summary);
        deliverResult(plugin.schedulerAdapter, valid, console, summaryMessage,
                new Message("public-ai-answer", "text", response.content()),
                message -> dispatch(message, null, null, valid, acceptedLanguage),
                (message, recipient) -> message.send(acceptedLanguage, recipient));
        if (checkHistoryLimit()) handleHistoryLimit();
    }

    /** Summary permission is distinct from permission to display a provider's raw reasoning. */
    static boolean thinkingEventAllowed(ChatManager.ApiRequestProfile profile, AiStreamClient.EventType type) {

        return switch (type) {
            case OPENAI_REASONING_SUMMARY -> "summary".equals(profile.display()) && profile.adapter() instanceof cn.xiaobingkuai123.mcai.adapter.OpenAIResponsesAdapter;
            case DEEPSEEK_REASONING -> "reasoning".equals(profile.display()) && profile.adapter() instanceof cn.xiaobingkuai123.mcai.adapter.DeepSeekAdapter;
            case GEMINI_THOUGHT_SUMMARY -> "summary".equals(profile.display()) && profile.includeThoughts() && profile.adapter() instanceof cn.xiaobingkuai123.mcai.adapter.GeminiAdapter;
            case ANTHROPIC_THINKING -> !"none".equals(profile.display()) && profile.adapter() instanceof cn.xiaobingkuai123.mcai.adapter.AnthropicAdapter;
            case RAW_REASONING -> "reasoning".equals(profile.display());
            default -> false;
        };
    }

    static void acceptPublicDelta(ChatManager.ApiRequestProfile profile,
            PublicBossBars bars, AiStreamClient.Delta delta) {
        if (delta.type() == AiStreamClient.EventType.FINAL_ANSWER
                || thinkingEventAllowed(profile, delta.type())) bars.accept(delta);
    }

    static <T> void deliverResult(SchedulerAdapter scheduler, java.util.function.BooleanSupplier valid,
            org.bukkit.command.ConsoleCommandSender console, T summary, T answer,
            java.util.function.Consumer<T> broadcast, java.util.function.BiConsumer<T, org.bukkit.command.ConsoleCommandSender> sendConsole) {
        if (!valid.getAsBoolean()) return;
        if (summary != null) broadcast.accept(summary);
        broadcast.accept(answer);
        // Direct response to the initiating console is independent of player chat logging.
        if (console != null) scheduler.runGlobalTask(() -> {
            if (valid.getAsBoolean()) sendConsole.accept(answer, console);
        });
    }

    private String publicSummary(Settings current, String reasoning) {
        return !"none".equals(current.display()) ? reasoning : null;
    }

    private boolean checkHistoryLimit() {
        synchronized (stateLock) { return settings.mode() == ConversationHistory.Mode.ACCUMULATE && history.capped(); }
    }

    private void handleHistoryLimit() {
        plugin.schedulerAdapter.runGlobalTask(() -> {
            long decision;
            synchronized (stateLock) {
                if (stopped || decisionState != DecisionState.NONE || !checkHistoryLimit()) return;
                decisionState = DecisionState.CHECKING_ADMINS;
                decision = ++decisionId;
                decisionAdmins.clear();
            }
            var players = new java.util.ArrayList<>(org.bukkit.Bukkit.getOnlinePlayers());
            var admins = new ConcurrentHashMap<UUID, org.bukkit.entity.Player>();
            var remaining = new java.util.concurrent.atomic.AtomicInteger(players.size() + 1);
            Runnable done = () -> {
                if (remaining.decrementAndGet() == 0 && !stopped) {
                    plugin.schedulerAdapter.runGlobalTask(() -> openAdminDecision(decision, admins));
                }
            };
            for (var candidate : players) {
                Runnable completed = FoliaScheduler.once(done);
                try {
                    plugin.schedulerAdapter.runTask(candidate, () -> {
                        try {
                            if (candidate.isOnline() && candidate.hasPermission("mcai.admin")) admins.put(candidate.getUniqueId(), candidate);
                        } finally { completed.run(); }
                    }, completed);
                } catch (RuntimeException e) { completed.run(); }
            }
            done.run();
        });
    }

    private void openAdminDecision(long decision, java.util.Map<UUID, org.bukkit.entity.Player> admins) {
        boolean reset;
        synchronized (stateLock) {
            if (stopped || decisionId != decision || decisionState != DecisionState.CHECKING_ADMINS) return;
            decisionAdmins.addAll(admins.keySet());
            reset = decisionAdmins.isEmpty();
            decisionState = DecisionState.PENDING;
        }
        if (reset) { resetSession(decision); return; }
        admins.forEach((id, admin) -> {
            try {
                plugin.schedulerAdapter.runTask(admin, () -> {
                    if (!admin.isOnline() || !admin.hasPermission("mcai.admin")) { onPlayerQuit(id); return; }
                    synchronized (stateLock) {
                        if (stopped || decisionId != decision || decisionState != DecisionState.PENDING) return;
                    }
                    GUIListener.openConfirmation(plugin, admin, ClearConfirmHolder.Action.PUBLIC_RESET_DECISION, decision);
                }, () -> onPlayerQuit(id));
            } catch (RuntimeException e) { onPlayerQuit(id); }
        });
        synchronized (stateLock) {
            if (decisionState == DecisionState.PENDING && decisionId == decision) {
                decisionTimeoutTask = decisionTimer.schedule(
                        () -> plugin.schedulerAdapter.runGlobalTask(() -> onDecisionTimeout(decision)),
                        60, TimeUnit.SECONDS);
            }
        }
    }

    void resolveAdminDecision(org.bukkit.entity.Player player, long decision, boolean accept) {
        // Called by the GUI on this player's entity scheduler; revalidate permission here too.
        if (!player.hasPermission("mcai.admin")) return;
        plugin.schedulerAdapter.runGlobalTask(() -> {
            if (accept) resetSession(decision);
            else lockSession(decision, "public-ai-session-locked");
        });
    }

    private void cancelDecisionTimeoutLocked() {
        if (decisionTimeoutTask != null) {
            decisionTimeoutTask.cancel(false);
            decisionTimeoutTask = null;
        }
    }

    private void resetSession(long decision) {
        CompletableFuture<ConversationRef> reset;
        synchronized (stateLock) {
            if (stopped || decisionId != decision || decisionState != DecisionState.PENDING) return;
            reset = changeSession(null, false);
        }
        reset.thenAccept(ref -> broadcastToAll(new Message("public-ai-session-reset"), null));
    }

    private void lockSession(long decision, String key) {
        synchronized (stateLock) {
            if (stopped || decisionId != decision || decisionState != DecisionState.PENDING) return;
            cancelDecisionTimeoutLocked();
            decisionState = DecisionState.LOCKED;
            ++decisionId;
            decisionAdmins.clear();
            plugin.sessions.setLocked(ConversationOwner.publicAi(), true).whenComplete((ignored, error) -> {
                if (error != null) plugin.getLogger().warning(plugin.languages().get("public-ai-save-failed"));
                else broadcastToAll(new Message(key), null);
            });
        }
    }
    void onDecisionTimeout(long decision) { lockSession(decision, "public-ai-decision-timeout"); }

    private void tell(LanguageManager language, CommandSender sender, String key) { sender.sendMessage(language.get(sender, key)); }

    private boolean deliveryValid(long session) {
        synchronized (stateLock) { return !stopped && session == sessionGeneration; }
    }

    private record Message(String key, String... placeholders) {
        void send(LanguageManager language, CommandSender recipient) {
            if ("public-ai-summary".equals(key) || "public-ai-answer".equals(key)) {
                var lines = DisplayText.lines(placeholders[1], 240);
                recipient.sendMessage(language.get(recipient, key, "text", lines.getFirst()));
                for (int i = 1; i < lines.size(); i++) recipient.sendMessage(lines.get(i).isEmpty() ? " " : lines.get(i));
            } else {
                recipient.sendMessage(language.get(recipient, key, placeholders));
            }
        }
    }

    private record Delivery(Message message, UUID only, UUID excluded, java.util.function.BooleanSupplier valid,LanguageManager language) {}
    private final java.util.Queue<Delivery> deliveries = new ConcurrentLinkedQueue<>();
    private final java.util.concurrent.atomic.AtomicBoolean dispatchScheduled = new java.util.concurrent.atomic.AtomicBoolean();

    private void broadcastToAll(Message message, UUID excludedPlayer) {
        dispatch(message, null, excludedPlayer, () -> !stopped);
    }

    private void dispatch(Message message, UUID only, UUID excluded, java.util.function.BooleanSupplier valid) {
        dispatch(message,only,excluded,valid,plugin.languages());
    }
    private void dispatch(Message message, UUID only, UUID excluded, java.util.function.BooleanSupplier valid,LanguageManager language) {
        if (stopped) return;
        deliveries.offer(new Delivery(message, only, excluded, valid,language));
        scheduleDispatch();
    }

    private void scheduleDispatch() {
        if (stopped || !dispatchScheduled.compareAndSet(false, true)) return;
        plugin.schedulerAdapter.runGlobalTask(() -> {
            if (stopped) { deliveries.clear(); dispatchScheduled.set(false); return; }
            var batch = new java.util.ArrayList<Delivery>();
            Delivery next;
            while ((next = deliveries.poll()) != null) batch.add(next);
            var online = new java.util.ArrayList<>(org.bukkit.Bukkit.getOnlinePlayers());
            var remaining = new java.util.concurrent.atomic.AtomicInteger(online.size() + 1);
            Runnable done = () -> {
                if (remaining.decrementAndGet() == 0) {
                    dispatchScheduled.set(false);
                    if (!deliveries.isEmpty()) scheduleDispatch();
                }
            };
            for (var recipient : online) {
                Runnable completed = FoliaScheduler.once(done);
                try {
                    plugin.schedulerAdapter.runTask(recipient, () -> {
                        try {
                            if (stopped || !recipient.isOnline()) return;
                            UUID id = recipient.getUniqueId();
                            for (Delivery delivery : batch) {
                                if (delivery.valid().getAsBoolean() && (delivery.only() == null || delivery.only().equals(id))
                                        && !id.equals(delivery.excluded())) delivery.message().send(delivery.language(), recipient);
                            }
                        } finally { completed.run(); }
                    }, completed);
                } catch (RuntimeException e) { completed.run(); }
            }
            done.run();
        });
    }

    static List<String> splitCodePoints(String text, int maxCodePoints) {
        return text == null ? List.of() : DisplayText.chunks(text, Math.max(1, maxCodePoints));
    }

    /** Separate Adventure bars: never registered in the private activeStreamOutputs map. */
    static final class PublicBossBars {
        private final SchedulerAdapter scheduler;
        private final java.util.function.BooleanSupplier valid;
        private final BiFunction<Player, String, String> labels;
        private final UUID only;
        private final java.util.Map<org.bukkit.entity.Player, net.kyori.adventure.bossbar.BossBar> bars = new ConcurrentHashMap<>();
        private final StringBuilder pendingPreview = new StringBuilder();
        private final int bufferPoints;
        private boolean receivingAnswer;
        private String previewSegment;
        private boolean resetPreview;
        private record Preview(String text, boolean answering) {}
        private volatile Preview preview = new Preview("", false);
        private volatile boolean closed;

        PublicBossBars(SchedulerAdapter scheduler, java.util.function.BooleanSupplier valid,
                BiFunction<Player, String, String> labels, UUID only, int bufferPoints) {
            this.scheduler = scheduler; this.valid = valid; this.labels = labels; this.only = only;
            this.bufferPoints = bufferPoints;
        }
        synchronized void accept(AiStreamClient.Delta delta) {
            if (closed || !valid.getAsBoolean()) return;
            if (delta.content() != null && !delta.content().isEmpty()) {
                if (!receivingAnswer) pendingPreview.setLength(0);
                receivingAnswer = true;
                pendingPreview.append(delta.content());
            } else if (!receivingAnswer && delta.reasoning() != null && !delta.reasoning().isEmpty()) {
                if (!java.util.Objects.equals(previewSegment, delta.segmentId())) {
                    previewSegment = delta.segmentId();
                    pendingPreview.setLength(0);
                    resetPreview = true;
                }
                pendingPreview.append(delta.reasoning());
            }
        }
        synchronized boolean readyEarly() {
            return !closed && pendingPreview.codePointCount(0, pendingPreview.length()) >= bufferPoints;
        }
        private synchronized void publishPreview() {
            if (pendingPreview.isEmpty()) return;
            Preview previous = preview;
            String value = (!resetPreview && receivingAnswer == previous.answering() ? previous.text() : "")
                    + org.bukkit.ChatColor.stripColor(pendingPreview.toString()).replaceAll("[\\p{Cc}\\p{Cf}]", " ");
            resetPreview = false;
            int count = value.codePointCount(0, value.length());
            preview = new Preview(count > 48 ? value.substring(value.offsetByCodePoints(0, count - 48)) : value,
                    receivingAnswer);
            pendingPreview.setLength(0);
        }
        // Called only by the global coordinator; all Player operations are dispatched individually.
        void refresh(List<org.bukkit.entity.Player> online) {
            if (closed || !valid.getAsBoolean()) return;
            publishPreview();
            for (var player : online) {
                try {
                    scheduler.runTask(player, () -> {
                        if (closed || !valid.getAsBoolean() || !player.isOnline()
                                || (only != null && !only.equals(player.getUniqueId()))) return;
                        try {
                            Preview current = preview;
                            boolean answer = current.answering();
                            String title = org.bukkit.ChatColor.stripColor(labels.apply(player, answer ? "stream-answer-title" : "stream-thinking-title"));
                            var name = net.kyori.adventure.text.Component.text(title + (current.text().isEmpty() ? "" : " · " + current.text()));
                            var bar = bars.get(player);
                            var color = answer ? net.kyori.adventure.bossbar.BossBar.Color.BLUE : net.kyori.adventure.bossbar.BossBar.Color.PURPLE;
                            if (bar == null) {
                                bar = net.kyori.adventure.bossbar.BossBar.bossBar(name, 1, color,
                                        net.kyori.adventure.bossbar.BossBar.Overlay.PROGRESS);
                                bars.put(player, bar);
                                player.showBossBar(bar);
                            } else { bar.name(name); bar.color(color); }
                        } catch (RuntimeException ignored) { remove(player); }
                    }, () -> bars.remove(player));
                } catch (RuntimeException ignored) { bars.remove(player); }
            }
        }
        void remove(org.bukkit.entity.Player player) {
            var bar = bars.remove(player);
            if (bar != null) try { player.hideBossBar(bar); } catch (RuntimeException ignored) { }
        }
        void close() {
            closed = true;
            bars.forEach((player, bar) -> {
                try { scheduler.runTask(player, () -> remove(player), () -> bars.remove(player)); }
                catch (RuntimeException ignored) { bars.remove(player); }
            });
        }
    }

    private final Set<PublicStream> publicStreams = ConcurrentHashMap.newKeySet();
    private final class PublicStream {
        private final Object token;
        private final long session;
        private final Settings current;
        private final PublicBossBars bars;
        private volatile boolean closed;
        private final boolean hasAudience;
        private final java.util.concurrent.atomic.AtomicBoolean earlyRefreshScheduled = new java.util.concurrent.atomic.AtomicBoolean();
        PublicStream(Settings current, Object token, long session, UUID asker,LanguageManager acceptedLanguage) {
            this.current = current; this.token = token; this.session = session;
            boolean onlyAsker = "asker".equals(current.audience());
            hasAudience = !onlyAsker || asker != null;
            bars = new PublicBossBars(plugin.schedulerAdapter, this::canRefresh,
                    acceptedLanguage::get, onlyAsker ? asker : null, current.bufferPoints());
            publicStreams.add(this);
            if (hasAudience) scheduleRefresh(this::tick, 0);
        }
        private boolean canRefresh() {
            return hasAudience && !closed && active(token, session);
        }
        private void scheduleRefresh(Runnable task, long delayTicks) {
            try {
                if (delayTicks == 0) plugin.schedulerAdapter.runGlobalTask(task);
                else plugin.schedulerAdapter.runTaskLater(null, task, delayTicks);
            } catch (RuntimeException ignored) { abort(); }
        }
        private void refresh() {
            bars.refresh(List.copyOf(org.bukkit.Bukkit.getOnlinePlayers()));
        }
        private void tick() {
            if (!canRefresh()) return;
            refresh();
            scheduleRefresh(this::tick, current.flushTicks());
        }
        void accept(AiStreamClient.Delta delta) {
            if (!canRefresh()) return;
            acceptPublicDelta(current.profile(), bars, delta);
            if (bars.readyEarly() && earlyRefreshScheduled.compareAndSet(false, true)) {
                scheduleRefresh(() -> {
                    earlyRefreshScheduled.set(false);
                    if (canRefresh() && bars.readyEarly()) refresh();
                }, 0);
            }
        }
        void finish() { abort(); }
        void abort() {
            closed = true;
            bars.close();
            publicStreams.remove(this);
        }
    }

    private void refundIfPending(Object token, Exception failure) {
        PendingCharge pending;
        synchronized (stateLock) {
            pending = pendingRefunds.remove(token);
        }
        if (pending != null && pending.lifecycle().claimRefund(failure))
            plugin.economyManager.refundPoints(pending.charge(), pending.cost());
    }

    private List<PendingCharge> invalidateRequests() {

        if (activeRequestToken instanceof RequestLifecycle lifecycle) lifecycle.cancel();
        List<PendingCharge> refunds = List.copyOf(pendingRefunds.values());
        pendingRefunds.clear();
        return refunds;
    }

    private void refundAll(List<PendingCharge> refunds) {
        for (PendingCharge pending : refunds) {
            pending.lifecycle().cancel();
            if (pending.lifecycle().claimRefund(null)) plugin.economyManager.refundPoints(pending.charge(), pending.cost());
        }
    }

    CompletableFuture<ConversationRef> clearHistory() { return changeSession(null, true); }

    CompletableFuture<ConversationRef> switchSession(SessionTarget target) { return changeSession(target, false); }

    CompletableFuture<ConversationRef> newSession() { return changeSession(null, false); }

    private CompletableFuture<ConversationRef> changeSession(SessionTarget target, boolean clear) {
        return changeSession(target, clear, false);
    }

    CompletableFuture<ConversationRef> deleteSession(SessionTarget target) { return changeSession(target, false, true); }

    private CompletableFuture<ConversationRef> changeSession(SessionTarget target, boolean clear, boolean delete) {
        var owner = ConversationOwner.publicAi();
        if (target != null && !target.key().owner().equals(owner))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Not a public session"));
        List<PendingCharge> refunds;
        CompletableFuture<ConversationRepository.Session> change;
        synchronized (stateLock) {
            if (stopped || !initialized || loading) return CompletableFuture.failedFuture(new IllegalStateException("Public AI session is busy"));
            loading = true;
            ++sessionGeneration;
            ++decisionId;
            cancelDecisionTimeoutLocked();
            refunds = invalidateRequests();
            activeRequestToken = null;
            decisionAdmins.clear();
            if (delete) change = plugin.sessions.deleteConversation(target).thenCompose(ref -> plugin.sessions.loadActiveSession(owner));
            else if (clear) change = plugin.sessions.deleteAllConversations(owner).thenCompose(ref -> plugin.sessions.loadActiveSession(owner));
            else if (target == null) change = plugin.sessions.createConversation(owner).thenCompose(ref -> plugin.sessions.loadActiveSession(owner));
            else change = plugin.sessions.setActiveConversation(target).thenCompose(ref -> plugin.sessions.loadActiveSession(owner));
            if (clear) change = change.thenCompose(session -> plugin.sessions.setLocked(owner, false).thenApply(ignored -> session));
        }
        refundAll(refunds);
        publicStreams.forEach(PublicStream::abort);
        return change.whenComplete((session, error) -> {
            synchronized (stateLock) {
                if (!stopped && error == null) {
                    loadSession(session);
                    if (clear || decisionState != DecisionState.LOCKED) decisionState = DecisionState.NONE;
                } else if (decisionState != DecisionState.LOCKED) decisionState = DecisionState.NONE;
                loading = false;
            }
            if (error != null) plugin.getLogger().warning("Unable to change public AI session");
        }).thenApply(ConversationRepository.Session::ref);
    }
    void onViewerQuit(org.bukkit.entity.Player player) {
        // PlayerQuitEvent runs on this player's owning thread; never cancel the shared request.
        publicStreams.forEach(stream -> stream.bars.remove(player));
    }

    void onPlayerQuit(UUID playerId) {
        if (stopped) return;
        plugin.schedulerAdapter.runGlobalTask(() -> {
            long decision;
            synchronized (stateLock) {
                if (stopped || decisionState != DecisionState.PENDING || !decisionAdmins.remove(playerId)
                        || !decisionAdmins.isEmpty()) return;
                decision = decisionId;
            }
            resetSession(decision);
        });
    }

    void shutdown() {
        List<PendingCharge> refunds;
        synchronized (stateLock) {
            if (stopped) return;
            stopped = true; ++sessionGeneration;
            refunds = invalidateRequests();
            activeRequestToken = null;
        }
        refundAll(refunds);
        publicStreams.forEach(PublicStream::abort);
        synchronized (stateLock) { cancelDecisionTimeoutLocked(); }
        deliveries.clear();
        decisionTimer.shutdownNow();
    }
}
