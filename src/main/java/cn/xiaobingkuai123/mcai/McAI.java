package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.*;
import net.milkbowl.vault.economy.Economy;
import org.bukkit.Bukkit;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import org.geysermc.floodgate.api.FloodgateApi;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class McAI extends JavaPlugin {
    private static McAI instance;
    volatile RuntimeConfiguration runtime;
    private volatile org.bukkit.configuration.file.FileConfiguration acceptedConfiguration;
    private final ThreadLocal<org.bukkit.configuration.file.FileConfiguration> candidateConfiguration = new ThreadLocal<>();
    @Override public org.bukkit.configuration.file.FileConfiguration getConfig() {
        var candidate = candidateConfiguration.get();
        var current=runtime;
        return candidate != null ? candidate : current!=null&&current.configuration()!=null?current.configuration():acceptedConfiguration != null ? acceptedConfiguration : super.getConfig();
    }
    private volatile java.net.http.HttpClient httpClient;
    private Economy economy;
    private FloodgateApi floodgateApi;
    private boolean floodgateEnabled;

    LanguageManager languageManager;
    SoundManager soundManager;
    SchedulerAdapter schedulerAdapter;
    final AtomicBoolean isReloading = new AtomicBoolean(false);


    final Map<UUID, ConversationHistory> conversationMemories = new ConcurrentHashMap<>();

    final Map<UUID, Object> sessionViews = new ConcurrentHashMap<>();
    ConversationRepository sessions;
    ConversationTitleService titles;
    final Map<UUID, Long> activeSessionIds = new ConcurrentHashMap<>();
    GeminiCachedContentManager geminiCachedContentManager;
    volatile Map<String, PersonalMode> personalModes = Map.of();
    Map<String,PersonalMode> requestModes() {
        var current=runtime;
        return current!=null&&current.configuration()!=null?current.requests():personalModes;
    }
    private final Map<UUID, Object> playerHistoryLocks = new ConcurrentHashMap<>();
    private final Map<UUID, Long> playerHistoryGenerations = new ConcurrentHashMap<>();
    Object playerHistoryLock(UUID id) { return playerHistoryLocks.computeIfAbsent(id, ignored -> new Object()); }
    long playerHistoryGeneration(UUID id) { return playerHistoryGenerations.getOrDefault(id, 0L); }
    void invalidatePlayerRequests(UUID id) {
        Object request = activePlayerRequests.remove(id);
        playerHistoryGenerations.merge(id, 1L, Long::sum);
        if (request instanceof RequestLifecycle lifecycle) lifecycle.cancel();
    }

    record PersonalMode(String provider, ApiAdapter adapter, String apiKey, String baseUrl,
            String model, int maxTokens, boolean thinking, String strengthType, int thinkingBudget,
            String strengthValue, String display, String nativeParameters, int cost, long version, org.bukkit.configuration.ConfigurationSection configuration, RuntimeConfiguration.Connection connection) {
        @Override public String toString(){return "RequestOption[connection="+provider+", model="+model+", version="+version+"]";}
        String reasoningEffort() { return "budget".equals(strengthType) ? null : strengthValue; }
    }


    CommandHandler commandHandler;
    ChatManager chatManager;
    PublicAiManager publicAiManager;
    EconomyManager economyManager;

    final RequestRateLimiter rateLimiter = new RequestRateLimiter();

    final Map<UUID, String> waitingInputType = new ConcurrentHashMap<>();
    final java.util.Map<UUID, java.util.function.Consumer<String>> sessionRenameInputs = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, Long> inputVersions=new ConcurrentHashMap<>();
    final Map<UUID, String> selectedChatMode = new ConcurrentHashMap<>();

    // 每个请求一个 token，防止旧 worker 的 finally 误删新请求的占位。
    final Map<UUID, Object> activePlayerRequests = new ConcurrentHashMap<>();
    final Map<UUID, PlayerStreamOutput> activeStreamOutputs = new ConcurrentHashMap<>();


    @Override
    public void onEnable() {
        instance = this;
        initializeConfigurationFiles();
        languageManager = new LanguageManager(this);
        soundManager = new SoundManager(this);
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            schedulerAdapter = new FoliaScheduler(this);
            getLogger().info(languageManager.get("log-folia-detected"));
        } catch (ClassNotFoundException e) {
            schedulerAdapter = new BukkitScheduler(this);
        }
        if (!initializeEconomy()) {
            getLogger().warning(languageManager.get("log-vault-not-found"));
        }
        refreshConfigurationCache();

        var databasePath = getDataFolder().toPath().toAbsolutePath().normalize();
        var databaseFile = databasePath.resolve(getConfig().getString("ai.sessions.database.file", "sessions.db")).normalize();
        if (!databaseFile.startsWith(databasePath) || databaseFile.equals(databasePath)) {
            throw new IllegalArgumentException("ai.sessions.database.file must be inside the plugin data folder");
        }
        sessions = new ConversationRepository(databaseFile.toFile(),
                getConfig().getInt("ai.sessions.database.busy-timeout-ms", 5000),
                Math.max(1, getConfig().getInt("ai.sessions.context.max-sessions-per-owner", 100)),
                id -> economyManager.resolveSessionLimit(id));
        sessions.ready().exceptionally(error -> {
            getLogger().log(java.util.logging.Level.SEVERE, "Unable to initialize session storage", error);
            schedulerAdapter.runTask(getServer().getConsoleSender(), () -> getServer().getPluginManager().disablePlugin(this));
            return null;
        });
        httpClient=runtime.http;
        geminiCachedContentManager=runtime.cache;
        if (Bukkit.getPluginManager().getPlugin("floodgate") != null) {
            floodgateApi = FloodgateApi.getInstance();
            floodgateEnabled = true;
        }
        economyManager = new EconomyManager(this);
        titles = new ConversationTitleService(sessions, this::getHttpClient, getLogger());
        chatManager = new ChatManager(this, economyManager);
        publicAiManager = new PublicAiManager(this);
        commandHandler = new CommandHandler(this, chatManager, economyManager);
        PluginCommand aiCommand = getCommand("ai");
        if (aiCommand != null) {
            aiCommand.setExecutor(commandHandler);
            aiCommand.setTabCompleter(commandHandler);
        }
        getServer().getPluginManager().registerEvents(new GUIListener(this), this);
        getServer().getPluginManager().registerEvents(new ChatInputListener(this), this);
        getServer().getPluginManager().registerEvents(new PlayerQuitListener(this), this);
        economyManager.loadDailyUsageData();
    }

    @Override
    public void onDisable() {
        if (publicAiManager != null) publicAiManager.shutdown();
        // Folia 热禁用时无法跨区域清除在线玩家的 BossBar。
        // 接受限制：BossBar 保留到玩家断开连接。
        for (PlayerStreamOutput output : activeStreamOutputs.values()) {
            output.closeOnDisable();
        }
        activeStreamOutputs.clear();
        activePlayerRequests.values().forEach(request -> {
            if (request instanceof RequestLifecycle lifecycle) lifecycle.cancel();
        });
        activePlayerRequests.clear();

        if (economyManager != null) economyManager.closeAndSave();
        if (titles != null) titles.close();
        if (sessions != null) sessions.close();
        activeSessionIds.clear();
        conversationMemories.clear();
        rateLimiter.close();
        waitingInputType.clear();
        selectedChatMode.clear();
        inputVersions.clear();
        sessionViews.clear();
        sessionRenameInputs.clear();
        for(var generation=runtime;generation!=null;generation=generation.previous) {
            if(generation.cache!=null)generation.cache.close();
            if(generation.http!=null)generation.http.shutdownNow();
        }
        if (geminiCachedContentManager != null) geminiCachedContentManager.close();
        if(httpClient!=null)httpClient.shutdownNow();
        httpClient = null;
    }

    private void initializeConfigurationFiles() {
        var folder = getDataFolder();
        boolean existingInstallation = folder.exists() && (folder.list() == null || folder.list().length > 0);
        if (existingInstallation) {
            RuntimeConfiguration.requireFiles(folder);
            return;
        }
        for (String file : RuntimeConfiguration.FILES) saveResource(file, false);
    }
    java.io.File pluginFile() { return getFile(); }

    public static McAI getInstance() { return instance; }
    public Economy getEconomy() { return economy; }
    public FloodgateApi getFloodgateApi() { return floodgateApi; }
    public boolean isFloodgateEnabled() { return floodgateEnabled; }
    LanguageManager languages(){var current=runtime;return current!=null&&current.languages!=null?current.languages:languageManager;}
    SoundManager sounds(){var current=runtime;return current!=null&&current.sounds!=null?current.sounds:soundManager;}
    public java.net.http.HttpClient getHttpClient() { var current=runtime;return current!=null&&current.http!=null?current.http:httpClient; }

    boolean initializeEconomy() {
        RegisteredServiceProvider<Economy> provider = Bukkit.getServicesManager().getRegistration(Economy.class);
        if (provider == null) { economy = null; return false; }
        economy = provider.getProvider();
        return economy != null;
    }

    void refreshConfigurationCache() {
        var candidate=new org.bukkit.configuration.file.YamlConfiguration();
        try {candidate=RuntimeConfiguration.load(getDataFolder(),"config.yml");}
        catch(Exception failure){throw new IllegalArgumentException("config.yml: unable to parse configuration",failure);}
        applyConfigurationCandidate(candidate);
    }

    synchronized void applyConfigurationCandidate(org.bukkit.configuration.file.FileConfiguration candidate) {
        publishConfiguration(prepareConfigurationCandidate(candidate));
    }

    RuntimeConfiguration prepareConfigurationCandidate(org.bukkit.configuration.file.FileConfiguration candidate) {
        candidateConfiguration.set(candidate);
        Map<String, PersonalMode> nextModes = new LinkedHashMap<>();
        RuntimeConfiguration next;
        try {
            for(String path:List.of("ai.request","ai.personal","ai.public","ai.sessions"))
                if(!candidate.isConfigurationSection(path))throw RuntimeConfiguration.error("config.yml:"+path,"required section missing");
            next=RuntimeConfiguration.read(getDataFolder(),candidate,runtime==null?1:runtime.version+1);
            for(var option:next.options.values()) {
                var connection=next.connections.get(option.adapter());
                var adapter=createAdapter(option.adapter());
                nextModes.put(option.key(),new PersonalMode(connection.id(),adapter,connection.key(),connection.base(),option.model(),32768,
                    !"disabled".equals(option.state()),"native",0,null,option.display(),option.parameters(),option.cost(),next.version,candidate,connection));
            }
            StreamFlushPolicy.bufferPoints(candidate,"ai.personal.streaming.reasoning-buffer-code-points");
            SessionDisplay.zone(candidate, java.time.ZoneId.systemDefault());
            var titleSettings=ConversationTitleService.Settings.read(candidate);
            if(titleSettings.mode()==ConversationTitleService.Mode.CONNECTION) {
                var target=titleSettings.deepSeek();titleSettings.validateTarget(target.adapter().protocolId(),target.connection().provider());
            } else if(titleSettings.mode()==ConversationTitleService.Mode.SAME_MODEL) {
                for(var option:next.options.values()) {var connection=next.connections.get(option.adapter());titleSettings.validateTarget(connection.protocol(),connection.provider());}
            }
            var publicCandidate=PublicAiManager.Settings.read(this);
            if(titleSettings.mode()==ConversationTitleService.Mode.SAME_MODEL) {
                var connection=publicCandidate.profile().connection();titleSettings.validateTarget(connection.protocol(),connection.provider());
            }
        } catch(Exception failure) {candidateConfiguration.remove();throw new IllegalArgumentException(failure.getMessage(),failure);}
        next.prepare(candidate,nextModes);
        // Prepare resources before making the generation visible. Old clients stay usable.
        try {
            next.languages=languageManager==null?null:new LanguageManager(this);
            next.sounds=soundManager==null?null:new SoundManager(this);
            next.publicSettings=PublicAiManager.Settings.read(this);
            next.titles=ConversationTitleService.Settings.read(candidate);
            next.http=java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(Math.max(1,candidate.getInt("ai.request.timeout-seconds",120)))).build();
            next.cache=new GeminiCachedContentManager(next.http,Math.max(1,candidate.getInt("ai.request.timeout-seconds",120)));
        } catch(RuntimeException failure){candidateConfiguration.remove();throw failure;}
        candidateConfiguration.remove();
        return next;
    }

    synchronized void publishConfiguration(RuntimeConfiguration next) {
        // Validation and resource preparation finish before this generation is published.
        next.previous = runtime;
        personalModes = next.requests();
        languageManager = next.languages;
        soundManager = next.sounds;
        acceptedConfiguration = next.configuration();
        runtime = next;
    }

    static void validateBaseUrl(String base) {
        java.net.URI uri;
        try {
            uri = java.net.URI.create(base);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Invalid AI base URL");
        }
        String host = uri.getHost();
        if (host == null || uri.getRawQuery() != null || uri.getRawFragment() != null || uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Invalid AI base URL");
        }
        if ("https".equalsIgnoreCase(uri.getScheme())) return;
        if ("http".equalsIgnoreCase(uri.getScheme()) && ("localhost".equalsIgnoreCase(host)
                || "127.0.0.1".equals(host) || "[::1]".equals(host))) return;
        throw new IllegalArgumentException("AI base URL requires HTTPS except for localhost and loopback addresses");
    }

    ApiAdapter createAdapter(String providerName) {
        var section = getConfig().getConfigurationSection("ai.adapters." + providerName);
        String apiType = section != null ? section.getString("api-type", "") : "";
        int timeout=getConfig().getInt("ai.request.timeout-seconds",120);
        String provider=RuntimeConfiguration.provider(providerName,section==null?null:section.getString("provider"));
        return switch(apiType.toLowerCase(Locale.ROOT)) {
            case "chat" -> "deepseek".equals(provider)?new DeepSeekAdapter(timeout):new OpenAIAdapter(timeout);
            case "responses" -> new OpenAIResponsesAdapter(timeout);
            case "messages" -> new AnthropicAdapter(timeout,section.getString("api-version","2023-06-01"));
            case "generate-content" -> new GeminiAdapter(timeout);
            default -> throw new IllegalArgumentException("config.yml:ai.adapters."+providerName+".api-type: unsupported protocol");
        };
    }

    public boolean isBedrockPlayer(Player player) {
        return floodgateEnabled && floodgateApi.isFloodgatePlayer(player.getUniqueId());
    }

    java.util.concurrent.CompletableFuture<ConversationRef> clearConsoleHistory() {
        chatManager.invalidateConsoleRequest();
        return sessions.deleteAllConversations(ConversationOwner.console());
    }

    java.util.concurrent.CompletableFuture<ConversationRef> clearPlayerHistory(UUID id) {
        synchronized (playerHistoryLock(id)) {
            invalidatePlayerRequests(id);
            activeSessionIds.remove(id);
            conversationMemories.remove(id);
            PlayerStreamOutput output = activeStreamOutputs.remove(id);
            if (output != null) {
                Player owner = getServer().getPlayer(id);
                if (owner != null) schedulerAdapter.runTask(owner, output::closeNow, output::closeOnDisable);
                else output.closeOnDisable();
            }
            return sessions.deleteAllConversations(ConversationOwner.player(id)).whenComplete((ref, error) -> {
                if (error != null) getLogger().log(java.util.logging.Level.WARNING, "Unable to clear player sessions", error);
            });
        }
    }

    void openNextRoundPrompt(Player player) {
        GroupMenus.show(this,player,"round-limit","lang:round-limit-title",List.of(
            new GroupMenus.Entry("new","lang:round-limit-next",List.of(),()->new SessionMenus(this,player,ConversationOwner.player(player.getUniqueId())).create()),
            new GroupMenus.Entry("cancel","lang:round-limit-cancel",List.of(),player::closeInventory)),0,player::closeInventory);
    }
}
