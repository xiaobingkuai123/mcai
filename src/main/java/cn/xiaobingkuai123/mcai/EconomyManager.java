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
    // Last resolved limits survive disconnects for this plugin instance.
    private final SessionLimits sessionLimits = new SessionLimits();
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
        synchronized int getRemaining(int maxFreePoints) { resetIfNewDay(); return (int)Math.clamp((long)maxFreePoints + pointsBought - pointsUsed,Integer.MIN_VALUE,Integer.MAX_VALUE); }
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
                plugin.getLogger().warning(plugin.languages().get("log-dayuse-save-failure"));
            }
        } catch (IOException e) {
            plugin.getLogger().warning(plugin.languages().get("log-dayuse-save-failure"));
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
        var option=plugin.runtime.options.get(mode);
        if(option==null)throw new IllegalArgumentException("Unknown group/option: "+mode);
        return option.cost();
    }

    RuntimeConfiguration.Plan plan(Player player) {return plugin.runtime.plan(player::hasPermission);}
    public GroupConfig getGroupConfig(Player player) {
        return sessionLimits.online(player.getUniqueId(), plugin.runtime, player::hasPermission);
    }
    double purchasePrice(Player player) {return plan(player).values().getDouble("purchase.price-per-point",100);}
    int purchaseLimit(Player player) {return plan(player).values().getInt("purchase.daily-limit",20);}
    boolean sessionAllowed(Player player,String operation) {return player.hasPermission("mcai.use")&&plan(player).values().getBoolean("sessions.operations."+operation,true);}

    static final class SessionLimits {
        private final Map<UUID, Integer> lastResolved = new ConcurrentHashMap<>();

        GroupConfig online(UUID id, RuntimeConfiguration config, java.util.function.Predicate<String> hasPermission) {
            GroupConfig group = groupConfig(config.plan(hasPermission));
            lastResolved.put(id, group.maxSessions);
            return group;
        }

        int offline(UUID id, RuntimeConfiguration config) {
            return lastResolved.getOrDefault(id, config.plan(ignored -> false).values().getInt("sessions.max-count", DEFAULT_MAX_SESSIONS));
        }
    }

    static GroupConfig groupConfig(RuntimeConfiguration.Plan plan) {
        var values = plan.values();
        return new GroupConfig(plan.id(), plan.permission(), values.getInt("daily-free-points", 10),
                values.getInt("request.max-question-length", 200), values.getInt("sessions.context-rounds", DEFAULT_HISTORY_ROUNDS),
                values.getInt("sessions.max-count", DEFAULT_MAX_SESSIONS));
    }
    java.util.concurrent.CompletableFuture<Integer> resolveSessionLimit(UUID id) {
        Player player = plugin.getServer().getPlayer(id);
        if (player == null) return java.util.concurrent.CompletableFuture.completedFuture(sessionLimits.offline(id, plugin.runtime));
        var limit = new java.util.concurrent.CompletableFuture<Integer>();
        Runnable resolve = () -> {
            try {
                limit.complete(player.isOnline() ? getGroupConfig(player).maxSessions : sessionLimits.offline(id, plugin.runtime));
            } catch (RuntimeException error) {
                limit.completeExceptionally(error);
            }
        };
        boolean onPlayerThread = plugin.schedulerAdapter instanceof FoliaScheduler
                ? org.bukkit.Bukkit.isOwnedByCurrentRegion(player) : org.bukkit.Bukkit.isPrimaryThread();
        if (onPlayerThread) resolve.run();
        else plugin.schedulerAdapter.runTask(player, resolve, () -> limit.complete(sessionLimits.offline(id, plugin.runtime)));
        return limit;
    }

    public int getConversationRoundLimit(Player player) {
        return getGroupConfig(player).maxHistory;
    }

    public int getConversationRoundCount(Player player) {
        int limit = getConversationRoundLimit(player);
        return plugin.chatManager.conversationMemory(player.getUniqueId(), limit).roundCount();
    }

    public int getRemainingPoints(Player player) {
        GroupConfig config = getGroupConfig(player);
        if (config.maxPoints < 0) return 999;
        DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(player.getUniqueId(), k -> new DailyUsageRecord());
        return record.getRemaining(config.maxPoints);
    }

    public boolean performPreChecks(Player player,String question,String mode) {
        var generation=plugin.runtime;
        return performPreChecks(player,question,mode,generation,generation.plan(player::hasPermission));
    }
    boolean performPreChecks(Player player, String question, String mode,RuntimeConfiguration generation,RuntimeConfiguration.Plan plan) {
        if (plugin.activePlayerRequests.containsKey(player.getUniqueId())) {
            player.sendMessage(plugin.languages().get(player, "stream-busy"));
            return false;
        }

        McAI.PersonalMode selected=(generation.configuration()!=null?generation.requests():plugin.requestModes()).get(mode);
        if(selected==null||!generation.accessible(plan,generation.options.get(mode))) {player.sendMessage(plugin.languages().get(player,"no-permission"));return false;}
        if(selected.apiKey().contains("xxx")) {player.sendMessage(plugin.languages().get(player,"no-api-key","provider",selected.provider()));return false;}

        GroupConfig groupConfig = groupConfig(plan);
        if (groupConfig.maxQuestionLength > 0 && question.length() > groupConfig.maxQuestionLength) {
            player.sendMessage(plugin.languages().get(player, "question-too-long", "limit", String.valueOf(groupConfig.maxQuestionLength)));
            return false;
        }
        // The authoritative round check runs on the full database session before HTTP submission.
        var config=generation.configuration()!=null?generation.configuration():plugin.getConfig();
        if (config.getBoolean("rate-limit.enabled",true)&&!plugin.rateLimiter.acquire(player.getUniqueId(),plan.values().getInt("request.per-minute",3))) {
            player.sendMessage(plugin.languages().get(player, "rate-limited", "limit", String.valueOf(plan.values().getInt("request.per-minute",3))));
            return false;
        }
        if(config.getBoolean("daily-limit.enabled",true)&&groupConfig.maxPoints>=0) {
            var record=dailyUsageRecords.computeIfAbsent(player.getUniqueId(),id->new DailyUsageRecord());
            if(record.getRemaining(groupConfig.maxPoints)<selected.cost()) {
                player.sendMessage(plugin.languages().get(player,"daily-limit-reached"));return false;
            }
        }
        return true;
    }

    boolean checkRateLimit(Player player) {
        if (!plugin.getConfig().getBoolean("rate-limit.enabled",true)) return true;
        return plugin.rateLimiter.acquire(player.getUniqueId(), plan(player).values().getInt("request.per-minute",3));
    }

    public Charge consumePoints(Player player, String mode) {
        return consumePoints(player, getCostForMode(mode));
    }

    public Charge consumePoints(Player player,int cost) {
        return consumePoints(player,cost,getGroupConfig(player),plugin.getConfig().getBoolean("daily-limit.enabled",true));
    }
    Charge consumePoints(Player player, int cost,GroupConfig config,boolean dailyLimitEnabled) {
        if (cost < 0) throw new IllegalStateException("Negative points cost");
        if (!dailyLimitEnabled) return new Charge(null, "", 0);
        if (config.maxPoints < 0) return new Charge(null, "", 0);

        DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(
                player.getUniqueId(), k -> new DailyUsageRecord());
        Charge charge;
        synchronized (record) {
            record.resetIfNewDay();
            long remaining = (long) config.maxPoints + record.pointsBought - record.pointsUsed;
            if (remaining < cost || (long) record.pointsUsed + cost > Integer.MAX_VALUE) {
                player.sendMessage(plugin.languages().get(player, "daily-limit-reached"));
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

    boolean isPointPurchaseAvailable() {
        return purchaseProvider() != null;
    }

    net.milkbowl.vault.economy.Economy purchaseProvider() {
        if (!plugin.isEnabled()
                || !plugin.getServer().getPluginManager().isPluginEnabled("Vault")) return null;
        var registration = plugin.getServer().getServicesManager().getRegistration(net.milkbowl.vault.economy.Economy.class);
        if (registration == null || !registration.getPlugin().isEnabled()) return null;
        var provider = registration.getProvider();
        return provider.isEnabled() ? provider : null;
    }

    record PurchaseQuote(long version,String plan,int amount,double price,int min,int max,int dailyLimit,
                         net.milkbowl.vault.economy.Economy provider) {}
    PurchaseQuote quote(Player player,int amount) {
        var generation=plugin.runtime;var plan=generation.plan(player::hasPermission);var rules=plan.values();
        return new PurchaseQuote(generation.version,plan.id(),amount,rules.getDouble("purchase.price-per-point",100),rules.getInt("purchase.min",1),rules.getInt("purchase.max",20),rules.getInt("purchase.daily-limit",20),purchaseProvider());
    }
    public void performPurchase(Player player, int amount) { performPurchase(player,quote(player,amount)); }
    void performPurchase(Player player, PurchaseQuote quote) {
        plugin.schedulerAdapter.runTask(player, () -> {
            var current=plan(player);
            if(plugin.runtime.version!=quote.version()||!current.id().equals(quote.plan())||purchaseProvider()!=quote.provider()) {
                player.sendMessage(plugin.languages().get(player,"configuration-changed"));return;
            }
            int amount=quote.amount();
            if (!player.isOnline() || !player.hasPermission("mcai.use")) return;
            var economy = quote.provider();
            if (economy == null) {
                player.sendMessage(plugin.languages().get(player, "buy-disabled"));
                return;
            }
            var rules=plan(player).values();
            if(!rules.getBoolean("purchase.enabled",true)||amount<quote.min()||amount>quote.max()) {player.sendMessage(plugin.languages().get(player,"buy-invalid-number"));return;}
            double price = quote.price();
            double totalCost = price * amount;
            if (amount <= 0 || !Double.isFinite(price) || price <= 0 || !Double.isFinite(totalCost)) {
                player.sendMessage(plugin.languages().get(player, "buy-invalid-number"));
                return;
            }

            DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(
                    player.getUniqueId(), k -> new DailyUsageRecord());
            PurchaseReservation reservation = record.reservePurchase(amount, quote.dailyLimit());
            if (reservation.status() != PurchaseStatus.RESERVED) {
                player.sendMessage(reservation.status() == PurchaseStatus.INVALID_AMOUNT
                        ? plugin.languages().get(player, "buy-invalid-number")
                        : plugin.languages().get(player, "buy-max-today", "remain", String.valueOf(reservation.remainingAllowance())));
                plugin.sounds().playBuyFail(player);
                return;
            }

            boolean purchased = false;
            try {
                if (!economy.has(player, totalCost)) {
                    player.sendMessage(plugin.languages().get(player, "buy-not-enough-money",
                            "cost", economy.format(totalCost),
                            "balance", economy.format(economy.getBalance(player))));
                    plugin.sounds().playBuyFail(player);
                    return;
                }
                EconomyResponse response = economy.withdrawPlayer(player, totalCost);
                purchased = response.transactionSuccess();
                if (!purchased) {
                    player.sendMessage(plugin.languages().get(player, "buy-transaction-failed"));
                    plugin.sounds().playBuyFail(player);
                    return;
                }
            } finally {
                record.finishPurchase(amount, purchased);
            }

            saveDailyUsageDataAsync();
            player.sendMessage(plugin.languages().get(player, "buy-success",
                    "amount", String.valueOf(amount),
                    "cost", economy.format(totalCost),
                    "balance", economy.format(economy.getBalance(player))));
            plugin.sounds().playBuySuccess(player);
        });
    }

    public void startPurchaseInput(Player player) {
        if (!player.isOnline() || !player.hasPermission("mcai.use")) return;
        var economy = purchaseProvider();
        if (economy == null) {
            player.sendMessage(plugin.languages().get(player, "buy-disabled"));
            return;
        }
        plugin.inputVersions.put(player.getUniqueId(),plugin.runtime.version);
        plugin.waitingInputType.put(player.getUniqueId(), "buy");
        player.closeInventory();
        DailyUsageRecord record = dailyUsageRecords.computeIfAbsent(player.getUniqueId(), k -> new DailyUsageRecord());
        record.resetIfNewDay();
        String maxStr = purchaseLimit(player) < 0 ? "∞" : String.valueOf(purchaseLimit(player));
        String messageKey = purchaseLimit(player) < 0 ? "buy-input-remain-unlimited" : "buy-input-remain";
        player.sendMessage(plugin.languages().get(player, "buy-input-prompt",
                "price", economy.format(purchasePrice(player))));
        player.sendMessage(plugin.languages().get(player, messageKey,
                "bought", String.valueOf(record.pointsBought), "max", maxStr));
    }

    public void handlePurchaseInput(Player player, String message) {
        plugin.waitingInputType.remove(player.getUniqueId());
        Long version=plugin.inputVersions.remove(player.getUniqueId());
        if(version==null||version!=plugin.runtime.version){player.sendMessage(plugin.languages().get(player,"configuration-changed"));return;}
        int amount;
        try { amount = Integer.parseInt(message.trim()); } catch (NumberFormatException e) {
            player.sendMessage(plugin.languages().get(player, "buy-invalid-number"));
            return;
        }
        PurchaseMenus.confirm(plugin,player,amount);
    }

    public void givePoints(CommandSender sender, Player target, int amount) {
        changePoints(sender, target, amount, true);
    }

    public void takePoints(CommandSender sender, Player target, int amount) {
        changePoints(sender, target, amount, false);
    }

    private void changePoints(CommandSender sender, Player target, int amount, boolean give) {
        if (amount <= 0) {
            sender.sendMessage(plugin.languages().get(sender, "buy-invalid-number"));
            return;
        }
        plugin.schedulerAdapter.runTask(target, () -> {
            final String targetName = target.getName();
            if (!target.isOnline()) {
                plugin.schedulerAdapter.runTask(sender, () ->
                        sender.sendMessage(plugin.languages().get(sender,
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
                            sender.sendMessage(plugin.languages().get(sender, "buy-invalid-number")));
                    return;
                }
                actual = give ? amount : Math.min(amount, Math.max(0, record.pointsBought));
                record.pointsBought += give ? actual : -actual;
            }
            saveDailyUsageDataAsync();
            String prefix = give ? "give" : "take";
            target.sendMessage(plugin.languages().get(target,
                    prefix + "-success-broadcast", "amount", String.valueOf(actual)));
            if (give) plugin.sounds().playBuySuccess(target);
            plugin.schedulerAdapter.runTask(sender, () ->
                    sender.sendMessage(plugin.languages().get(sender, prefix + "-success",
                            "player", targetName, "amount", String.valueOf(actual))));
        });
    }
}
