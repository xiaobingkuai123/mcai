package cn.xiaobingkuai123.mcai;

import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.io.File;
import java.io.IOException;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;

public class EconomyManager {
    private static final int DEFAULT_HISTORY_ROUNDS = 5;
    private static final int DEFAULT_MAX_SESSIONS = 10;
    private final McAI plugin;
    final Map<UUID, DailyUsageRecord> dailyUsageRecords = new ConcurrentHashMap<>();
    private final ExecutorService persistenceExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "mcai-dayuse-save");
        thread.setDaemon(true);
        return thread;
    });
    private volatile File dailyUsageFile;
    private volatile boolean persistenceClosed;

    enum PurchaseStatus { RESERVED, INVALID_AMOUNT, DAILY_LIMIT_REACHED }

    record PurchaseReservation(PurchaseStatus status, long remainingAllowance) {}

    static class DailyUsageRecord {
        String currentDate = "";
        int pointsUsed;
        int pointsBought;
        private int pendingPurchases;

        synchronized PurchaseReservation reservePurchase(int amount, int dailyLimit) {
            resetIfNewDay();
            if (amount <= 0) {
                return new PurchaseReservation(PurchaseStatus.INVALID_AMOUNT, 0);
            }
            long total = (long) pointsBought + pendingPurchases;
            if (total > Integer.MAX_VALUE - amount) {
                return new PurchaseReservation(PurchaseStatus.INVALID_AMOUNT, 0);
            }
            if (dailyLimit >= 0 && total + amount > dailyLimit) {
                return new PurchaseReservation(PurchaseStatus.DAILY_LIMIT_REACHED, Math.max(0L, dailyLimit - total));
            }
            pendingPurchases += amount;
            return new PurchaseReservation(PurchaseStatus.RESERVED, 0);
        }

        synchronized void finishPurchase(int amount, boolean success) {
            resetIfNewDay();
            pendingPurchases -= amount;
            if (success) pointsBought += amount;
        }

        synchronized void resetIfNewDay() {
            String today = LocalDate.now().toString();
            if (!today.equals(currentDate)) {
                currentDate = today;
                pointsUsed = 0;
                pointsBought = 0;
            }
        }
        synchronized int getRemaining(int maxFreePoints) { resetIfNewDay(); return maxFreePoints + pointsBought - pointsUsed; }
        synchronized Map<String, Object> serialize() {
            resetIfNewDay();
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("date", currentDate);
            map.put("pointsUsed", pointsUsed);
            map.put("pointsBought", pointsBought);
            return map;
        }
        static DailyUsageRecord deserialize(Map<String, Object> data) {
            DailyUsageRecord record = new DailyUsageRecord();
            record.currentDate = (String) data.getOrDefault("date", "");
            record.pointsUsed = ((Number) data.getOrDefault("pointsUsed", 0)).intValue();
            record.pointsBought = ((Number) data.getOrDefault("pointsBought", 0)).intValue();
            return record;
        }
    }

    static final class Charge {
        final DailyUsageRecord record;
        final String date;
        int refundable;

        Charge(DailyUsageRecord record, String date, int amount) {
            this.record = record;
            this.date = date;
            this.refundable = amount;
        }

        synchronized int refund(int requested) {
            int amount = Math.min(Math.max(0, requested), refundable);
            refundable -= amount;
            if (record == null || amount == 0) return 0;
            synchronized (record) {
                record.resetIfNewDay();
                if (!date.equals(record.currentDate)) return 0;
                record.pointsUsed = Math.max(0, record.pointsUsed - amount);
            }
            return amount;
        }
    }

    static final class GroupConfig {
        final String name;
        final String permission;
        final int maxPoints;
        final int maxQuestionLength;
        final int maxHistory;
        final int maxSessions;
        GroupConfig(String name, String permission, int maxPoints, int maxQuestionLength,
                    int maxHistory, int maxSessions) {
            this.name = name;
            this.permission = permission;
            this.maxPoints = maxPoints;
            this.maxQuestionLength = maxQuestionLength;
            this.maxHistory = maxHistory;
            this.maxSessions = maxSessions;
        }
    }

    public EconomyManager(McAI plugin) { this.plugin = plugin; }

    void loadDailyUsageData() {
        dailyUsageFile = new File(plugin.getDataFolder(), "dayuse.yml");
        if (!dailyUsageFile.exists()) return;
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(dailyUsageFile);
        for (String key : yaml.getKeys(false)) {
            try {
                UUID uuid = UUID.fromString(key);
                ConfigurationSection section = yaml.getConfigurationSection(key);
                if (section != null) {
                    dailyUsageRecords.put(uuid, DailyUsageRecord.deserialize(section.getValues(false)));
                }
            } catch (Exception ignored) {}
        }
    }

    synchronized void saveDailyUsageData() {
        if (dailyUsageFile == null) dailyUsageFile = new File(plugin.getDataFolder(), "dayuse.yml");
        YamlConfiguration yaml = new YamlConfiguration();
        for (Map.Entry<UUID, DailyUsageRecord> entry : dailyUsageRecords.entrySet()) {
            yaml.createSection(entry.getKey().toString(), entry.getValue().serialize());
        }
        try {
            File parent = dailyUsageFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.isDirectory()) {
                throw new IOException("data directory unavailable");
            }
            File temp = new File(dailyUsageFile.getPath() + ".tmp");
            yaml.save(temp);
            java.nio.file.Files.move(temp.toPath(), dailyUsageFile.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            try {
                java.nio.file.Files.move(new File(dailyUsageFile.getPath() + ".tmp").toPath(), dailyUsageFile.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException moveFailure) {
                plugin.getLogger().warning(plugin.languageManager.get("log-dayuse-save-failure"));
            }
        } catch (IOException e) {
            plugin.getLogger().warning(plugin.languageManager.get("log-dayuse-save-failure"));
        }
    }

    public void saveDailyUsageDataAsync() {
        if (persistenceClosed) return;
        try {
            persistenceExecutor.execute(this::saveDailyUsageData);
        } catch (RejectedExecutionException ignored) {
            // Shutdown races are completed by closeAndSave().
        }
    }

    void closeAndSave() {
        persistenceClosed = true;
        persistenceExecutor.shutdown();
        try {
            if (!persistenceExecutor.awaitTermination(10, TimeUnit.SECONDS)) {
                persistenceExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            persistenceExecutor.shutdownNow();
        }
        saveDailyUsageData();
    }

    public int getCostForMode(String mode) {
        if ("normal".equals(mode)) return plugin.normalCostPoints;
        if ("normal_think".equals(mode)) return plugin.normalThinkCostPoints;
        if ("pro".equals(mode)) return plugin.proCostPoints;
        if ("pro_think".equals(mode)) return plugin.proThinkCostPoints;
        return plugin.normalCostPoints;
    }

    public GroupConfig getGroupConfig(Player player) {
        ConfigurationSection groupsSection = plugin.getConfig().getConfigurationSection("permissions.groups");
        if (groupsSection == null) return defaultGroup();

        ConfigurationSection defaultSection = groupsSection.getConfigurationSection("default");
        GroupConfig fallback = defaultSection == null ? defaultGroup()
                : groupConfig("default", defaultSection);
        for (String groupName : groupsSection.getKeys(false)) {
            if ("default".equalsIgnoreCase(groupName)) continue;
            ConfigurationSection section = groupsSection.getConfigurationSection(groupName);
            if (section == null) continue;
            String permission = section.getString("permission", "mcai.group." + groupName);
            if (!permission.isBlank() && player.hasPermission(permission)) fallback = groupConfig(groupName, section);
        }
        return fallback;
    }

    static GroupConfig groupConfig(String name, ConfigurationSection section) {
        return new GroupConfig(name,
                section.getString("permission", ""),
                section.getInt("max-points", 10),
                section.getInt("max-question-length", 200),
                Math.max(0, section.getInt("max-context-rounds", section.getRoot().getInt("ai.sessions.context.max-rounds", DEFAULT_HISTORY_ROUNDS))),
                Math.max(1, section.getInt("max-sessions", section.getRoot().getInt("permissions.groups.default.max-sessions", DEFAULT_MAX_SESSIONS))));
    }

    private GroupConfig defaultGroup() {
        return new GroupConfig("default", "", 10, 200, Math.max(0, plugin.getConfig().getInt("ai.sessions.context.max-rounds", DEFAULT_HISTORY_ROUNDS)), DEFAULT_MAX_SESSIONS);
    }

    java.util.concurrent.CompletableFuture<Integer> resolveSessionLimit(UUID id) {
        Player player = plugin.getServer().getPlayer(id);
        if (player == null) return java.util.concurrent.CompletableFuture.completedFuture(1);
        var limit = new java.util.concurrent.CompletableFuture<Integer>();
        Runnable resolve = () -> {
            try {
                limit.complete(getGroupConfig(player).maxSessions);
            } catch (RuntimeException error) {
                limit.completeExceptionally(error);
            }
        };
        boolean onPlayerThread = plugin.schedulerAdapter instanceof FoliaScheduler
                ? org.bukkit.Bukkit.isOwnedByCurrentRegion(player) : org.bukkit.Bukkit.isPrimaryThread();
        if (onPlayerThread) resolve.run();
        else plugin.schedulerAdapter.runTask(player, resolve, () -> limit.complete(1));
        return limit;
    }

    public int getConversationRoundLimit(Player player) {
        return getGroupConfig(player).maxHistory;
    }

    public int getConversationRoundCount(Player player) {
        int limit = getConversationRoundLimit(player);
        return plugin.chatManager.conversationMemory(player.getUniqueId(), limit).roundCount();
    }

    public boolean canStartConversationRound(Player player) {
        if (plugin.historyMode != ConversationHistory.Mode.ACCUMULATE) return true;
        int limit = getConversationRoundLimit(player);
        ConversationHistory history = plugin.chatManager.conversationMemory(player.getUniqueId(), limit);
        if (history.canAddRound()) return true;
        player.sendMessage(plugin.languageManager.get("round-limit-reached", "limit", String.valueOf(limit)));
        plugin.openNextRoundPrompt(player);
        return false;
    }

    public int getRemainingPoints(Player player) {
        GroupConfig config = getGroupConfig(player);
        if (config.maxPoints < 0) return 999;
        DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(player.getUniqueId(), k -> new DailyUsageRecord());
        return record.getRemaining(config.maxPoints);
    }

    public boolean performPreChecks(Player player, String question, String mode) {
        if (plugin.activePlayerRequests.containsKey(player.getUniqueId())) {
            player.sendMessage(plugin.languageManager.get("stream-busy"));
            return false;
        }

        McAI.PersonalMode selected = plugin.personalModes.get(mode.startsWith("pro")
                ? (mode.endsWith("_think") ? "advanced-thinking" : "advanced")
                : (mode.endsWith("_think") ? "normal-thinking" : "normal"));
        if (selected == null) {
            player.sendMessage(plugin.languageManager.get("log-provider-section-missing", "provider", "personal mode"));
            return false;
        }
        if (selected.apiKey().isBlank() || selected.apiKey().contains("xxx")) {
            player.sendMessage(plugin.languageManager.get("no-api-key", "provider", selected.provider()));
            return false;
        }

        GroupConfig groupConfig = getGroupConfig(player);
        if (groupConfig.maxQuestionLength > 0 && question.length() > groupConfig.maxQuestionLength) {
            player.sendMessage(plugin.languageManager.get("question-too-long", "limit", String.valueOf(groupConfig.maxQuestionLength)));
            return false;
        }
        if (!canStartConversationRound(player)) return false;
        if (!checkRateLimit(player)) {
            player.sendMessage(plugin.languageManager.get("rate-limited", "limit", String.valueOf(plugin.ratePerMinute)));
            return false;
        }
        if (!checkDailyLimit(player, mode)) return false;
        return true;
    }

    boolean checkRateLimit(Player player) {
        if (!plugin.rateLimitEnabled) return true;
        return plugin.rateLimiter.acquire(player.getUniqueId(), plugin.ratePerMinute);
    }

    private boolean checkDailyLimit(Player player, String mode) {
        if (!plugin.dailyLimitEnabled) return true;
        GroupConfig config = getGroupConfig(player);
        if (config.maxPoints < 0) return true;
        int cost = getCostForMode(mode);
        DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(player.getUniqueId(), k -> new DailyUsageRecord());
        if (record.getRemaining(config.maxPoints) < cost) {
            player.sendMessage(plugin.economyEnabled
                    ? plugin.languageManager.get("daily-limit-reached")
                    : plugin.languageManager.get("daily-limit-no-economy"));
            plugin.soundManager.playPointsExhausted(player);
            return false;
        }
        return true;
    }

    public Charge consumePoints(Player player, String mode) {
        return consumePoints(player, getCostForMode(mode));
    }

    public Charge consumePoints(Player player, int cost) {
        if (cost < 0) throw new IllegalStateException("Negative points cost");
        if (!plugin.dailyLimitEnabled) return new Charge(null, "", 0);
        GroupConfig config = getGroupConfig(player);
        if (config.maxPoints < 0) return new Charge(null, "", 0);

        DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(
                player.getUniqueId(), k -> new DailyUsageRecord());
        Charge charge;
        synchronized (record) {
            record.resetIfNewDay();
            long remaining = (long) config.maxPoints + record.pointsBought - record.pointsUsed;
            if (remaining < cost || (long) record.pointsUsed + cost > Integer.MAX_VALUE) {
                player.sendMessage(plugin.languageManager.get("daily-limit-reached"));
                return null;
            }
            record.pointsUsed += cost;
            charge = new Charge(record, record.currentDate, cost);
        }
        saveDailyUsageDataAsync();
        return charge;
    }

    public int refundPoints(Charge charge, int amount) {
        int refunded = charge.refund(amount);
        if (refunded > 0) saveDailyUsageDataAsync();
        return refunded;
    }

    public void performPurchase(Player player, int amount) {
        plugin.schedulerAdapter.runTask(player, () -> {
            if (!player.isOnline()) return;
            var economy = plugin.getEconomy();
            if (economy == null || !plugin.economyEnabled) {
                player.sendMessage(plugin.languageManager.get("buy-disabled"));
                return;
            }
            double price = plugin.costPerPoint;
            double totalCost = price * amount;
            if (amount <= 0 || !Double.isFinite(price) || price < 0 || !Double.isFinite(totalCost)) {
                player.sendMessage(plugin.languageManager.get("buy-invalid-number"));
                return;
            }

            DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(
                    player.getUniqueId(), k -> new DailyUsageRecord());
            PurchaseReservation reservation = record.reservePurchase(amount, plugin.maxBuyPerDay);
            if (reservation.status() != PurchaseStatus.RESERVED) {
                player.sendMessage(reservation.status() == PurchaseStatus.INVALID_AMOUNT
                        ? plugin.languageManager.get("buy-invalid-number")
                        : plugin.languageManager.get("buy-max-today", "remain", String.valueOf(reservation.remainingAllowance())));
                plugin.soundManager.playBuyFail(player);
                return;
            }

            boolean purchased = false;
            try {
                if (!economy.has(player, totalCost)) {
                    player.sendMessage(plugin.languageManager.get("buy-not-enough-money",
                            "cost", economy.format(totalCost),
                            "balance", economy.format(economy.getBalance(player))));
                    plugin.soundManager.playBuyFail(player);
                    return;
                }
                EconomyResponse response = economy.withdrawPlayer(player, totalCost);
                purchased = response.transactionSuccess();
                if (!purchased) {
                    player.sendMessage(plugin.languageManager.get("buy-transaction-failed"));
                    plugin.soundManager.playBuyFail(player);
                    return;
                }
            } finally {
                record.finishPurchase(amount, purchased);
            }

            saveDailyUsageDataAsync();
            player.sendMessage(plugin.languageManager.get("buy-success",
                    "amount", String.valueOf(amount),
                    "cost", economy.format(totalCost),
                    "balance", economy.format(economy.getBalance(player))));
            plugin.soundManager.playBuySuccess(player);
        });
    }

    public void startPurchaseInput(Player player) {
        plugin.waitingInputType.put(player.getUniqueId(), "buy");
        player.closeInventory();
        DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(player.getUniqueId(), k -> new DailyUsageRecord());
        record.resetIfNewDay();
        String maxStr = plugin.maxBuyPerDay < 0 ? "∞" : String.valueOf(plugin.maxBuyPerDay);
        String messageKey = plugin.maxBuyPerDay < 0 ? "buy-input-remain-unlimited" : "buy-input-remain";
        player.sendMessage(plugin.languageManager.get("buy-input-prompt",
                "price", plugin.getEconomy().format(plugin.costPerPoint)));
        player.sendMessage(plugin.languageManager.get(messageKey,
                "bought", String.valueOf(record.pointsBought), "max", maxStr));
    }

    public void handlePurchaseInput(Player player, String message) {
        plugin.waitingInputType.remove(player.getUniqueId());
        int amount;
        try { amount = Integer.parseInt(message.trim()); } catch (NumberFormatException e) {
            player.sendMessage(plugin.languageManager.get("buy-invalid-number"));
            return;
        }
        performPurchase(player, amount);
    }

    public void givePoints(CommandSender sender, Player target, int amount) {
        changePoints(sender, target, amount, true);
    }

    public void takePoints(CommandSender sender, Player target, int amount) {
        changePoints(sender, target, amount, false);
    }

    private void changePoints(CommandSender sender, Player target, int amount, boolean give) {
        if (amount <= 0) {
            sender.sendMessage(plugin.languageManager.get("buy-invalid-number"));
            return;
        }
        plugin.schedulerAdapter.runTask(target, () -> {
            final String targetName = target.getName();
            if (!target.isOnline()) {
                plugin.schedulerAdapter.runTask(sender, () ->
                        sender.sendMessage(plugin.languageManager.get(
                                "player-not-found", "player", targetName)));
                return;
            }
            DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(
                    target.getUniqueId(), k -> new DailyUsageRecord());
            int actual;
            synchronized (record) {
                record.resetIfNewDay();
                long next = (long) record.pointsBought + record.pendingPurchases + amount;
                if (give && next > Integer.MAX_VALUE) {
                    plugin.schedulerAdapter.runTask(sender, () ->
                            sender.sendMessage(plugin.languageManager.get("buy-invalid-number")));
                    return;
                }
                actual = give ? amount : Math.min(amount, Math.max(0, record.pointsBought));
                record.pointsBought += give ? actual : -actual;
            }
            saveDailyUsageDataAsync();
            String prefix = give ? "give" : "take";
            target.sendMessage(plugin.languageManager.get(
                    prefix + "-success-broadcast", "amount", String.valueOf(actual)));
            if (give) plugin.soundManager.playBuySuccess(target);
            plugin.schedulerAdapter.runTask(sender, () ->
                    sender.sendMessage(plugin.languageManager.get(prefix + "-success",
                            "player", targetName, "amount", String.valueOf(actual))));
        });
    }
}
