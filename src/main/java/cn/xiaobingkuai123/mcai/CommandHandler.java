package cn.xiaobingkuai123.mcai;
import org.bukkit.Bukkit;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import java.util.*;

public class CommandHandler implements CommandExecutor, TabCompleter {
    private final McAI plugin;
    private final ChatManager chatManager;
    private final EconomyManager economyManager;

    public CommandHandler(McAI plugin, ChatManager chatManager, EconomyManager economyManager) {
        this.plugin = plugin;
        this.chatManager = chatManager;
        this.economyManager = economyManager;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (sender instanceof BlockCommandSender) {
            sender.sendMessage(plugin.languageManager.get(sender, "command-block-denied"));
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("stop")) {
            if (sender instanceof Player player && player.hasPermission("mcai.use") && args.length == 1) {
                plugin.chatManager.stop(player);
            } else {
                sender.sendMessage(plugin.languageManager.get(sender, "help-stop"));
            }
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("session")) {
            if (sender instanceof Player player && player.hasPermission("mcai.use")) {
                new SessionMenus(plugin, player, ConversationOwner.player(player.getUniqueId())).command(args);
            } else sender.sendMessage(plugin.languageManager.get(sender, "no-permission"));
            return true;
        }
        if (sender instanceof ConsoleCommandSender) return handleConsoleCommand(sender, args);
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.languageManager.get(sender, "invalid-command"));
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("public")) {
            handlePublic(player, args);
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("help") && player.hasPermission("mcai.admin")) { showHelp(sender); return true; }
        if (args.length == 0 && player.hasPermission("mcai.admin")) { openMainMenu(player); return true; }
        if (!player.hasPermission("mcai.use")) {
            player.sendMessage(plugin.languageManager.get(player, "no-permission"));
            return true;
        }
        if (args.length == 0) { openMainMenu(player); return true; }
        if (args[0].equalsIgnoreCase("help")) { showHelp(sender); return true; }

        boolean isProMode = false;
        int argIndex = 0;
        if (args[argIndex].equalsIgnoreCase("pro")) { isProMode = true; argIndex++; }
        if (argIndex >= args.length) { player.sendMessage(plugin.languageManager.get(player, "invalid-command")); return true; }

        String sub = args[argIndex].toLowerCase();
        switch (sub) {
            case "chat" -> handleChat(player, args, argIndex, isProMode);
            case "buy" -> handleBuy(player, args, argIndex);
            case "give" -> handleGive(player, args, argIndex);
            case "take" -> handleTake(player, args, argIndex);
            case "clear" -> plugin.clearPlayerHistory(player.getUniqueId()).whenComplete((ref, error) -> {
                if (plugin.isEnabled()) plugin.schedulerAdapter.runTask(player, () -> {
                    if (!player.isOnline() || !player.hasPermission("mcai.use")) return;
                    player.sendMessage(plugin.languageManager.get(player, error == null ? "history-cleared" : "gui-session-load-failed"));
                    if (error == null) plugin.soundManager.playHistoryCleared(player);
                });
            });
            case "reload" -> {
                if (!player.hasPermission("mcai.admin")) { player.sendMessage(plugin.languageManager.get(player, "no-permission")); return true; }
                if (performReload(sender)) player.sendMessage(plugin.languageManager.get(player, "reload-success"));
                else player.sendMessage(plugin.languageManager.get(player, "reload-fail"));
            }
            default -> player.sendMessage(plugin.languageManager.get(player, "invalid-command"));
        }
        return true;
    }

    private boolean handleConsoleCommand(CommandSender sender, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("public")) { handlePublic(sender, args); return true; }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) { showHelp(sender); return true; }
        String sub = args[0].toLowerCase();
        switch (sub) {
            case "chat" -> {
                int idx = 1; boolean think = false;
                if (idx < args.length && args[idx].equalsIgnoreCase("think")) { think = true; idx++; }
                if (idx >= args.length) { sender.sendMessage(plugin.languageManager.get(sender, "console-usage-chat")); return true; }
                if (!chatManager.personalEnabled()) {
                    sender.sendMessage(plugin.languageManager.get(sender, "personal-ai-disabled"));
                    return true;
                }
                if (think) sender.sendMessage(plugin.languageManager.get(sender, "console-thinking"));
                chatManager.askConsole(String.join(" ", Arrays.copyOfRange(args, idx, args.length)), false, think);
            }
            case "pro" -> {
                if (args.length < 2 || !args[1].equalsIgnoreCase("chat")) { sender.sendMessage(plugin.languageManager.get(sender, "console-usage-pro")); return true; }
                int idx = 2; boolean think = false;
                if (idx < args.length && args[idx].equalsIgnoreCase("think")) { think = true; idx++; }
                if (idx >= args.length) { sender.sendMessage(plugin.languageManager.get(sender, "console-message-required")); return true; }
                if (!chatManager.personalEnabled()) {
                    sender.sendMessage(plugin.languageManager.get(sender, "personal-ai-disabled"));
                    return true;
                }
                if (think) sender.sendMessage(plugin.languageManager.get(sender, "console-thinking"));
                chatManager.askConsole(String.join(" ", Arrays.copyOfRange(args, idx, args.length)), true, think);
            }
            case "give" -> {
                if (args.length < 3) { sender.sendMessage(plugin.languageManager.get(sender, "console-usage-give")); return true; }
                Player target = Bukkit.getPlayer(args[1]);
                if (target == null) { sender.sendMessage(plugin.languageManager.get(sender, "console-player-not-found", "player", args[1])); return true; }
                int amount; try { amount = Integer.parseInt(args[2]); } catch (NumberFormatException e) { sender.sendMessage(plugin.languageManager.get(sender, "buy-invalid-number")); return true; }
                economyManager.givePoints(sender, target, amount);
            }
            case "take" -> {
                if (args.length < 3) { sender.sendMessage(plugin.languageManager.get(sender, "console-usage-take")); return true; }
                Player target = Bukkit.getPlayer(args[1]);
                if (target == null) { sender.sendMessage(plugin.languageManager.get(sender, "console-player-not-found", "player", args[1])); return true; }
                int amount; try { amount = Integer.parseInt(args[2]); } catch (NumberFormatException e) { sender.sendMessage(plugin.languageManager.get(sender, "buy-invalid-number")); return true; }
                economyManager.takePoints(sender, target, amount);
            }
            case "clear" -> plugin.clearConsoleHistory().whenComplete((ref, error) -> {
                if (plugin.isEnabled()) plugin.schedulerAdapter.runTask(sender, () -> sender.sendMessage(
                        plugin.languageManager.get(sender, error == null ? "console-clear" : "api-error")));
            });
            case "reload" -> { if (performReload(sender)) sender.sendMessage(plugin.languageManager.get(sender, "reload-success")); else sender.sendMessage(plugin.languageManager.get(sender, "reload-fail")); }
            case "buy" -> sender.sendMessage(plugin.languageManager.get(sender, "console-buy-disabled"));
            default -> sender.sendMessage(plugin.languageManager.get(sender, "console-usage"));
        }
        return true;
    }

    private void handlePublic(CommandSender sender, String[] args) {
        plugin.schedulerAdapter.runTask(sender, () -> {
            if (args.length < 2) { sendPublicUsage(sender, plugin.languageManager.forRecipient(sender)::get); return; }
            if (args[1].equalsIgnoreCase("chat")) {
                if (sender instanceof Player p && (!p.hasPermission("mcai.use") || !p.hasPermission("mcai.public.use"))) {
                    sender.sendMessage(plugin.languageManager.get(sender, "no-permission")); return;
                }
                if (args.length < 3) { sendPublicUsage(sender, plugin.languageManager.forRecipient(sender)::get); return; }
                String question = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                if (sender instanceof Player player) plugin.publicAiManager.submit(player, question);
                else if (sender instanceof ConsoleCommandSender console) plugin.publicAiManager.submit(console, question);
                return;
            }
            if (!(sender instanceof ConsoleCommandSender) && !sender.hasPermission("mcai.admin")) { sender.sendMessage(plugin.languageManager.get(sender, "no-permission")); return; }
            if (args.length == 2 && args[1].equalsIgnoreCase("clear")) {
                plugin.publicAiManager.clearHistory().whenComplete((ref, error) -> {
                    if (plugin.isEnabled()) plugin.schedulerAdapter.runTask(sender, () -> {
                        if (sender instanceof Player viewer && (!viewer.isOnline() || !viewer.hasPermission("mcai.admin"))) return;
                        sender.sendMessage(plugin.languageManager.get(sender, error == null ? "public-ai-cleared" : "gui-session-load-failed"));
                    });
                });
            } else if (args.length == 3 && args[1].equalsIgnoreCase("setname")) {
                try {
                    plugin.publicAiManager.setTrigger(args[2]);
                    sender.sendMessage(plugin.languageManager.get(sender, "public-ai-setname-success", "name", plugin.getConfig().getString("ai.public.trigger")));
                } catch (IllegalArgumentException e) { sender.sendMessage(plugin.languageManager.get(sender, "public-ai-setname-invalid")); }
            } else sendPublicUsage(sender, plugin.languageManager.forRecipient(sender)::get);
        }, null);
    }

    private void handleChat(Player player, String[] args, int idx, boolean pro) {
        idx++;
        boolean think = false;
        if (idx < args.length && args[idx].equalsIgnoreCase("think")) { think = true; idx++; }
        String question = idx < args.length ? String.join(" ", Arrays.copyOfRange(args, idx, args.length)) : "";
        String mode = pro ? (think ? "pro_think" : "pro") : (think ? "normal_think" : "normal");
        if (question.isEmpty()) {
            plugin.selectedChatMode.put(player.getUniqueId(), mode);
            plugin.isProMode.put(player.getUniqueId(), pro);
            startChatInput(player);
            return;
        }
        plugin.selectedChatMode.put(player.getUniqueId(), mode);
        chatManager.askPlayer(player, question, mode);
    }

    private void handleBuy(Player player, String[] args, int idx) {
        idx++;
        if (!economyManager.isPointPurchaseAvailable()) { player.sendMessage(plugin.languageManager.get(player, "buy-disabled")); return; }
        if (idx >= args.length) { economyManager.startPurchaseInput(player); return; }
        int amount; try { amount = Integer.parseInt(args[idx]); } catch (NumberFormatException e) { player.sendMessage(plugin.languageManager.get(player, "buy-invalid-number")); return; }
        economyManager.performPurchase(player, amount);
    }

    private void handleGive(Player player, String[] args, int idx) {
        if (!player.hasPermission("mcai.admin")) { player.sendMessage(plugin.languageManager.get(player, "no-permission")); return; }
        idx++;
        if (idx + 1 >= args.length) { player.sendMessage(plugin.languageManager.get(player, "console-usage-give")); return; }
        Player target = Bukkit.getPlayer(args[idx]);
        if (target == null) { player.sendMessage(plugin.languageManager.get(player, "player-not-found", "player", args[idx])); return; }
        int amount; try { amount = Integer.parseInt(args[idx + 1]); } catch (NumberFormatException e) { player.sendMessage(plugin.languageManager.get(player, "buy-invalid-number")); return; }
        economyManager.givePoints(player, target, amount);
    }

    private void handleTake(Player player, String[] args, int idx) {
        if (!player.hasPermission("mcai.admin")) { player.sendMessage(plugin.languageManager.get(player, "no-permission")); return; }
        idx++;
        if (idx + 1 >= args.length) { player.sendMessage(plugin.languageManager.get(player, "console-usage-take")); return; }
        Player target = Bukkit.getPlayer(args[idx]);
        if (target == null) { player.sendMessage(plugin.languageManager.get(player, "player-not-found", "player", args[idx])); return; }
        int amount; try { amount = Integer.parseInt(args[idx + 1]); } catch (NumberFormatException e) { player.sendMessage(plugin.languageManager.get(player, "buy-invalid-number")); return; }
        economyManager.takePoints(player, target, amount);
    }

    static boolean isPublicAdmin(CommandSender sender) {
        return sender instanceof ConsoleCommandSender || sender.hasPermission("mcai.admin");
    }

    static void sendPublicUsage(CommandSender sender, java.util.function.Function<String, String> language) {
        if (sender instanceof ConsoleCommandSender || (sender.hasPermission("mcai.use") && sender.hasPermission("mcai.public.use")))
            sender.sendMessage(language.apply("public-ai-usage"));
        if (isPublicAdmin(sender)) sender.sendMessage(language.apply("public-ai-admin-usage"));
    }

    private void showHelp(CommandSender sender) {
        var lang = plugin.languageManager.forRecipient(sender);
        boolean console = sender instanceof ConsoleCommandSender;
        boolean admin = isPublicAdmin(sender);
        sender.sendMessage(lang.get("help-header"));
        sendPublicUsage(sender, lang::get);
        if (sender instanceof Player player && player.hasPermission("mcai.use")) {
            sender.sendMessage(lang.get("help-menu"));
            sender.sendMessage(lang.get("help-stop"));
            sender.sendMessage(lang.get("help-chat", "normal", String.valueOf(plugin.normalCostPoints)));
            sender.sendMessage(lang.get("help-chat-think", "normalthink", String.valueOf(plugin.normalThinkCostPoints)));
            sender.sendMessage(lang.get("help-pro-chat", "pro", String.valueOf(plugin.proCostPoints)));
            sender.sendMessage(lang.get("help-pro-chat-think", "prothink", String.valueOf(plugin.proThinkCostPoints)));
            for (String key : List.of("menu", "list", "new", "open", "rename", "delete", "view", "clear")) {
                sender.sendMessage(lang.get("help-session-" + key));
            }
            sender.sendMessage(lang.get("help-clear"));
            var economy = economyManager.purchaseProvider();
            if (economy != null) {
                String price = economy.format(plugin.costPerPoint);
                sender.sendMessage(lang.get("help-buy", "price", price));
                sender.sendMessage(lang.get("help-points", "free", String.valueOf(economyManager.getRemainingPoints(player)), "price", price));
            } else {
                sender.sendMessage(lang.get("help-points-no-economy", "free", String.valueOf(economyManager.getRemainingPoints(player))));
            }
        } else if (console) {
            sender.sendMessage(lang.get("help-console-chat"));
            sender.sendMessage(lang.get("help-console-pro"));
            sender.sendMessage(lang.get("help-console-clear"));
        } else if (admin) {
            sender.sendMessage(lang.get("help-admin-menu"));
        }
        if (console || (admin && sender.hasPermission("mcai.use"))) {
            sender.sendMessage(lang.get("help-give"));
            sender.sendMessage(lang.get("help-take"));
            sender.sendMessage(lang.get("help-reload"));
        }
        sender.sendMessage(lang.get("help-help"));
    }

    private void openMainMenu(Player player) {
        if (plugin.isFloodgateEnabled() && plugin.isBedrockPlayer(player)) {
            BedrockForms.openMainMenu(plugin, player);
            return;
        }
        plugin.soundManager.playMenuOpen(player);
        new JavaMainMenu(plugin, player).open();
    }

    private void startChatInput(Player player) {
        plugin.waitingInputType.put(player.getUniqueId(), "chat");
        player.closeInventory();
        int points = economyManager.getRemainingPoints(player);
        player.sendMessage(plugin.languageManager.get(player, "chat-input-prompt"));
        player.sendMessage(plugin.languageManager.get(player, "chat-input-balance", "points", String.valueOf(points)));
    }

    boolean performReload(CommandSender sender) {
        if (!plugin.isReloading.compareAndSet(false, true)) {
            sender.sendMessage(plugin.languageManager.get(sender, "reload-busy"));
            return false;
        }
        try {
            plugin.waitingInputType.clear();
            plugin.selectedChatMode.clear();
            plugin.isProMode.clear();
            plugin.initializeEconomy();
            plugin.refreshConfigurationCache();
            plugin.recreateHttpClient();
            plugin.languageManager.reload();
            plugin.publicAiManager.reloadConfiguration();
            return true;
        } catch (Exception e) {
            plugin.getLogger().warning(plugin.languageManager.get("log-reload-failure", "error", e.getMessage()));
            return false;
        } finally {
            plugin.isReloading.set(false);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        boolean privateAccess = sender instanceof Player player && player.hasPermission("mcai.use");
        if (args.length >= 2 && args[0].equalsIgnoreCase("session")) {
            if (!privateAccess) return List.of();
            Player player = (Player) sender;
            return new SessionMenus(plugin, player, ConversationOwner.player(player.getUniqueId())).completeCommand(args);
        }
        List<String> suggestions = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            for (String s : new String[]{"public", "chat", "pro", "buy", "give", "take", "clear", "reload", "help", "session", "stop"}) {
                if ((s.equals("give") || s.equals("take") || s.equals("reload")) && !isPublicAdmin(sender)) continue;
                if ((s.equals("session") || s.equals("stop")) && !privateAccess) continue;
                if (s.equals("buy") && (!privateAccess || !economyManager.isPointPurchaseAvailable())) continue;
                if (s.startsWith(prefix)) suggestions.add(s);
            }
        } else if (args.length == 2) {
            String firstArg = args[0].toLowerCase();
            if (firstArg.equals("public")) {
                for (String sub : isPublicAdmin(sender) ? List.of("chat", "clear", "setname") : List.of("chat")) {
                    if (sub.startsWith(args[1].toLowerCase())) suggestions.add(sub);
                }
            }
            else if (firstArg.equals("pro")) { if ("chat".startsWith(args[1].toLowerCase())) suggestions.add("chat"); }
            else if (firstArg.equals("chat")) { if ("think".startsWith(args[1].toLowerCase())) suggestions.add("think"); }
            else if (firstArg.equals("buy")) { String p = args[1].toLowerCase(); if ("1".startsWith(p)) suggestions.add("1"); if ("5".startsWith(p)) suggestions.add("5"); if ("10".startsWith(p)) suggestions.add("10"); }
            else if (firstArg.equals("give") || firstArg.equals("take")) { String p = args[1].toLowerCase(); for (Player player : Bukkit.getOnlinePlayers()) if (player.getName().toLowerCase().startsWith(p)) suggestions.add(player.getName()); }
        } else if (args.length == 3) {
            if (args[0].equalsIgnoreCase("pro") && args[1].equalsIgnoreCase("chat")) { if ("think".startsWith(args[2].toLowerCase())) suggestions.add("think"); }
            else if (args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("take")) { String p = args[2].toLowerCase(); if ("1".startsWith(p)) suggestions.add("1"); if ("5".startsWith(p)) suggestions.add("5"); if ("10".startsWith(p)) suggestions.add("10"); }
        }
        return suggestions;
    }
}
