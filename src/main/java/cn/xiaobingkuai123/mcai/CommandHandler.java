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
            sender.sendMessage(plugin.languages().get(sender, "command-block-denied"));
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("admin")) {
            new AdminSessionReview(plugin).command(sender, args); return true;
        }
        if(args.length==2 && args[0].equalsIgnoreCase("plan") && isPublicAdmin(sender)) {
            Player target=Bukkit.getPlayer(args[1]);
            if(target==null){sender.sendMessage(plugin.languages().get(sender,"player-not-found","player",args[1]));return true;}
            plugin.schedulerAdapter.runTask(target,()->{
                var generation=plugin.runtime;var plan=generation.plan(target::hasPermission);
                String result="Plan "+plan.id()+" priority="+plan.priority()+" rules="+plan.values().getValues(true);
                plugin.schedulerAdapter.runTask(sender,()->sender.sendMessage(result));
            });return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("stop")) {
            if (sender instanceof Player player && player.hasPermission("mcai.use") && args.length == 1) {
                plugin.chatManager.stop(player);
            } else {
                sender.sendMessage(plugin.languages().get(sender, "help-stop"));
            }
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("session")) {
            if (sender instanceof Player player && player.hasPermission("mcai.use")) {
                new SessionMenus(plugin, player, ConversationOwner.player(player.getUniqueId())).command(args);
            } else sender.sendMessage(plugin.languages().get(sender, "no-permission"));
            return true;
        }
        if (sender instanceof ConsoleCommandSender) return handleConsoleCommand(sender, args);
        if (!(sender instanceof Player player)) {
            sender.sendMessage(plugin.languages().get(sender, "invalid-command"));
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("public")) {
            handlePublic(player, args);
            return true;
        }
        if (args.length > 0 && args[0].equalsIgnoreCase("help") && player.hasPermission("mcai.admin")) { showHelp(sender); return true; }
        if (args.length == 0 && player.hasPermission("mcai.admin")) { openMainMenu(player); return true; }
        if (!player.hasPermission("mcai.use")) {
            player.sendMessage(plugin.languages().get(player, "no-permission"));
            return true;
        }
        if (args.length == 0) { openMainMenu(player); return true; }
        if (args[0].equalsIgnoreCase("help")) { showHelp(sender); return true; }

        int argIndex=0;
        String sub=args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "chat" -> handleChat(player, args);
            case "buy" -> handleBuy(player, args, argIndex);
            case "give" -> handleGive(player, args, argIndex);
            case "take" -> handleTake(player, args, argIndex);
            case "clear" -> {
                if(economyManager.sessionAllowed(player,"clear"))new SessionMenus(plugin,player,ConversationOwner.player(player.getUniqueId())).confirmClear();
                else player.sendMessage(plugin.languages().get(player,"no-permission"));
            }
            case "reload" -> {
                if (!player.hasPermission("mcai.admin")) { player.sendMessage(plugin.languages().get(player, "no-permission")); return true; }
                reloadAsync(sender);
            }
            default -> player.sendMessage(plugin.languages().get(player, "invalid-command"));
        }
        return true;
    }

    private boolean handleConsoleCommand(CommandSender sender, String[] args) {
        if (args.length > 0 && args[0].equalsIgnoreCase("public")) { handlePublic(sender, args); return true; }
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) { showHelp(sender); return true; }
        String sub = args[0].toLowerCase();
        switch (sub) {
            case "chat" -> {
                if(args.length<4) {sender.sendMessage("/ai chat <group> <option> <message>");return true;}
                String key=args[1]+"/"+args[2];
                if(!plugin.runtime.options.containsKey(key)) {sender.sendMessage("Unknown group/option: "+args[1]+" "+args[2]);return true;}
                chatManager.askConsole(String.join(" ",Arrays.copyOfRange(args,3,args.length)),key);
            }
            case "give" -> {
                if (args.length < 3) { sender.sendMessage(plugin.languages().get(sender, "console-usage-give")); return true; }
                Player target = Bukkit.getPlayer(args[1]);
                if (target == null) { sender.sendMessage(plugin.languages().get(sender, "console-player-not-found", "player", args[1])); return true; }
                int amount; try { amount = Integer.parseInt(args[2]); } catch (NumberFormatException e) { sender.sendMessage(plugin.languages().get(sender, "buy-invalid-number")); return true; }
                economyManager.givePoints(sender, target, amount);
            }
            case "take" -> {
                if (args.length < 3) { sender.sendMessage(plugin.languages().get(sender, "console-usage-take")); return true; }
                Player target = Bukkit.getPlayer(args[1]);
                if (target == null) { sender.sendMessage(plugin.languages().get(sender, "console-player-not-found", "player", args[1])); return true; }
                int amount; try { amount = Integer.parseInt(args[2]); } catch (NumberFormatException e) { sender.sendMessage(plugin.languages().get(sender, "buy-invalid-number")); return true; }
                economyManager.takePoints(sender, target, amount);
            }
            case "clear" -> plugin.clearConsoleHistory().whenComplete((ref, error) -> {
                if (plugin.isEnabled()) plugin.schedulerAdapter.runTask(sender, () -> sender.sendMessage(
                        plugin.languages().get(sender, error == null ? "console-clear" : "api-error")));
            });
            case "reload" -> reloadAsync(sender);
            case "buy" -> sender.sendMessage(plugin.languages().get(sender, "console-buy-disabled"));
            default -> sender.sendMessage(plugin.languages().get(sender, "console-usage"));
        }
        return true;
    }

    private void handlePublic(CommandSender sender, String[] args) {
        plugin.schedulerAdapter.runTask(sender, () -> {
            if (args.length < 2) { sendPublicUsage(sender, plugin.languages().forRecipient(sender)::get); return; }
            if (args[1].equalsIgnoreCase("chat")) {
                if (sender instanceof Player p && (!p.hasPermission("mcai.use") || !p.hasPermission("mcai.public.use"))) {
                    sender.sendMessage(plugin.languages().get(sender, "no-permission")); return;
                }
                if (args.length < 3) { sendPublicUsage(sender, plugin.languages().forRecipient(sender)::get); return; }
                String question = String.join(" ", Arrays.copyOfRange(args, 2, args.length));
                if (sender instanceof Player player) plugin.publicAiManager.submit(player, question);
                else if (sender instanceof ConsoleCommandSender console) plugin.publicAiManager.submit(console, question);
                return;
            }
            if (!(sender instanceof ConsoleCommandSender) && !sender.hasPermission("mcai.admin")) { sender.sendMessage(plugin.languages().get(sender, "no-permission")); return; }
            if (args.length == 2 && args[1].equalsIgnoreCase("clear")) {
                plugin.publicAiManager.clearHistory().whenComplete((ref, error) -> {
                    if (plugin.isEnabled()) plugin.schedulerAdapter.runTask(sender, () -> {
                        if (sender instanceof Player viewer && (!viewer.isOnline() || !viewer.hasPermission("mcai.admin"))) return;
                        sender.sendMessage(plugin.languages().get(sender, error == null ? "public-ai-cleared" : "gui-session-load-failed"));
                    });
                });
            } else if (args.length == 3 && args[1].equalsIgnoreCase("setname")) {
                var language = plugin.languages();
                plugin.publicAiManager.setTrigger(args[2]).thenAccept(result -> {
                    Runnable reply = () -> {
                        if (!plugin.isEnabled() || sender instanceof Player player && !player.isOnline()) return;
                        String key = switch (result.status()) {
                            case SUCCESS -> "public-ai-setname-success";
                            case INVALID -> "public-ai-setname-invalid";
                            case BUSY -> "reload-busy";
                            case SAVE_FAILED, STOPPED -> "public-ai-save-failed";
                        };
                        sender.sendMessage(language.get(sender, key, "name", Objects.toString(result.name(), "")));
                    };
                    if (!plugin.isEnabled()) return;
                    try {
                        if (sender instanceof Player player) plugin.schedulerAdapter.runTask(player, reply, () -> {});
                        else plugin.schedulerAdapter.runGlobalTask(reply);
                    } catch (RuntimeException submissionFailure) {
                        plugin.getLogger().warning("Unable to schedule public trigger result");
                    }
                });
            } else sendPublicUsage(sender, plugin.languages().forRecipient(sender)::get);
        }, null);
    }

    private void handleChat(Player player,String[] args) {
        if(args.length<3) {if(args.length==2) GroupMenus.options(plugin,player,args[1],0);else GroupMenus.groups(plugin,player,0);return;}
        String key=args[1]+"/"+args[2];
        var generation=plugin.runtime;
        if(!generation.accessible(generation.plan(player::hasPermission),generation.options.get(key))) {player.sendMessage(plugin.languages().get(player,"no-permission"));return;}
        if(args.length==3) {GroupMenus.input(plugin,player,key,generation.version);return;}
        chatManager.askPlayer(player,String.join(" ",Arrays.copyOfRange(args,3,args.length)),key);
    }

    private void handleBuy(Player player, String[] args, int idx) {
        idx++;
        if (!economyManager.isPointPurchaseAvailable()) { player.sendMessage(plugin.languages().get(player, "buy-disabled")); return; }
        if (idx >= args.length) { economyManager.startPurchaseInput(player); return; }
        int amount; try { amount = Integer.parseInt(args[idx]); } catch (NumberFormatException e) { player.sendMessage(plugin.languages().get(player, "buy-invalid-number")); return; }
        economyManager.performPurchase(player, amount);
    }

    private void handleGive(Player player, String[] args, int idx) {
        if (!player.hasPermission("mcai.admin")) { player.sendMessage(plugin.languages().get(player, "no-permission")); return; }
        idx++;
        if (idx + 1 >= args.length) { player.sendMessage(plugin.languages().get(player, "console-usage-give")); return; }
        Player target = Bukkit.getPlayer(args[idx]);
        if (target == null) { player.sendMessage(plugin.languages().get(player, "player-not-found", "player", args[idx])); return; }
        int amount; try { amount = Integer.parseInt(args[idx + 1]); } catch (NumberFormatException e) { player.sendMessage(plugin.languages().get(player, "buy-invalid-number")); return; }
        economyManager.givePoints(player, target, amount);
    }

    private void handleTake(Player player, String[] args, int idx) {
        if (!player.hasPermission("mcai.admin")) { player.sendMessage(plugin.languages().get(player, "no-permission")); return; }
        idx++;
        if (idx + 1 >= args.length) { player.sendMessage(plugin.languages().get(player, "console-usage-take")); return; }
        Player target = Bukkit.getPlayer(args[idx]);
        if (target == null) { player.sendMessage(plugin.languages().get(player, "player-not-found", "player", args[idx])); return; }
        int amount; try { amount = Integer.parseInt(args[idx + 1]); } catch (NumberFormatException e) { player.sendMessage(plugin.languages().get(player, "buy-invalid-number")); return; }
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
        var lang = plugin.languages().forRecipient(sender);
        boolean console = sender instanceof ConsoleCommandSender;
        boolean admin = isPublicAdmin(sender);
        sender.sendMessage(lang.get("help-header"));
        sendPublicUsage(sender, lang::get);
        if (sender instanceof Player player && player.hasPermission("mcai.use")) {
            sender.sendMessage(lang.get("help-menu"));
            sender.sendMessage(lang.get("help-stop"));
            sender.sendMessage("/ai chat <group> <option> <message>");
            for (String key : List.of("menu", "list", "new", "open", "rename", "delete", "view", "clear")) {
                sender.sendMessage(lang.get("help-session-" + key));
            }
            sender.sendMessage(lang.get("help-clear"));
            var economy = economyManager.purchaseProvider();
            if (economy != null) {
                String price = economy.format(economyManager.purchasePrice(player));
                sender.sendMessage(lang.get("help-buy", "price", price));
                sender.sendMessage(lang.get("help-points", "free", String.valueOf(economyManager.getRemainingPoints(player)), "price", price));
            } else {
                sender.sendMessage(lang.get("help-points-no-economy", "free", String.valueOf(economyManager.getRemainingPoints(player))));
            }
        } else if (console) {
            sender.sendMessage(lang.get("help-console-chat"));

            sender.sendMessage(lang.get("help-console-clear"));
        } else if (admin) {
            sender.sendMessage(lang.get("help-admin-menu"));
        }
        if (console || (admin && sender.hasPermission("mcai.use"))) {
            sender.sendMessage(lang.get("help-give"));
            sender.sendMessage(lang.get("help-take"));
            sender.sendMessage(lang.get("help-reload"));
        }
        if (sender.hasPermission("mcai.admin")) sender.sendMessage(lang.get("help-session-internal-id"));
        if (AdminSessionReview.authorized(sender)) sender.sendMessage(lang.get("help-admin-session-view"));
        sender.sendMessage(lang.get("help-help"));
    }

    private void openMainMenu(Player player) {
        if (plugin.isFloodgateEnabled() && plugin.isBedrockPlayer(player)) {
            BedrockForms.openMainMenu(plugin, player);
            return;
        }
        plugin.sounds().playMenuOpen(player);
        new JavaMainMenu(plugin, player).open();
    }

    void reloadAsync(CommandSender sender) {
        plugin.schedulerAdapter.runAsync(() -> {
            boolean success=performReload(sender);
            Runnable notify=()->sender.sendMessage(plugin.languages().get(sender,success?"reload-success":"reload-fail"));
            if(sender instanceof Player player)plugin.schedulerAdapter.runTask(player,notify);
            else plugin.schedulerAdapter.runGlobalTask(notify);
        });
    }

    boolean performReload(CommandSender sender) {
        if (!plugin.isReloading.compareAndSet(false, true)) {
            sender.sendMessage(plugin.languages().get(sender, "reload-busy"));
            return false;
        }
        try {
            plugin.refreshConfigurationCache();
            // Pending inputs retain their version so their next reply receives an explicit refresh message.
            return true;
        } catch (Exception e) {
            plugin.getLogger().warning(plugin.languages().get("log-reload-failure", "error", e.getMessage()));
            return false;
        } finally {
            plugin.isReloading.set(false);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command cmd, String alias, String[] args) {
        if (args.length >= 2 && args[0].equalsIgnoreCase("admin")) return new AdminSessionReview(plugin).complete(sender, args);
        boolean privateAccess = sender instanceof Player player && player.hasPermission("mcai.use");
        if (args.length >= 2 && args[0].equalsIgnoreCase("session")) {
            if (!privateAccess) return List.of();
            Player player = (Player) sender;
            return new SessionMenus(plugin, player, ConversationOwner.player(player.getUniqueId())).completeCommand(args);
        }
        List<String> suggestions = new ArrayList<>();
        if (args.length == 1) {
            String prefix = args[0].toLowerCase();
            for (String s : new String[]{"public", "chat", "buy", "give", "take", "clear", "reload", "help", "session", "stop", "admin"}) {
                if (s.equals("admin") && !AdminSessionReview.authorized(sender)) continue;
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
            else if(firstArg.equals("chat")&&(!(sender instanceof Player)||privateAccess)) {
                var generation=plugin.runtime;var plan=generation.plan(sender::hasPermission);
                for(var group:generation.groups.values())if(group.id().startsWith(args[1])&&group.options().values().stream().anyMatch(o->!(sender instanceof Player)||generation.accessible(plan,o)))suggestions.add(group.id());
            }
            else if(firstArg.equals("buy")&&privateAccess) {
                var rules=economyManager.plan((Player)sender).values();
                if(rules.getBoolean("purchase.enabled",true))for(int amount:new java.util.LinkedHashSet<Integer>(List.of(rules.getInt("purchase.min",1),5,10,rules.getInt("purchase.max",20))))
                    if(amount>=rules.getInt("purchase.min",1)&&amount<=rules.getInt("purchase.max",20)&&Integer.toString(amount).startsWith(args[1]))suggestions.add(Integer.toString(amount));
            }
            else if (firstArg.equals("give") || firstArg.equals("take")) { String p = args[1].toLowerCase(); for (Player player : Bukkit.getOnlinePlayers()) if (player.getName().toLowerCase().startsWith(p)) suggestions.add(player.getName()); }
        } else if (args.length == 3) {
            if(args[0].equalsIgnoreCase("chat")&&(!(sender instanceof Player)||privateAccess)) {
                var generation=plugin.runtime;var group=generation.groups.get(args[1]);var plan=generation.plan(sender::hasPermission);
                if(group!=null)for(var option:group.options().values())if(option.id().startsWith(args[2])&&(!(sender instanceof Player)||generation.accessible(plan,option)))suggestions.add(option.id());
            }
            else if (args[0].equalsIgnoreCase("give") || args[0].equalsIgnoreCase("take")) { String p = args[2].toLowerCase(); if ("1".startsWith(p)) suggestions.add("1"); if ("5".startsWith(p)) suggestions.add("5"); if ("10".startsWith(p)) suggestions.add("10"); }
        }
        return suggestions;
    }
}
