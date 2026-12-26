package cn.xiaobingkuai123.mcai;

import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;

import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;

/** Explicit target commands never open a foreign inventory or borrow the sender's chat context. */
final class AdminSessionCommands {
    private final McAI plugin;

    AdminSessionCommands(McAI plugin) { this.plugin = plugin; }

    static boolean handles(CommandSender sender, String[] args) {
        return sender instanceof ConsoleCommandSender || args.length >= 4 && targeted(args[1]);
    }

    private static boolean targeted(String action) {
        return action.equalsIgnoreCase("view") || action.equalsIgnoreCase("open");
    }

    static void help(McAI plugin, CommandSender sender) {
        sender.sendMessage(plugin.languages().get(sender, "help-admin-session-view"));
        sender.sendMessage(plugin.languages().get(sender, "help-admin-session-open"));
    }

    private static ConversationOwner resolve(String name, boolean review) {
        if (review && name.equalsIgnoreCase("@public")) return ConversationOwner.publicAi();
        if (review && name.equalsIgnoreCase("@console")) return ConversationOwner.console();
        if (name.length() == 36) {
            try {
                UUID uuid = UUID.fromString(name);
                if (uuid.toString().equalsIgnoreCase(name)) return ConversationOwner.player(uuid);
            } catch (IllegalArgumentException invalid) { return null; }
        }
        Player player = Bukkit.getPlayerExact(name);
        return player == null ? null : ConversationOwner.player(player.getUniqueId());
    }

    void command(CommandSender sender, String[] args) {
        if (!CommandHandler.isPublicAdmin(sender)) {
            sender.sendMessage(plugin.languages().get(sender, "no-permission")); return;
        }
        boolean ownConsole = sender instanceof ConsoleCommandSender && args.length == 3;
        boolean review = args.length >= 2 && args[1].equalsIgnoreCase("view");
        int number = args.length >= 3 ? SessionNumbers.parse(args[2]) : -1;
        int page = args.length == 5 ? SessionNumbers.parse(args[4]) : 1;
        if (args.length < 3 || number < 1 || !targeted(args[1]) || (!ownConsole && args.length != 4 && !(review && args.length == 5))) {
            help(plugin, sender); return;
        }
        if (page < 1) { sender.sendMessage(plugin.languages().get(sender, "session-command-page-invalid")); return; }
        ConversationOwner owner = ownConsole ? ConversationOwner.console() : resolve(args[3], review);
        if (owner == null) {
            sender.sendMessage(plugin.languages().get(sender, "player-not-found", "player", args[3])); return;
        }
        SessionKey key = new SessionKey(owner, number);
        if (review) review(sender, key, page);
        else switchActive(sender, key);
    }

    private void switchActive(CommandSender sender, SessionKey key) {
        CompletableFuture<ConversationRef> change;
        if (key.owner().type() == ConversationOwner.Type.CONSOLE) {
            if (plugin.chatManager.consoleBusy()) {
                sender.sendMessage(plugin.languages().get(sender, "gui-session-busy")); return;
            }
            change = plugin.sessions.setActiveConversation(key);
        } else {
            UUID target = UUID.fromString(key.owner().key());
            synchronized (plugin.playerHistoryLock(target)) {
                if (plugin.activePlayerRequests.containsKey(target)) {
                    sender.sendMessage(plugin.languages().get(sender, "gui-session-busy")); return;
                }
                plugin.invalidatePlayerRequests(target);
                change = plugin.sessions.setActiveConversation(key);
            }
        }
        change.whenComplete((ref, error) -> {
            if (!plugin.isEnabled()) return;
            plugin.schedulerAdapter.runTask(sender, () -> {
                if (!canReply(sender, error)) return;
                sender.sendMessage(plugin.languages().get(sender, "session-admin-opened", "owner", ref.owner().key(),
                        "number", Integer.toString(ref.sessionNo())));
            });
        });
    }

