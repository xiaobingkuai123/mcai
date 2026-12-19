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

/** Text-only review: no menu actions, active-session lookup, or chat context loading. */
final class AdminSessionReview {
    static final String PERMISSION = "mcai.admin.session.view";
    private final McAI plugin;

    AdminSessionReview(McAI plugin) { this.plugin = plugin; }

    static boolean authorized(CommandSender sender) {
        return sender instanceof ConsoleCommandSender || sender.hasPermission(PERMISSION);
    }

    void command(CommandSender sender, String[] args) {
        if (!authorized(sender)) { sender.sendMessage(plugin.languages().get(sender, "no-permission")); return; }
        long id = args.length >= 5 ? SessionLocator.positive(args[4]) : -1;
        long page = args.length == 6 ? SessionLocator.positive(args[5]) : 1;
        if ((args.length != 5 && args.length != 6) || !args[1].equalsIgnoreCase("session")
                || !args[2].equalsIgnoreCase("view") || !args[3].equals("--id")
                || id < 1 || page < 1 || page > Integer.MAX_VALUE) {
            sender.sendMessage(plugin.languages().get(sender, "help-admin-session-view")); return;
        }
        plugin.sessions.reviewConversation(id, (int) page).whenComplete((review, error) -> {
            if (!plugin.isEnabled()) return;
            plugin.schedulerAdapter.runTask(sender, () -> {
                if (!plugin.isEnabled() || sender instanceof Player p && !p.isOnline()) return;
                if (!authorized(sender)) { sender.sendMessage(plugin.languages().get(sender, "no-permission")); return; }
                if (error != null) {
                    Throwable cause = error instanceof CompletionException ? error.getCause() : error;
                    sender.sendMessage(plugin.languages().get(sender, cause instanceof NoSuchElementException
                            ? "session-command-not-found" : cause instanceof IllegalArgumentException
                            ? "session-command-page-invalid" : "gui-session-load-failed"));
                    return;
                }
                var ref = review.ref();
                String identity = ref.owner().key();
                if (ref.owner().type() == ConversationOwner.Type.PLAYER) {
                    // Only inspect an already-online player; do not trigger an offline profile lookup.
                    Player target = Bukkit.getPlayer(UUID.fromString(identity));
                    if (target != null) identity = target.getName() + " (" + identity + ")";
                }
                LanguageManager.Messages lang = (key, values) -> plugin.languages().get(sender, key, values);
                var zone = SessionDisplay.zone(plugin.getConfig(), ZoneId.systemDefault());
                sender.sendMessage(lang.get("session-review-header", "scope", ref.owner().type().name(), "owner", identity,
                        "number", Integer.toString(ref.historyNo()), "id", Long.toString(ref.id()), "name", ref.title(),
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
                if (review.page() < review.pages()) sender.sendMessage("/ai admin session view --id " + ref.id() + " " + (review.page() + 1));
            });
        });
    }

    List<String> complete(CommandSender sender, String[] args) {
        if (!authorized(sender)) return List.of();
        List<String> choices = switch (args.length) {
            case 2 -> List.of("session");
            case 3 -> args[1].equalsIgnoreCase("session") ? List.of("view") : List.of();
            case 4 -> args[1].equalsIgnoreCase("session") && args[2].equalsIgnoreCase("view") ? List.of("--id") : List.of();
            case 5 -> args[1].equalsIgnoreCase("session") && args[2].equalsIgnoreCase("view") && args[3].equals("--id")
                    ? plugin.sessions.reviewCompletionCandidates().stream().map(ref -> Long.toString(ref.id())).toList() : List.of();
            default -> List.of();
        };
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        return choices.stream().filter(choice -> choice.startsWith(prefix)).toList();
    }
}
