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
    volatile RuntimeConfiguration runtime;
    private final ThreadLocal<org.bukkit.configuration.file.FileConfiguration> candidateConfiguration = new ThreadLocal<>();
    @Override public org.bukkit.configuration.file.FileConfiguration getConfig() {
        var candidate = candidateConfiguration.get();
        var current=runtime;
        return candidate != null ? candidate : current != null ? current.configuration() : super.getConfig();
    }
    private FloodgateApi floodgateApi;
    private boolean floodgateEnabled;

    SchedulerAdapter schedulerAdapter;
    final AtomicBoolean isReloading = new AtomicBoolean(false);



    final Map<UUID, Object> sessionViews = new ConcurrentHashMap<>();
    ConversationRepository sessions;
    ConversationTitleService titles;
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
            String model, boolean thinking, String display, String nativeParameters, int cost,
            long version, org.bukkit.configuration.ConfigurationSection configuration,
            RuntimeConfiguration.Connection connection) {
        @Override public String toString() { return "RequestOption[connection=" + provider + ", model=" + model + ", version=" + version + "]"; }
    }



    CommandHandler commandHandler;
    ChatManager chatManager;
    PublicAiManager publicAiManager;
    EconomyManager economyManager;

    final RequestRateLimiter rateLimiter = new RequestRateLimiter();

    final Map<UUID, String> waitingInputType = new ConcurrentHashMap<>();
    final java.util.Map<UUID, java.util.function.Consumer<String>> sessionRenameInputs = new java.util.concurrent.ConcurrentHashMap<>();
    final Map<UUID, java.util.function.IntConsumer> purchaseInputs=new ConcurrentHashMap<>();
    final Map<UUID, Long> inputVersions=new ConcurrentHashMap<>();
    final Map<UUID, String> selectedChatMode = new ConcurrentHashMap<>();

    // 每个请求一个 token，防止旧 worker 的 finally 误删新请求的占位。
    final Map<UUID, Object> activePlayerRequests = new ConcurrentHashMap<>();
    final Map<UUID, PlayerStreamOutput> activeStreamOutputs = new ConcurrentHashMap<>();


    @Override
    public void onEnable() {
        initializeConfigurationFiles();
        var startupLanguage = new LanguageManager(this);
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            schedulerAdapter = new FoliaScheduler(this);
            getLogger().info(startupLanguage.get("log-folia-detected"));
        } catch (ClassNotFoundException e) {
            schedulerAdapter = new BukkitScheduler(this);
        }
        if (!initializeEconomy()) {
            getLogger().warning(startupLanguage.get("log-vault-not-found"));
        }
        refreshConfigurationCache();

        var databasePath = getDataFolder().toPath().toAbsolutePath().normalize();
        var databaseFile = databasePath.resolve(getConfig().getString("ai.sessions.database.file", "conversations.db")).normalize();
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
        if (Bukkit.getPluginManager().isPluginEnabled("floodgate")) {
            try {
                floodgateApi = FloodgateApi.getInstance();
                floodgateEnabled = floodgateApi != null;
            } catch (RuntimeException | LinkageError unavailable) {
                getLogger().warning("Floodgate API unavailable; using Java menus");
            }
        }
        economyManager = new EconomyManager(this);
        titles = new ConversationTitleService(sessions, getLogger());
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
        synchronized (this) { configurationStopped = true; }
        if (chatManager != null) chatManager.invalidateConsoleRequest();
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
        rateLimiter.close();
        waitingInputType.clear();
        selectedChatMode.clear();
        inputVersions.clear();
        sessionViews.clear();
        sessionRenameInputs.clear();
        purchaseInputs.clear();
        synchronized (this) {
            configurationStopped = true;
            if (runtime != null) runtime.shutdown();
            retiredConfigurations.forEach(RuntimeConfiguration::shutdown);
            retiredConfigurations.clear();
        }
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

    public FloodgateApi getFloodgateApi() { return floodgateApi; }
    public boolean isFloodgateEnabled() { return floodgateEnabled; }
    LanguageManager languages() { return runtime.languages; }
    SoundManager sounds() { return runtime.sounds; }

    boolean initializeEconomy() {
        RegisteredServiceProvider<Economy> provider = Bukkit.getServicesManager().getRegistration(Economy.class);
        return provider != null && provider.getProvider() != null;
    }

    private boolean configurationStopped;
    private final Set<RuntimeConfiguration> retiredConfigurations = ConcurrentHashMap.newKeySet();
    synchronized RuntimeConfiguration.Lease acquireConfiguration() {
        if (configurationStopped) throw new java.util.concurrent.CancellationException("Plugin is stopping");
        return runtime.retain();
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
        return prepareConfigurationCandidate(candidate, this::createLanguages, this::createSounds);
    }
    LanguageManager createLanguages() { return new LanguageManager(this); }
    SoundManager createSounds() { return new SoundManager(this); }
    RuntimeConfiguration prepareConfigurationCandidate(org.bukkit.configuration.file.FileConfiguration candidate,
            java.util.function.Supplier<LanguageManager> languageFactory, java.util.function.Supplier<SoundManager> soundFactory) {
        candidateConfiguration.set(candidate);
        Map<String, PersonalMode> nextModes = new LinkedHashMap<>();
        RuntimeConfiguration next = null;
        try {
            for(String path:List.of("ai.request","ai.personal","ai.public","ai.sessions"))
                if(!candidate.isConfigurationSection(path))throw RuntimeConfiguration.error("config.yml:"+path,"required section missing");
            next=RuntimeConfiguration.read(getDataFolder(),candidate,runtime==null?1:runtime.version+1);
            for(var option:next.options.values()) {
                var connection=next.connections.get(option.adapter());
                var adapter=createAdapter(connection, candidate.getInt("ai.request.timeout-seconds", 120));
                nextModes.put(option.key(),new PersonalMode(connection.id(),adapter,connection.key(),connection.base(),option.model(),
                    !"disabled".equals(option.state()),option.display(),option.parameters(),option.cost(),next.version,candidate,connection));
            }
            StreamFlushPolicy.bufferPoints(candidate,"ai.personal.streaming.reasoning-buffer-code-points");
            SessionDisplay.zone(candidate, java.time.ZoneId.systemDefault());
            var titleSettings=ConversationTitleService.Settings.read(candidate, next.connections);
            next.titles = titleSettings;
            if(titleSettings.mode()==ConversationTitleService.Mode.CONNECTION) {
                var target=titleSettings.deepSeek();titleSettings.validateTarget(target.adapter().protocolId(),target.connection().provider());
            } else if(titleSettings.mode()==ConversationTitleService.Mode.SAME_MODEL) {
                for(var option:next.options.values()) {var connection=next.connections.get(option.adapter());titleSettings.validateTarget(connection.protocol(),connection.provider());}
            }
            var publicCandidate=PublicAiManager.Settings.read(candidate, next.connections);
            next.publicSettings = publicCandidate;
            if(titleSettings.mode()==ConversationTitleService.Mode.SAME_MODEL) {
                var connection=publicCandidate.profile().connection();titleSettings.validateTarget(connection.protocol(),connection.provider());
            }
        next.prepare(candidate,nextModes);
        // Prepare resources before making the generation visible. Old clients stay usable.
            next.languages=languageFactory.get();
            next.sounds=soundFactory.get();
            next.http=java.net.http.HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(Math.max(1,candidate.getInt("ai.request.timeout-seconds",120)))).build();
            next.cache=new GeminiCachedContentManager(next.http,Math.max(1,candidate.getInt("ai.request.timeout-seconds",120)));
            next.requireComplete();
            return next;
        } catch (Exception failure) {
            if (next != null) next.retire();
            throw new IllegalArgumentException(failure.getMessage(), failure);
        } finally {
            candidateConfiguration.remove();
        }
    }

    synchronized void publishConfiguration(RuntimeConfiguration next) {
        next.requireComplete();
        if (configurationStopped) {
            next.retire();
            throw new java.util.concurrent.CancellationException("Plugin is stopping");
        }
        var previous = runtime;
        runtime = next;
        if (previous != null) {
            retiredConfigurations.add(previous);
            previous.onClose(() -> retiredConfigurations.remove(previous));
            previous.retire();
        }
        retiredConfigurations.removeIf(RuntimeConfiguration::resourcesClosed);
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

    static ApiAdapter createAdapter(RuntimeConfiguration.Connection connection, int timeout) {
        return switch (connection.protocol()) {
            case "chat" -> "deepseek".equals(connection.provider()) ? new DeepSeekAdapter(timeout) : new OpenAIAdapter(timeout);
            case "responses" -> new OpenAIResponsesAdapter(timeout);
            case "messages" -> new AnthropicAdapter(timeout, connection.version());
            case "generate-content" -> new GeminiAdapter(timeout);
            default -> throw new IllegalArgumentException("Unsupported protocol");
        };
    }

    public boolean isBedrockPlayer(Player player) {
        try {
            return floodgateEnabled && Bukkit.getPluginManager().isPluginEnabled("floodgate")
                    && floodgateApi.isFloodgatePlayer(player.getUniqueId());
        } catch (RuntimeException | LinkageError unavailable) { return false; }
    }

    boolean shouldUseBedrockGui(Player player) {
        if (!isBedrockPlayer(player)) return false;
        var policy = runtime.guiSelection;
        if (!policy.enabled()) return true;
        String input = null, device = null;
        try {
            var info = floodgateApi.getPlayer(player.getUniqueId());
            if (info != null) {
                input = FloodgateMetadata.input(info);
                device = FloodgateMetadata.device(info);
            }
        } catch (RuntimeException | LinkageError unavailable) { /* apply configured fallback */ }
        return policy.useBedrock(true, input, device);
    }

    java.util.concurrent.CompletableFuture<ConversationRef> clearConsoleHistory() {
        chatManager.invalidateConsoleRequest();
        return sessions.deleteAllConversations(ConversationOwner.console());
    }

    java.util.concurrent.CompletableFuture<ConversationRef> clearPlayerHistory(UUID id) {
        synchronized (playerHistoryLock(id)) {
            invalidatePlayerRequests(id);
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
        boolean bedrock=shouldUseBedrockGui(player);
        GroupMenus.show(this,player,"round-limit","lang:round-limit-title","",List.of(
            new GroupMenus.Entry("new","lang:round-limit-next",List.of(),()->new SessionMenus(this,player,ConversationOwner.player(player.getUniqueId()),bedrock,player::closeInventory).create()),
            new GroupMenus.Entry("cancel","lang:round-limit-cancel",List.of(),player::closeInventory)),0,player::closeInventory,bedrock);
    }
}
