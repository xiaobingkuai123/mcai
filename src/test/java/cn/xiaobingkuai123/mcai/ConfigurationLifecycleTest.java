package cn.xiaobingkuai123.mcai;

import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.logging.Logger;
import static org.junit.jupiter.api.Assertions.*;

class ConfigurationLifecycleTest {
    @TempDir Path directory;
    static class Plugin extends McAI {
        boolean blockSave;
        RuntimeConfiguration candidate;
        @Override RuntimeConfiguration prepareConfigurationCandidate(org.bukkit.configuration.file.FileConfiguration config) {
            candidate = super.prepareConfigurationCandidate(config);
            if (blockSave) try {
                var path = getDataFolder().toPath().resolve("config.yml");
                Files.delete(path); Files.createDirectory(path); Files.writeString(path.resolve("occupied"), "fixture");
            } catch (java.io.IOException error) { throw new RuntimeException(error); }
            return candidate;
        }
        @Override LanguageManager createLanguages() {
            return new LanguageManager(this) {
                @Override public synchronized void reload() {}
                @Override public String get(String key, String... values) { return key + " " + String.join(" ", values); }
                @Override String get(CommandSender sender, String key, String... values) { return get(key, values); }
            };
        }
        @Override SoundManager createSounds() { return new SoundManager(this); }
    }
    private Plugin plugin() throws Exception {
        var field = sun.misc.Unsafe.class.getDeclaredField("theUnsafe"); field.setAccessible(true);
        var plugin = (Plugin) ((sun.misc.Unsafe) field.get(null)).allocateInstance(Plugin.class);
        ConfigurationFixtures.initialize(plugin);
        set(McAI.class, plugin, "candidateConfiguration", new ThreadLocal<>());
        set(JavaPlugin.class, plugin, "dataFolder", directory.toFile());
        set(JavaPlugin.class, plugin, "logger", Logger.getAnonymousLogger());
        set(JavaPlugin.class, plugin, "isEnabled", true);
        for (String file : RuntimeConfiguration.FILES) {
            Files.createDirectories(directory.resolve(file).getParent());
            Files.copy(Path.of("src/main/resources", file), directory.resolve(file), StandardCopyOption.REPLACE_EXISTING);
        }
        plugin.applyConfigurationCandidate(RuntimeConfiguration.load(directory.toFile(), "config.yml"));
        return plugin;
    }
    private static void set(Class<?> type, Object object, String name, Object value) throws Exception {
        var field = type.getDeclaredField(name); field.setAccessible(true); field.set(object, value);
    }
    static class Scheduler implements SchedulerAdapter {
        final Queue<Runnable> workers = new ArrayDeque<>(), replies = new ArrayDeque<>();
        boolean reject;
        public void runTask(CommandSender sender, Runnable task) { replies.add(task); }
        public void runTaskLater(CommandSender sender, Runnable task, long delay) { replies.add(task); }
        public void runGlobalTask(Runnable task) { replies.add(task); }
        public void runAsync(Runnable task) { if (reject) throw new RejectedExecutionException(); workers.add(task); }
        void reply() { while (!replies.isEmpty()) replies.remove().run(); }
    }
    private PublicAiManager manager(Plugin plugin) throws Exception {
        plugin.sessions = new ConversationRepository(new java.io.File(directory.resolve("db").toFile(), "sessions.db"), 5000, 100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1));
        var manager = new PublicAiManager(plugin); plugin.publicAiManager = manager;
        return manager;
    }
    @Test void commandReportsOnlyCommittedNameAndDistinguishesInvalidBusySaveAndSubmissionFailure() throws Exception {
        var plugin = plugin(); var scheduler = new Scheduler(); plugin.schedulerAdapter = scheduler;
        var manager = manager(plugin);
        var messages = new ArrayList<String>();
        var console = (ConsoleCommandSender) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{ConsoleCommandSender.class}, (self, method, args) -> {
            if (method.getName().equals("sendMessage")) { messages.add((String) args[0]); return null; }
            return method.getReturnType() == boolean.class ? true : null;
        });
        var commands = new CommandHandler(plugin, null, null);
        try {
            commands.onCommand(console, null, "ai", new String[]{"public", "setname", "@NewName"}); scheduler.reply();
            assertTrue(messages.isEmpty()); assertEquals(1, scheduler.workers.size());
            scheduler.workers.remove().run(); assertTrue(messages.isEmpty()); scheduler.reply();
            assertEquals(List.of("public-ai-setname-success name NewName"), messages);
            assertEquals("NewName", RuntimeConfiguration.load(directory.toFile(), "config.yml").getString("ai.public.trigger"));
            messages.clear();
            commands.onCommand(console, null, "ai", new String[]{"public", "setname", "bad name"}); scheduler.reply();
            assertTrue(messages.getFirst().startsWith("public-ai-setname-invalid")); assertTrue(scheduler.workers.isEmpty());
            messages.clear(); plugin.isReloading.set(true);
            commands.onCommand(console, null, "ai", new String[]{"public", "setname", "Busy"}); scheduler.reply();
            assertTrue(messages.getFirst().startsWith("reload-busy")); plugin.isReloading.set(false);
            messages.clear(); var accepted = plugin.runtime;
            commands.onCommand(console, null, "ai", new String[]{"public", "setname", "Failed"}); scheduler.reply();
            // Replace the destination by a nonempty directory after validation but before saving.
            Path file = directory.resolve("config.yml"); byte[] config = Files.readAllBytes(file);
            plugin.blockSave = true;
            scheduler.workers.remove().run(); scheduler.reply();
            assertTrue(messages.getFirst().startsWith("public-ai-save-failed")); assertSame(accepted, plugin.runtime);
            assertSame(accepted.javaMenus,plugin.runtime.javaMenus);assertSame(accepted.bedrockMenus,plugin.runtime.bedrockMenus);
            assertFalse(accepted.resourcesClosed()); assertTrue(plugin.candidate.resourcesClosed()); plugin.blockSave = false;
            try (var files = Files.list(directory)) { assertTrue(files.noneMatch(p -> p.getFileName().toString().endsWith(".tmp"))); }
            Files.delete(file.resolve("occupied")); Files.delete(file); Files.write(file, config);
            messages.clear(); scheduler.reject = true;
            commands.onCommand(console, null, "ai", new String[]{"public", "setname", "Rejected"}); scheduler.reply();
            assertTrue(messages.getFirst().startsWith("public-ai-save-failed")); assertFalse(plugin.isReloading.get());
        } finally { manager.shutdown(); plugin.sessions.close(); plugin.runtime.retire(); }
    }
    @Test void retiredGenerationLivesThroughIndependentRequestAndTitleOwnersAndRepeatedReloadsClose() throws Exception {
        var plugin = plugin(); var old = plugin.runtime;
        var request = plugin.acquireConfiguration(); var title = old.retain();
        var oldStyle=old.javaMenus.style("main","chat");
        plugin.refreshConfigurationCache(); assertFalse(old.resourcesClosed()); assertEquals(2, old.owners());
        assertNotSame(old.javaMenus,plugin.runtime.javaMenus);assertNotSame(oldStyle,plugin.runtime.javaMenus.style("main","chat"));
        assertNotSame(old.javaMenus.style("main","chat"),old.javaMenus.style("main","chat"));
        request.close(); request.close(); assertFalse(old.resourcesClosed());
        title.close(); assertTrue(old.resourcesClosed());
        assertTrue(old.http.awaitTermination(java.time.Duration.ofSeconds(5)));
        for (int i = 0; i < 12; i++) {
            var previous = plugin.runtime; plugin.refreshConfigurationCache(); assertTrue(previous.resourcesClosed());
        }
        var retained = McAI.class.getDeclaredField("retiredConfigurations"); retained.setAccessible(true);
        assertTrue(((Set<?>) retained.get(plugin)).isEmpty()); plugin.runtime.retire();
    }
    @Test void oldContextRedactsRotatedKeysAndHeaderValuesAndGenericCredentials() throws Exception {
        var plugin = plugin(); var config = RuntimeConfiguration.load(directory.toFile(), "config.yml");
        config.set("ai.adapters.deepseek.api-key", "old-fixture-credential");
        config.set("ai.adapters.deepseek.headers.X-Custom-Auth", "old-fixture-header");
        plugin.applyConfigurationCandidate(config); var lease = plugin.acquireConfiguration(); var old = lease.configuration();
        config = RuntimeConfiguration.load(directory.toFile(), "config.yml"); config.set("ai.adapters.deepseek.api-key", "new-fixture-credential");
        plugin.applyConfigurationCandidate(config);
        assertEquals("[REDACTED] [REDACTED] Bearer [REDACTED]", old.redact("old-fixture-credential old-fixture-header Bearer arbitrary-token"));
        assertFalse(old.resourcesClosed()); lease.close(); assertTrue(old.resourcesClosed()); plugin.runtime.retire();
    }
    @Test void actualTitleTaskKeepsOldClientUntilLocalHttpCompletesAcrossReload() throws Exception {
        var plugin = plugin();
        var entered = new CountDownLatch(1); var release = new CountDownLatch(1);
        var server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes(); entered.countDown();
                try { if (!release.await(5, TimeUnit.SECONDS)) throw new java.io.IOException("fixture timeout"); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new java.io.IOException(interrupted); }
                byte[] body = "{\"choices\":[{\"message\":{\"content\":\"Completed title\"},\"finish_reason\":\"stop\"}]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length); exchange.getResponseBody().write(body);
            }
        });
        server.start();
        try (var sessions = new ConversationRepository(new java.io.File(directory.resolve("title-db").toFile(), "sessions.db"), 5000, 100, ignoredOwner -> java.util.concurrent.CompletableFuture.completedFuture(1));
             var titles = new ConversationTitleService(sessions, Logger.getAnonymousLogger())) {
            var old = plugin.runtime; var request = plugin.acquireConfiguration();
            var owner = ConversationOwner.console(); var ref = sessions.getActiveConversation(owner).join();
            var claim = titles.claim(owner, ref.id(), "Question", 28).join();
            var settings = new ConversationTitleService.Settings(ConversationTitleService.Mode.SAME_MODEL, 28, 128, null, null, java.util.Map.of());
            var target = new ConversationTitleService.Target("fixture", new cn.xiaobingkuai123.mcai.adapter.OpenAIAdapter(5),
                    "http://127.0.0.1:" + server.getAddress().getPort(), "fixture-key", "fixture-model", null);
            titles.generate(claim, settings, target, "Question", "Answer", false, null, old);
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            plugin.refreshConfigurationCache(); request.close(); assertFalse(old.resourcesClosed());
            release.countDown();
            assertEquals("Completed title", ConversationTitleServiceTest.finished(sessions, owner, ref.id(), "READY").title());
            assertTrue(old.resourcesClosed()); assertTrue(old.http.awaitTermination(java.time.Duration.ofSeconds(5)));
        } finally { release.countDown(); server.stop(0); plugin.runtime.retire(); }
    }

    @Test void offlineInitiatorAndRejectedReplySchedulerDoNotUndoCommittedRename() throws Exception {
        var plugin = plugin(); var scheduler = new Scheduler(); plugin.schedulerAdapter = scheduler;
        var manager = manager(plugin); var online = new java.util.concurrent.atomic.AtomicBoolean(true);
        var messages = new ArrayList<String>();
        var player = (org.bukkit.entity.Player) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{org.bukkit.entity.Player.class}, (self, method, args) -> {
            return switch (method.getName()) {
                case "isOnline" -> online.get();
                case "hasPermission" -> true;
                case "sendMessage" -> { messages.add((String) args[0]); yield null; }
                default -> method.getReturnType() == boolean.class ? false : null;
            };
        });
        var commands = new CommandHandler(plugin, null, null);
        try {
            commands.onCommand(player, null, "ai", new String[]{"public", "setname", "Offline"}); scheduler.reply();
            online.set(false); scheduler.workers.remove().run(); scheduler.reply();
            assertTrue(messages.isEmpty()); assertEquals("Offline", plugin.runtime.publicSettings.trigger());
            online.set(true);
            commands.onCommand(player, null, "ai", new String[]{"public", "setname", "ReplyRejected"}); scheduler.reply();
            plugin.schedulerAdapter = new Scheduler() {
                @Override public void runTask(CommandSender sender, Runnable task) { throw new RejectedExecutionException(); }
            };
            scheduler.workers.remove().run();
            assertEquals("ReplyRejected", plugin.runtime.publicSettings.trigger()); assertFalse(plugin.isReloading.get());
            assertTrue(messages.isEmpty());
        } finally { manager.shutdown(); plugin.sessions.close(); plugin.runtime.retire(); }
    }

    @Test void publicSwitchAndShutdownCancelOriginalUnchargedToken() throws Exception {
        var plugin = plugin(); plugin.schedulerAdapter = new Scheduler(); var manager = manager(plugin);
        var tokenField = PublicAiManager.class.getDeclaredField("activeRequestToken"); tokenField.setAccessible(true);
        var initialized = PublicAiManager.class.getDeclaredField("initialized"); initialized.setAccessible(true); initialized.set(manager, true);
        var loading = PublicAiManager.class.getDeclaredField("loading"); loading.setAccessible(true); loading.set(manager, false);
        try {
            var first = new RequestLifecycle(); tokenField.set(manager, first);
            manager.newSession().join(); assertTrue(first.cancelled()); assertNull(tokenField.get(manager));
            var second = new RequestLifecycle(); tokenField.set(manager, second);
            manager.shutdown(); assertTrue(second.cancelled()); assertNull(tokenField.get(manager));
        } finally { manager.shutdown(); plugin.sessions.close(); plugin.runtime.retire(); }
    }

    @Test void failedPreparationClearsThreadLocalAndKeepsPublishedGeneration() throws Exception {
        var plugin = plugin(); var old = plugin.runtime;
        var config = RuntimeConfiguration.load(directory.toFile(), "config.yml"); config.set("ai.sessions.title.max-output-tokens", 0);
        assertThrows(IllegalArgumentException.class, () -> plugin.prepareConfigurationCandidate(config));
        assertSame(old.configuration(), plugin.getConfig()); assertSame(old, plugin.runtime); assertFalse(old.resourcesClosed());
        old.retire();
    }
}
