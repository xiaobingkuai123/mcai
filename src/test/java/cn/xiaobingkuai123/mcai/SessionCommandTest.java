package cn.xiaobingkuai123.mcai;

import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.Inventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import static org.junit.jupiter.api.Assertions.*;

class SessionCommandTest {
    @TempDir Path data;
    private static void set(Class<?> type, Object target, String name, Object value) throws Exception {
        var field = type.getDeclaredField(name); field.setAccessible(true); field.set(target, value);
    }
    private static <T> T proxy(Class<T> type, java.lang.reflect.InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }
    private static Object fallback(Class<?> type) {
        if (type == boolean.class) return false;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        return null;
    }

    @Test void realCommandsPreserveOwnershipPermissionsAndCompletionSemantics() throws Exception {
        var unsafeField = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); unsafeField.setAccessible(true);
        var plugin = (McAI)((sun.misc.Unsafe)unsafeField.get(null)).allocateInstance(McAI.class);
        ConfigurationFixtures.initialize(plugin);
        set(McAI.class, plugin, "candidateConfiguration", new ThreadLocal<>());
        for (String field : List.of("sessionViews", "playerHistoryLocks", "playerHistoryGenerations", "activePlayerRequests", "activeStreamOutputs"))
            set(McAI.class, plugin, field, new ConcurrentHashMap<>());
        set(JavaPlugin.class, plugin, "isEnabled", true);
        set(JavaPlugin.class, plugin, "logger", Logger.getAnonymousLogger());
        set(JavaPlugin.class, plugin, "dataFolder", data.toFile());
        Files.createDirectories(data.resolve("gui"));
        for (String file : List.of("config.yml", "groups.yml", "permissions.yml", "gui/java.yml", "gui/bedrock.yml"))
            Files.copy(Path.of("src/main/resources", file), data.resolve(file));
        var config = YamlConfiguration.loadConfiguration(data.resolve("config.yml").toFile());
        plugin.publishConfiguration(ConfigurationFixtures.prepare(plugin, config));
        var replies = new LinkedBlockingQueue<Runnable>();
        plugin.schedulerAdapter = new SchedulerAdapter() {
            public void runTask(CommandSender sender, Runnable task) { replies.add(task); }
            public void runTaskLater(CommandSender sender, Runnable task, long ticks) {}
            public void runGlobalTask(Runnable task) { replies.add(task); }
            public void runAsync(Runnable task) { task.run(); }
        };
        var denied = new HashSet<String>();
        plugin.economyManager = new EconomyManager(plugin) {
            @Override boolean sessionAllowed(Player player, String operation) { return !denied.contains(operation); }
        };
        var permissions = new HashSet<>(Set.of("mcai.use"));
        var messages = new ArrayList<String>();
        UUID id = UUID.randomUUID();
        Inventory inventory = proxy(Inventory.class, (self, method, args) -> fallback(method.getReturnType()));
        InventoryView view = proxy(InventoryView.class, (self, method, args) -> method.getName().equals("getTopInventory") ? inventory : fallback(method.getReturnType()));
        Player player = proxy(Player.class, (self, method, args) -> switch (method.getName()) {
            case "locale" -> Locale.US; case "getUniqueId" -> id; case "getName" -> "Reviewer"; case "isOnline" -> true;
            case "hasPermission" -> permissions.contains(args[0]); case "getOpenInventory" -> view;
            case "sendMessage" -> { messages.add((String)args[0]); yield null; }
            default -> fallback(method.getReturnType());
        });
        var serverField = Bukkit.class.getDeclaredField("server"); serverField.setAccessible(true);
        Object oldServer = serverField.get(null);
        UUID otherId = UUID.randomUUID();
        Player online = proxy(Player.class, (self, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> otherId;
            case "getName" -> "Steve";
            case "isOnline" -> true;
            default -> fallback(method.getReturnType());
        });
        serverField.set(null, proxy(Server.class, (self, method, args) -> switch (method.getName()) {
            case "getOnlinePlayers" -> List.of(online);
            case "getPlayerExact" -> "Steve".equals(args[0]) ? online : null;
            default -> fallback(method.getReturnType());
        }));
        try (var db = new ConversationRepository(data.resolve("sessions.db").toFile(), 5000, 100, uuid -> CompletableFuture.completedFuture(100))) {
            plugin.sessions = db;
            plugin.chatManager = new ChatManager(plugin, plugin.economyManager);
            var commands = new CommandHandler(plugin, plugin.chatManager, plugin.economyManager);
            var owner = ConversationOwner.player(id);
            var otherOwner = ConversationOwner.player(otherId);
            var other = db.createConversation(otherOwner).join();
            var own = db.createConversation(owner).join();
            var active = db.createConversation(owner).join();
            for (String operation : List.of("open", "view", "rename", "delete")) {
                denied.add(operation); messages.clear();
                var args = new ArrayList<>(List.of("session", operation, "1"));
                if (operation.equals("rename")) args.add("Name");
                commands.onCommand(player, null, "ai", args.toArray(String[]::new));
                assertTrue(messages.contains("no-permission"), operation);
                assertTrue(commands.onTabComplete(player, null, "ai", new String[]{"session", operation, "--id", ""}).isEmpty());
                denied.clear();
            }
            var otherActive = db.createConversation(otherOwner).join();
            for (String action : List.of("view", "open")) {
                messages.clear();
                commands.onCommand(player, null, "ai", new String[]{"session", action, "1", "Steve"});
                assertEquals(List.of("no-permission"), messages);
                assertTrue(commands.onTabComplete(player, null, "ai", new String[]{"session", action, "1", ""}).isEmpty());
            }
            assertEquals(otherActive, db.getActiveConversation(otherOwner).join());
            commands.onTabComplete(player, null, "ai", new String[]{"session", "open", ""});
            db.countConversations(owner).join();
            assertEquals(Set.of("1", "2"), new HashSet<>(commands.onTabComplete(player, null, "ai", new String[]{"session", "open", ""})));
            commands.onCommand(player, null, "ai", new String[]{"session", "open", "1"}); runReply(replies);
            assertEquals(own, db.getActiveConversation(owner).join());
            db.setActiveConversation(active.key()).join();
            commands.onCommand(player, null, "ai", new String[]{"session", "view", "1"}); runReply(replies);
            denied.add("view"); runReply(replies); denied.clear();
            assertEquals(active, db.getActiveConversation(owner).join());
            commands.onCommand(player, null, "ai", new String[]{"session", "rename", "1", "New", "title"}); runReply(replies);
            assertEquals("New title", db.getConversation(own.key()).join().title());
            messages.clear();
            commands.onCommand(player, null, "ai", new String[]{"session", "list"}); runReply(replies);
            assertTrue(messages.stream().anyMatch(message -> message.startsWith("session-command-row number 1 ")));
            permissions.add("mcai.admin");
            assertTrue(commands.onTabComplete(player, null, "ai", new String[]{"session", "view", "1", "St"}).contains("Steve"));
            messages.clear();
            commands.onCommand(player, null, "ai", new String[]{"session", "view", "1", "Steve"}); runReply(replies);
            assertTrue(messages.stream().anyMatch(message -> message.contains(otherOwner.key())));
            assertEquals(otherActive, db.getActiveConversation(otherOwner).join());
            messages.clear();
            commands.onCommand(player, null, "ai", new String[]{"session", "view", "1", otherOwner.key()});
            permissions.remove("mcai.admin"); runReply(replies);
            assertEquals(List.of("no-permission"), messages);
            permissions.add("mcai.admin"); messages.clear();
            plugin.activePlayerRequests.put(otherId, new Object());
            commands.onCommand(player, null, "ai", new String[]{"session", "open", "1", "Steve"});
            assertEquals(List.of("gui-session-busy"), messages);
            plugin.activePlayerRequests.remove(otherId);
            commands.onCommand(player, null, "ai", new String[]{"session", "open", "1", "Steve"}); runReply(replies);
            assertEquals(other, db.getActiveConversation(otherOwner).join());
            assertEquals(active, db.getActiveConversation(owner).join());
            commands.onCommand(player, null, "ai", new String[]{"session", "open", "2", otherOwner.key()}); runReply(replies);
            assertEquals(otherActive, db.getActiveConversation(otherOwner).join());
            messages.clear();
            commands.onCommand(player, null, "ai", new String[]{"session", "open", "3", "Steve"}); runReply(replies);
            assertEquals(List.of("session-command-not-found"), messages);
            assertEquals(otherActive, db.getActiveConversation(otherOwner).join());
            assertEquals(2, db.countConversations(otherOwner).join());
            var consoleMessages = new ArrayList<String>();
            ConsoleCommandSender console = proxy(ConsoleCommandSender.class, (self, method, args) -> {
                if (method.getName().equals("sendMessage")) consoleMessages.add((String)args[0]);
                return fallback(method.getReturnType());
            });
            commands.onCommand(console, null, "ai", new String[]{"session", "view", "1", otherOwner.key()}); runReply(replies);
            assertTrue(consoleMessages.stream().anyMatch(message -> message.contains(otherOwner.key())));
            assertEquals(0, db.countConversations(ConversationOwner.console()).join());
            var publicRef = db.createConversation(ConversationOwner.publicAi()).join();
            commands.onCommand(console, null, "ai", new String[]{"session", "view", "1", "@public"}); runReply(replies);
            assertTrue(consoleMessages.stream().anyMatch(message -> message.contains(publicRef.owner().key())));
            var consoleRef = db.createConversation(ConversationOwner.console()).join();
            db.createConversation(ConversationOwner.console()).join();
            commands.onCommand(console, null, "ai", new String[]{"session", "open", "1"}); runReply(replies);
            assertEquals(consoleRef, db.getActiveConversation(ConversationOwner.console()).join());
            for (String[] bad : List.of(new String[]{"session", "open", "--id", "1"},
                    new String[]{"session", "open", "1", "Ste"}, new String[]{"session", "open", "1", "Steve", "2"},
                    new String[]{"session", "open", "#1"}, new String[]{"session", "view", "1", "Steve", "0"})) {
                messages.clear();
                commands.onCommand(player, null, "ai", bad);
                assertFalse(messages.isEmpty());
                assertTrue(replies.isEmpty());
            }
            assertEquals(otherActive, db.getActiveConversation(otherOwner).join());
            db.deleteConversation(own.key()).join();
            var replacement = db.createConversation(owner).join();
            assertEquals(own.key(), replacement.key());
            var change = SessionMenus.class.getDeclaredMethod("change", SessionTarget.class, boolean.class, boolean.class, boolean.class);
            change.setAccessible(true);
            var menus = new SessionMenus(plugin, player, owner);
            messages.clear();
            change.invoke(menus, own.stamp(), true, false, true); runReply(replies);
            assertEquals(List.of("session-command-not-found"), messages);
            assertEquals(replacement, db.getActiveConversation(owner).join());
            change.invoke(menus, replacement.stamp(), true, false, true); runReply(replies);
            assertThrows(CompletionException.class, () -> db.getConversation(replacement.key()).join());
            assertEquals(active, db.getActiveConversation(owner).join());
        } finally {
            serverField.set(null, oldServer); plugin.runtime.shutdown();
        }
    }

    private static void runReply(LinkedBlockingQueue<Runnable> replies) throws Exception {
        Runnable task = replies.poll(5, TimeUnit.SECONDS); assertNotNull(task, "Expected scheduled completion"); task.run();
    }
}