    private boolean canReply(CommandSender sender, Throwable error) {
        if (!plugin.isEnabled() || sender instanceof Player p && !p.isOnline()) return false;
        if (!CommandHandler.isPublicAdmin(sender)) {
            sender.sendMessage(plugin.languages().get(sender, "no-permission")); return false;
        }
        if (error == null) return true;
        Throwable cause = error instanceof CompletionException ? error.getCause() : error;
        sender.sendMessage(plugin.languages().get(sender, cause instanceof NoSuchElementException
                ? "session-command-not-found" : cause instanceof IllegalArgumentException
                ? "session-command-page-invalid" : "gui-session-load-failed"));
        return false;
    }

    private void review(CommandSender sender, SessionKey key, int page) {
        plugin.sessions.reviewConversation(key, page).whenComplete((review, error) -> {
            if (!plugin.isEnabled()) return;
            plugin.schedulerAdapter.runTask(sender, () -> {
                if (!canReply(sender, error)) return;
                var ref = review.ref();
                String identity = ref.owner().key();
                if (ref.owner().type() == ConversationOwner.Type.PLAYER) {
                    // Only inspect an already-online player; do not trigger an offline profile lookup.
                    Player target = Bukkit.getPlayer(UUID.fromString(identity));
                    if (target != null) identity = target.getName() + " (" + identity + ")";
                }
                LanguageManager.Messages lang = (name, values) -> plugin.languages().get(sender, name, values);
                var zone = SessionDisplay.zone(plugin.getConfig(), ZoneId.systemDefault());
                sender.sendMessage(lang.get("session-review-header", "scope", ref.owner().type().name(), "owner", identity,
                        "number", Integer.toString(ref.sessionNo()), "name", ref.title(),
                        "created", SessionDisplay.timestamp(ref.createdAt(), zone), "updated", SessionDisplay.timestamp(ref.updatedAt(), zone),
                        "page", Integer.toString(review.page()), "pages", Integer.toString(review.pages())));
                sender.sendMessage(lang.get("gui-session-rounds", "value", Integer.toString(ref.roundCount())));
                sender.sendMessage(lang.get("gui-session-provider", "value", java.util.Objects.toString(ref.lastProvider(), "—")));
                sender.sendMessage(lang.get("gui-session-model", "value", java.util.Objects.toString(ref.lastModel(), "—")));
                sender.sendMessage(lang.get("gui-session-title-status", "value", lang.get(SessionDisplay.titleStatusKey(ref.titleStatus()))));
                if (review.messages().isEmpty()) sender.sendMessage(lang.get("gui-session-empty"));
                for (var message : review.messages()) {
                    sender.sendMessage("[" + message.role() + " | " + SessionDisplay.timestamp(message.time(), zone) + "]");
                    for (String part : DisplayText.chunks(DisplayText.normalize(message.content()), 1000)) sender.sendMessage(part);
                }
                if (review.page() < review.pages()) {
                    String address = switch (ref.owner().type()) {
                        case PLAYER -> ref.owner().key();
                        case CONSOLE -> "@console";
                        case PUBLIC_AI -> "@public";
                    };
                    sender.sendMessage("/ai session view " + ref.sessionNo() + " " + address + " " + (review.page() + 1));
                }
            });
        });
    }

    static List<String> complete(String[] args) {
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        if (args.length == 2) return List.of("open", "view").stream().filter(s -> s.startsWith(prefix)).toList();
        if (args.length != 4 || !targeted(args[1]) || SessionNumbers.parse(args[2]) < 1) return List.of();
        var names = new java.util.ArrayList<String>();
        if (args[1].equalsIgnoreCase("view")) names.addAll(List.of("@public", "@console"));
        for (Player player : Bukkit.getOnlinePlayers()) names.add(player.getName());
        return names.stream().filter(name -> name.toLowerCase(Locale.ROOT).startsWith(prefix)).toList();
    }
}
