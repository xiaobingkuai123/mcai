package cn.xiaobingkuai123.mcai;

import cn.xiaobingkuai123.mcai.adapter.DeepSeekAdapter;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStreamReader;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;

class ChatTitleCommandTest {
    @TempDir Path data;

    @Test void chatCommandsPersistNativeTitlesAcrossAllSendersAndPersonalModes() throws Exception {
        var requests = new LinkedBlockingQueue<JsonObject>();
        var beforeReply = new java.util.concurrent.atomic.AtomicReference<Runnable>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                var body = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
                requests.add(body);
                Runnable action = beforeReply.getAndSet(null);
                if (action != null) action.run();
                boolean streaming = body.get("stream").getAsBoolean();
                boolean titled = body.has("title") && !body.toString().contains("Fallback question");
                String reply = streaming
                        ? "data: {\"choices\":[{\"delta\":{\"content\":\"Answer\"}}]}\n\n"
                            + "data: {\"choices\":[{\"delta\":" + (titled ? "{\"title\":\"Native title\"}" : "{}") + ",\"finish_reason\":\"stop\"}]}\n\ndata: [DONE]\n\n"
                        : "{\"choices\":[{\"message\":{\"content\":\"Answer\"" + (titled ? ",\"title\":\"Native title\"" : "") + "},\"finish_reason\":\"stop\"}]}";
                byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", streaming ? "text/event-stream" : "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        var bukkit = Bukkit.class.getDeclaredField("server");
        bukkit.setAccessible(true);
        Object original = bukkit.get(null);
        try (var http = HttpClient.newHttpClient(); var sessions = new ConversationRepository(data.toFile());
             var titles = new ConversationTitleService(sessions, () -> fail("Unexpected separate title request"), Logger.getAnonymousLogger())) {
            bukkit.set(null, proxy(Server.class, Map.of("getOnlinePlayers", List.of())));
            var config = YamlConfiguration.loadConfiguration(new InputStreamReader(getClass().getResourceAsStream("/config.yml"), StandardCharsets.UTF_8));
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            config.set("ai.public.adapter", "deepseek");
            config.set("ai.sessions.title.mode","same-model");
            config.set("ai.sessions.title.adapter","deepseek");config.set("ai.sessions.title.model","deepseek-v4-pro");
            config.set("ai.public.model", "deepseek-v4-pro");
            config.set("ai.public.thinking-state", "disabled");
            config.set("ai.public.thinking-display", "none");
            config.set("ai.public.enabled", true);
            config.set("ai.public.streaming.enabled", true);
            config.set("ai.adapters.deepseek.api-key", "test-key");
            config.set("ai.adapters.deepseek.base-url", url);
            config.set("ai.request.streaming", true);
            config.set("ai.personal.streaming.enabled", true);
            config.set("ai.request.max-retries", 0);
            config.set("rate-limit.enabled",false);
            config.set("daily-limit.enabled",false);
            config.set("ai.sessions.context.mode", "sliding");
            var plugin = plugin(config, http);
            java.nio.file.Files.createDirectories(data.resolve("gui"));
            for(String file:List.of("config.yml","groups.yml","permissions.yml","gui/java.yml","gui/bedrock.yml"))java.nio.file.Files.copy(Path.of("src/main/resources",file),data.resolve(file),java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            var groups=RuntimeConfiguration.load(data.toFile(),"groups.yml");
            groups.set("groups.deepseek.options.off.model","deepseek-v4-flash");
            groups.set("groups.deepseek.options.high.model","deepseek-v4-pro");
            groups.save(data.resolve("groups.yml").toFile());
            plugin.runtime=RuntimeConfiguration.read(data.toFile(),config,1);
            plugin.sessions = sessions;
            plugin.titles = titles;
            config.set("ai.personal.console.max-context-rounds", 10);
            plugin.schedulerAdapter = new SchedulerAdapter() {
                public void runTask(CommandSender sender, Runnable task) { task.run(); }
                public void runTaskLater(CommandSender sender, Runnable task, long delay) {}
                public void runAsync(Runnable task) { task.run(); }
                public void runGlobalTask(Runnable task) { task.run(); }
            };
            plugin.languageManager = new LanguageManager(plugin) {
                @Override public synchronized void reload() {}
                @Override public String get(String key, String... placeholders) {
                    return "public-ai-context".equals(key) ? placeholders[5] : key;
                }
                @Override String get(CommandSender receiver, String key, String... placeholders) { return get(key, placeholders); }
            };
            plugin.soundManager = new SoundManager(plugin) {
                @Override public void playThinkingStart(Player player) {}
                @Override public void playAnswer(Player player) {}
            };
            plugin.economyManager = new EconomyManager(plugin) {
                @Override public boolean performPreChecks(Player player, String question, String mode) { return true; }
                @Override boolean performPreChecks(Player player,String question,String mode,RuntimeConfiguration generation,RuntimeConfiguration.Plan plan){return true;}
                @Override boolean checkRateLimit(Player player) { return true; }
                @Override public GroupConfig getGroupConfig(Player player) { return new GroupConfig("test", "", 10, 0, 10, 10); }
                @Override public Charge consumePoints(Player player, String mode) { return consumePoints(player, 0); }
                @Override public Charge consumePoints(Player player, int cost) { return new Charge(new DailyUsageRecord(), null, 0); }
                @Override Charge consumePoints(Player player,int cost,GroupConfig config,boolean enabled){return new Charge(null,"",0);}
            };
            var adapter = new DeepSeekAdapter(5);
            var normal = new McAI.PersonalMode("deepseek", adapter, "test-key", url, "deepseek-v4-flash", 128, false, "effort", 0, "high", "none", null, 0, 1, config, null);
            var pro = new McAI.PersonalMode("deepseek", adapter, "test-key", url, "deepseek-v4-pro", 128, false, "effort", 0, "high", "none", null, 0, 1, config, null);
            plugin.personalModes = Map.of("deepseek/off", normal, "deepseek/high", pro);
            plugin.chatManager = new ChatManager(plugin, plugin.economyManager);
            var commands = new CommandHandler(plugin, plugin.chatManager, plugin.economyManager);
            plugin.publicAiManager = new PublicAiManager(plugin);
            try {
                UUID id = UUID.randomUUID();
                var player = proxy(Player.class, Map.of("isOnline", true, "hasPermission", true, "getName", "Player", "getUniqueId", id));
                var console = proxy(ConsoleCommandSender.class, Map.of());
                for (var sender : List.<CommandSender>of(player, console)) {
                    var owner = sender == player ? ConversationOwner.player(id) : ConversationOwner.console();
                    for (String command : List.of("chat deepseek off", "chat deepseek high")) {
                        config.set("ai.sessions.title.mode", command.contains("high") ? "connection" : "same-model");
                        var ref = sessions.deleteAllConversations(owner).join();
                        assertTitle(commands, sender, command, owner, ref.id(), sessions, requests,
                                command.contains("high") ? "deepseek-v4-pro" : "deepseek-v4-flash", sender == player);
                    }
                    config.set("ai.sessions.title.mode", "connection");
                    var ref = plugin.publicAiManager.clearHistory().join();
                    assertTitle(commands, sender, "public chat", ConversationOwner.publicAi(), ref.id(), sessions, requests,
                            "deepseek-v4-pro", true);
                }
                config.set("ai.personal.enabled", false);
                assertTrue(commands.onCommand(player, null, "ai", new String[]{"chat", "deepseek", "off", "Disabled question"}));
                assertTrue(commands.onCommand(console, null, "ai", new String[]{"chat", "deepseek", "high", "Disabled question"}));
                assertTrue(requests.isEmpty(), "Disabled private chats must not send HTTP requests");
                var publicRef = plugin.publicAiManager.clearHistory().join();
                assertTitle(commands, console, "public chat", ConversationOwner.publicAi(), publicRef.id(), sessions, requests,
                        "deepseek-v4-pro", true);
                config.set("ai.personal.enabled", true);
                var ref = plugin.clearConsoleHistory().join();
                commands.onCommand(console, null, "ai", new String[]{"chat", "deepseek", "off", "Fallback question"});
                assertTrue(take(requests).has("title"));
                assertEquals("Fallback question", ConversationTitleServiceTest.finished(sessions, ConversationOwner.console(), ref.id(), "FALLBACK").title());
                var manual = plugin.clearConsoleHistory().join();
                sessions.renameConversation(ConversationOwner.console(), manual.id(), "Manual title").join();
                commands.onCommand(console, null, "ai", new String[]{"chat", "deepseek", "off", "Question"});
                assertFalse(take(requests).has("title"));
                assertEquals("Manual title", sessions.getConversation(ConversationOwner.console(), manual.id()).join().title());
                config.set("ai.sessions.title.mode", "none");
                ref = plugin.publicAiManager.clearHistory().join();
                commands.onCommand(console, null, "ai", new String[]{"public", "chat", "Question"});
                assertFalse(take(requests).has("title"));
                assertEquals("NOT_STARTED", sessions.getConversation(ConversationOwner.publicAi(), ref.id()).join().titleStatus());
                assertEquals(2, sessions.loadMessages(ConversationOwner.publicAi(), ref.id()).join().size());
                assertTrue(requests.isEmpty());
                verifyPublicGenerationSwitch(plugin,config,console,requests,beforeReply);
                verifyPrivateFullSessionBeforeHttp(plugin,config,requests);
                verifyConsoleRoundLimit(plugin, commands, console, requests, beforeReply);
            } finally {
                plugin.publicAiManager.shutdown();
            }
        } finally {
            bukkit.set(null, original);
            server.stop(0);
        }
    }

    private void verifyPublicGenerationSwitch(McAI plugin,YamlConfiguration config,ConsoleCommandSender console,
            LinkedBlockingQueue<JsonObject> requests,java.util.concurrent.atomic.AtomicReference<Runnable> beforeReply) throws Exception {
        var old=plugin.runtime;
        var nextConfig=new YamlConfiguration();nextConfig.loadFromString(config.saveToString());
        nextConfig.set("ai.public.model","next-generation-model");nextConfig.set("ai.sessions.title.mode","none");
        var next=RuntimeConfiguration.read(data.toFile(),nextConfig,old.version+1);
        next.publicSettings=PublicAiManager.Settings.read(newConfigPlugin(nextConfig));
        var commands=new CommandHandler(plugin,plugin.chatManager,plugin.economyManager);
        var ref=plugin.publicAiManager.clearHistory().join();
        beforeReply.set(()->plugin.runtime=next);
        commands.onCommand(console,null,"ai",new String[]{"public","chat","accepted old request"});
        assertEquals("deepseek-v4-pro",take(requests).get("model").getAsString());
        assertEquals(2,plugin.sessions.loadMessages(ConversationOwner.publicAi(),ref.id()).join().size());
        commands.onCommand(console,null,"ai",new String[]{"public","chat","accepted new request"});
        assertEquals("next-generation-model",take(requests).get("model").getAsString());
        assertEquals(4,plugin.sessions.loadMessages(ConversationOwner.publicAi(),ref.id()).join().size());
        var audits=plugin.sessions.audits(ConversationOwner.publicAi(),ref.id()).join();
        assertEquals(List.of(old.version,next.version),audits.stream().map(ConversationRepository.Audit::version).toList());
        plugin.runtime=old;
    }
    private McAI newConfigPlugin(YamlConfiguration config) throws Exception {return plugin(config,null);}

    private void verifyPrivateFullSessionBeforeHttp(McAI plugin,YamlConfiguration config,LinkedBlockingQueue<JsonObject> requests) throws Exception {
        var oldRuntime=plugin.runtime;var oldEconomy=plugin.economyManager;var oldChat=plugin.chatManager;var oldScheduler=plugin.schedulerAdapter;
        var permissions=RuntimeConfiguration.load(data.toFile(),"permissions.yml");
        for(String plan:permissions.getConfigurationSection("plans").getKeys(false)){permissions.set("plans."+plan+".sessions.mode","accumulate");permissions.set("plans."+plan+".sessions.context-rounds",1);}permissions.save(data.resolve("permissions.yml").toFile());
        plugin.runtime=RuntimeConfiguration.read(data.toFile(),config,2);
        var oldModes=plugin.personalModes;var selected=oldModes.get("deepseek/off");
        plugin.personalModes=Map.of("deepseek/off",new McAI.PersonalMode(selected.provider(),selected.adapter(),selected.apiKey(),selected.baseUrl(),selected.model(),selected.maxTokens(),selected.thinking(),selected.strengthType(),selected.thinkingBudget(),selected.strengthValue(),selected.display(),selected.nativeParameters(),1,2,selected.configuration(),selected.connection()));
        var workers=new java.util.ArrayDeque<Runnable>();var online=new java.util.concurrent.atomic.AtomicBoolean(true);
        var id=UUID.randomUUID();
        var player=Player.class.cast(Proxy.newProxyInstance(Player.class.getClassLoader(),new Class<?>[]{Player.class},(self,method,args)->switch(method.getName()){
            case "getUniqueId"->id;case "getName"->"FullSession";case "isOnline"->online.get();case "hasPermission"->true;default->method.getReturnType()==boolean.class?false:null;}));
        plugin.schedulerAdapter=new SchedulerAdapter(){public void runTask(CommandSender sender,Runnable task){task.run();}public void runTaskLater(CommandSender sender,Runnable task,long ticks){}public void runGlobalTask(Runnable task){task.run();}public void runAsync(Runnable task){workers.add(task);}};
        var refunds=new java.util.concurrent.atomic.AtomicInteger();
        plugin.economyManager=new EconomyManager(plugin){
            @Override boolean performPreChecks(Player p,String q,String mode,RuntimeConfiguration generation,RuntimeConfiguration.Plan plan){return true;}
            @Override Charge consumePoints(Player p,int cost,GroupConfig group,boolean enabled){return new Charge(null,"",cost);}
            @Override public int refundPoints(Charge charge,int amount){refunds.addAndGet(amount);return charge.refund(amount);}
        };
        plugin.chatManager=new ChatManager(plugin,plugin.economyManager);
        var owner=ConversationOwner.player(id);long session=plugin.sessions.getActiveConversation(owner).join().id();
        plugin.sessions.appendRound(owner,session,List.of(new ConversationHistory.Message("user","old",1),new ConversationHistory.Message("assistant","answer",2)),"deepseek","model").join();
        for(int attempt=0;attempt<2;attempt++) {
            // Simulate either a pruned switch cache or an empty cache after reconnect.
            if(attempt==0)plugin.conversationMemories.put(id,new ConversationHistory(ConversationHistory.Mode.SLIDING,1));else plugin.conversationMemories.remove(id);
            online.set(true);plugin.chatManager.askPlayer(player,"must not invoke HTTP","deepseek/off");
            assertEquals(1,workers.size());online.set(false);workers.remove().run();
            assertTrue(requests.isEmpty());assertFalse(plugin.activePlayerRequests.containsKey(id));assertEquals(2,plugin.sessions.loadMessages(owner,session).join().size());
        }
        assertEquals(2,refunds.get(),"both rejected rounds release their reserved points");
        plugin.economyManager=oldEconomy;plugin.chatManager=oldChat;plugin.schedulerAdapter=oldScheduler;plugin.runtime=oldRuntime;plugin.personalModes=oldModes;
    }

    private static void verifyConsoleRoundLimit(McAI plugin, CommandHandler commands, ConsoleCommandSender console,
            LinkedBlockingQueue<JsonObject> requests, java.util.concurrent.atomic.AtomicReference<Runnable> beforeReply) {
        var workers = new java.util.ArrayDeque<Runnable>();
        plugin.schedulerAdapter = new SchedulerAdapter() {
            public void runTask(CommandSender sender, Runnable task) { task.run(); }
            public void runTaskLater(CommandSender sender, Runnable task, long delay) {}
            public void runAsync(Runnable task) { workers.add(task); }
            public void runGlobalTask(Runnable task) { task.run(); }
        };
        var owner = ConversationOwner.console();
        plugin.getConfig().set("ai.sessions.context.mode", "accumulate");
        plugin.getConfig().set("ai.personal.console.max-context-rounds", 1);
        var initial = plugin.clearConsoleHistory().join();
        commands.onCommand(console, null, "ai", new String[]{"chat", "deepseek", "off", "First question"});
        commands.onCommand(console, null, "ai", new String[]{"chat", "deepseek", "off", "Concurrent question"});
        assertEquals(1, workers.size());
        workers.remove().run();
        take(requests);
        assertEquals(2, plugin.sessions.loadMessages(owner, initial.id()).join().size());

        commands.onCommand(console, null, "ai", new String[]{"chat", "deepseek", "off", "Over the limit"});
        workers.remove().run();
        assertTrue(requests.isEmpty());

        plugin.clearConsoleHistory().join();
        commands.onCommand(console, null, "ai", new String[]{"chat", "deepseek", "off", "In-flight question"});
        beforeReply.set(() -> plugin.clearConsoleHistory().join());
        workers.remove().run();
        take(requests);
        assertNull(beforeReply.get());
        var cleared = plugin.sessions.getActiveConversation(owner).join();
        assertTrue(plugin.sessions.loadMessages(owner, cleared.id()).join().isEmpty());
        assertEquals("NOT_STARTED", cleared.titleStatus());

        plugin.getConfig().set("ai.personal.console.max-context-rounds", 0);
        commands.onCommand(console, null, "ai", new String[]{"chat", "deepseek", "off", "Zero round limit"});
        workers.remove().run();
        assertTrue(requests.isEmpty());

        plugin.getConfig().set("ai.sessions.context.mode", "sliding");
        plugin.getConfig().set("ai.personal.console.max-context-rounds", 1);
        for (String question : List.of("After clearing", "Sliding beyond the limit")) {
            commands.onCommand(console, null, "ai", new String[]{"chat", "deepseek", "off", question});
            workers.remove().run();
            take(requests);
        }
        assertEquals(4, plugin.sessions.loadMessages(owner, cleared.id()).join().size());
        assertTrue(requests.isEmpty());
    }

    private static void assertTitle(CommandHandler commands, CommandSender sender, String prefix, ConversationOwner owner,
            long id, ConversationRepository sessions, LinkedBlockingQueue<JsonObject> requests, String model, boolean streaming) throws Exception {
        for (int turn = 0; turn < 2; turn++) {
            var args = new ArrayList<>(List.of(prefix.split(" ")));
            args.add("Question " + turn);
            assertTrue(commands.onCommand(sender, null, "ai", args.toArray(String[]::new)));
            var body = take(requests);
            assertEquals(model, body.get("model").getAsString());
            assertEquals(streaming, body.get("stream").getAsBoolean());
            if (turn == 0) assertTrue(body.getAsJsonObject("title").get("enabled").getAsBoolean());
            else assertFalse(body.has("title"));
            assertEquals("Native title", ConversationTitleServiceTest.finished(sessions, owner, id, "READY").title());
            assertEquals((turn + 1) * 2, sessions.loadMessages(owner, id).join().size());
        }
    }

    private static JsonObject take(LinkedBlockingQueue<JsonObject> requests) {
        var body = requests.poll();
        assertNotNull(body, "Command must issue a chat request");
        return body;
    }

    private static McAI plugin(YamlConfiguration config, HttpClient http) throws Exception {
        // Instantiate without the Bukkit plugin loader, as in ConversationHistoryTest.
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        var plugin = (McAI) ((sun.misc.Unsafe) field.get(null)).allocateInstance(McAI.class);
        for (String name : List.of("playerHistoryLocks", "playerHistoryGenerations", "activePlayerRequests",
                "activeStreamOutputs", "conversationMemories", "activeSessionIds", "selectedChatMode")) {
            set(McAI.class, plugin, name, new ConcurrentHashMap<>());
        }
        set(McAI.class, plugin, "candidateConfiguration", new ThreadLocal<>());
        set(McAI.class, plugin, "acceptedConfiguration", config);
        set(McAI.class, plugin, "httpClient", http);
        set(JavaPlugin.class, plugin, "isEnabled", true);
        set(JavaPlugin.class, plugin, "logger", Logger.getAnonymousLogger());
        return plugin;
    }

    private static void set(Class<?> type, Object target, String name, Object value) throws ReflectiveOperationException {
        var field = type.getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static <T> T proxy(Class<T> type, Map<String, Object> results) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            if (results.containsKey(method.getName())) return results.get(method.getName());
            if (method.getReturnType() == boolean.class) return false;
            return null;
        }));
    }
}
