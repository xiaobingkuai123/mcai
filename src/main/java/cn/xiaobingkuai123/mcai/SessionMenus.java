package cn.xiaobingkuai123.mcai;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.*;
import org.geysermc.cumulus.form.SimpleForm;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

final class SessionMenus {
    private static final int[] SLOTS = {10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34,37,38,39,40,41,42,43};
    private final McAI plugin;
    private final Player player;
    private final UUID playerId;
    private final boolean bedrock;
    private final ConversationOwner owner;

    SessionMenus(McAI plugin, Player player, ConversationOwner owner) {
        this.plugin = plugin;
        this.player = player;
        this.playerId = player.getUniqueId();
        this.bedrock = plugin.isBedrockPlayer(player);
        this.owner = owner;
    }

    static class Holder implements InventoryHolder {
        Inventory inventory;
        final Map<Integer, Runnable> actions = new HashMap<>();
        @Override public Inventory getInventory() { return inventory; }
        void click(int slot) { if (actions.containsKey(slot)) actions.get(slot).run(); }
    }

    private record Button(int slot, Material material, String label, List<String> lore, Runnable action) {}
    private Button button(int slot, Material material, String key, Runnable action) {
        return new Button(slot, material, text(key), List.of(), action);
    }
    private String text(String key, String... values) { return plugin.languageManager.get(key, values); }
    private boolean allowed() {
        return plugin.isEnabled() && player.isOnline() && (owner.type() == ConversationOwner.Type.PLAYER
                ? player.hasPermission("mcai.use") && owner.key().equals(playerId.toString()) : player.hasPermission("mcai.admin"));
    }
    private void main() {
        if (bedrock) BedrockForms.openMainMenu(plugin, player);
        else new JavaMainMenu(plugin, player).open();
    }
    private enum View { OTHER, LIST, DETAIL, MESSAGES }

    private void show(String title, int size, String content, List<Button> buttons) {
        show(View.OTHER, title, size, content, buttons);
    }

    private void show(View view, String title, int size, String content, List<Button> buttons) {
        if (!allowed()) return;
        Object token = new Object();
        plugin.sessionViews.put(playerId, token);
        if (bedrock) {
            var form = SimpleForm.builder().title(title).content(content);
            for (Button button : buttons) form.button(button.label());
            form.validResultHandler(result -> plugin.schedulerAdapter.runTask(player, () -> {
                if (!allowed() || plugin.sessionViews.get(playerId) != token) return;
                int index = result.clickedButtonId();
                if (index >= 0 && index < buttons.size()) buttons.get(index).action().run();
            }));
            form.closedOrInvalidResultHandler(() -> plugin.sessionViews.remove(playerId, token));
            plugin.getFloodgateApi().sendForm(playerId, form.build());
            return;
        }
        Holder holder = switch (view) {
            case LIST -> new SessionListHolder();
            case DETAIL -> new SessionDetailHolder();
            case MESSAGES -> new SessionMessagesHolder();
            default -> new Holder();
        };
        holder.inventory = Bukkit.createInventory(holder, size, title);
        for (Button button : buttons) {
            ItemStack item = new ItemStack(button.material());
            var meta = item.getItemMeta();
            meta.setDisplayName(button.label());
            meta.setLore(button.lore());
            item.setItemMeta(meta);
            holder.inventory.setItem(button.slot(), item);
            holder.actions.put(button.slot(), () -> {
                if (allowed() && plugin.sessionViews.get(playerId) == token) button.action().run();
            });
        }
        player.openInventory(holder.inventory);
    }
    private <T> void result(CompletableFuture<T> future, Consumer<T> action) {
        Object token = new Object();
        plugin.sessionViews.put(playerId, token);
        var inventory = bedrock ? null : player.getOpenInventory().getTopInventory();
        future.whenComplete((value, error) -> {
            if (!plugin.isEnabled()) return;
            plugin.schedulerAdapter.runTask(player, () -> {
                if (!allowed() || plugin.sessionViews.get(playerId) != token
                        || (!bedrock && inventory != player.getOpenInventory().getTopInventory())) return;
                if (error == null) action.accept(value);
                else {
                    Throwable cause = error instanceof CompletionException ? error.getCause() : error;
                    if (cause instanceof ConversationRepository.SessionLimitException limit) {
                        player.sendMessage(text("gui-session-limit-reached", "limit", String.valueOf(limit.limit())));
                    } else {
                        player.sendMessage(text("gui-session-load-failed"));
                    }
                    main();
                }
            });
        });
    }

    void server() {
        if (!player.hasPermission("mcai.admin")) return;
        show(text("gui-session-server-management"), 27, "", List.of(
                button(11, Material.BOOK, "gui-session-public-ai", () -> new SessionMenus(plugin, player, ConversationOwner.publicAi()).list(0)),
                button(15, Material.WRITABLE_BOOK, "gui-session-console", () -> new SessionMenus(plugin, player, ConversationOwner.console()).list(0)),
                button(22, Material.ARROW, "gui-session-back", this::main)));
    }

    void list(int page) {
        if (!allowed()) return;
        int size = bedrock ? 10 : SLOTS.length;
        var sessions = plugin.sessions;
        var data = sessions.getActiveConversation(owner).thenCompose(active ->
                sessions.listConversations(owner, page, size).thenCombine(sessions.countConversations(owner),
                        (rows, count) -> new Page(active.id(), rows, count)));
        result(data, view -> {
            if (view.rows().isEmpty() && page > 0) { list(page - 1); return; }
            var buttons = new ArrayList<Button>();
            for (int i = 0; i < view.rows().size(); i++) {
                ConversationRef ref = view.rows().get(i);
                List<String> info = info(ref, ref.id() == view.active());
                buttons.add(new Button(SLOTS[i], Material.BOOK, label(ref) + (bedrock ? "\n" + info.get(2) + "\n" + info.get(3) : ""),
                        info, () -> detail(ref.id(), page)));
            }
            if (page > 0) buttons.add(button(45, Material.ARROW, "gui-session-prev", () -> list(page - 1)));
            buttons.add(button(49, Material.ARROW, "gui-session-back", owner.type() == ConversationOwner.Type.PLAYER ? this::main : this::server));
            buttons.add(button(50, Material.WRITABLE_BOOK, "gui-new-session-btn", this::create));
            if (owner.type() != ConversationOwner.Type.PLAYER) buttons.add(button(48, Material.BARRIER, "gui-session-clear-all", this::confirmClear));
            if ((long) (page + 1) * size < view.count()) buttons.add(button(53, Material.ARROW, "gui-session-next", () -> list(page + 1)));
            String title = text("gui-session-list-title") + " " + (page + 1);
            show(View.LIST, title, 54, view.rows().isEmpty() ? text("gui-session-empty") : "", buttons);
        });
    }
    private record Page(long active, List<ConversationRef> rows, int count) {}
    private String label(ConversationRef ref) {
        return "#" + ref.historyNo() + " | " + ("NOT_STARTED".equals(ref.titleStatus()) ? text("gui-session-new") : ref.title());
    }
    private List<String> info(ConversationRef ref, boolean active) {
        return List.of(text("gui-session-created-at", "value", Instant.ofEpochMilli(ref.createdAt()).toString()),
                text("gui-session-updated-at", "value", Instant.ofEpochMilli(ref.updatedAt()).toString()),
                text("gui-session-provider", "value", Objects.toString(ref.lastProvider(), "—")),
                text("gui-session-rounds", "value", String.valueOf(ref.roundCount())),
                text("gui-session-model", "value", Objects.toString(ref.lastModel(), "—")),
                "GENERATING".equals(ref.titleStatus()) ? text("gui-session-title-pending") : ref.titleStatus(),
                active ? text("gui-session-active") : "");
    }
    private void detail(long id, int page) {
        result(plugin.sessions.getConversation(owner, id), ref -> show(View.DETAIL, text("gui-session-detail-title"), 27,
                label(ref) + "\n" + String.join("\n", info(ref, false)), List.of(
                        new Button(4, Material.BOOK, label(ref), info(ref, false), () -> {}),
                        button(11, Material.GREEN_WOOL, "gui-session-continue", () -> change(id, false, false)),
                        button(13, Material.BOOK, "gui-session-view", () -> messages(id, page, 0)),
                        button(15, Material.BARRIER, "gui-session-delete", () -> confirm("gui-session-delete-confirm", () -> change(id, true, false), () -> detail(id, page))),
                        button(22, Material.ARROW, "gui-session-back", () -> list(page)))));
    }
    private void messages(long id, int listPage, int page) {
        result(plugin.sessions.loadMessages(owner, id), rows -> {
            int size = bedrock ? 6 : SLOTS.length;
            var buttons = new ArrayList<Button>();
            var previews = new ArrayList<String>();
            for (int i = page * size; i < Math.min(rows.size(), (page + 1) * size); i++) {
                var row = rows.get(i);
                boolean user = "user".equals(row.role());
                String role = text(user ? "gui-session-user" : "gui-session-assistant");
                String preview = PublicAiManager.splitCodePoints(row.content().replaceAll("\\s+", " "), 60).stream().findFirst().orElse("");
                previews.add(role + " · " + preview);
                buttons.add(new Button(SLOTS[i - page * size], user ? Material.PAPER : Material.WRITABLE_BOOK, role,
                        List.of(preview), () -> message(id, listPage, page, row.content(), 0)));
            }
            if (page > 0) buttons.add(button(45, Material.ARROW, "gui-session-prev", () -> messages(id, listPage, page - 1)));
            buttons.add(button(49, Material.ARROW, "gui-session-back", () -> detail(id, listPage)));
            if ((page + 1) * size < rows.size()) buttons.add(button(53, Material.ARROW, "gui-session-next", () -> messages(id, listPage, page + 1)));
            show(View.MESSAGES, text("gui-session-view-title") + " " + (page + 1), 54, String.join("\n", previews), buttons);
        });
    }
    private void message(long id, int listPage, int page, String content, int part) {
        var lines = PublicAiManager.splitCodePoints(content, bedrock ? 500 : 48);
        int size = bedrock ? 1 : 8;
        int start = Math.min(lines.size(), part * size);
        var chunk = lines.subList(start, Math.min(lines.size(), start + size));
        var buttons = new ArrayList<Button>();
        if (!bedrock) buttons.add(new Button(13, Material.WRITABLE_BOOK, text("gui-session-view"), chunk, () -> {}));
        if (part > 0) buttons.add(button(18, Material.ARROW, "gui-session-prev", () -> message(id, listPage, page, content, part - 1)));
        buttons.add(button(22, Material.ARROW, "gui-session-back", () -> messages(id, listPage, page)));
        if (start + size < lines.size()) buttons.add(button(26, Material.ARROW, "gui-session-next", () -> message(id, listPage, page, content, part + 1)));
        show(View.MESSAGES, text("gui-session-view-title"), 27, String.join("\n", chunk), buttons);
    }
    void create() { change(null, false, false); }
    void confirmClear() { confirm("gui-session-clear-all-confirm", () -> change(null, false, true), () -> list(0)); }
    private void confirm(String key, Runnable action, Runnable back) {
        show(text(key), 27, text(key), List.of(button(11, Material.GREEN_WOOL, "clear-confirm-yes", action),
                button(15, Material.RED_WOOL, "clear-confirm-no", back)));
    }
    private void change(Long id, boolean delete, boolean clear) {
        if (!allowed()) return;
        var db = plugin.sessions;
        CompletableFuture<?> operation;
        if (owner.type() == ConversationOwner.Type.PUBLIC_AI) {
            var publicAi = plugin.publicAiManager;
            operation = clear ? publicAi.clearHistory() : delete ? publicAi.deleteSession(id)
                    : id == null ? publicAi.newSession() : publicAi.switchSession(id);
        } else if (owner.type() == ConversationOwner.Type.CONSOLE) {
            plugin.chatManager.invalidateConsoleRequest();
            operation = changeInDatabase(db, id, delete, clear);
        } else {
            synchronized (plugin.playerHistoryLock(playerId)) {
                if (!delete && !clear && id != null && plugin.activePlayerRequests.containsKey(playerId)) {
                    player.sendMessage(text("gui-session-busy"));
                    return;
                }
                plugin.invalidatePlayerRequests(playerId);
                var output = plugin.activeStreamOutputs.remove(playerId);
                if (output != null) output.closeNow();
                CompletableFuture<?> change;
                if (id == null && !clear) {
                    int limit = plugin.economyManager.getGroupConfig(player).maxSessions;
                    change = db.createConversation(owner, limit);
                } else {
                    change = changeInDatabase(db, id, delete, clear);
                }
                operation = change.thenCompose(ignored -> db.loadActiveSession(owner));
            }
        }
        result(operation, value -> {
            if (value instanceof ConversationRepository.Session session) {
                synchronized (plugin.playerHistoryLock(playerId)) {
                    if (!plugin.activePlayerRequests.containsKey(playerId)) {
                        plugin.activeSessionIds.put(playerId, session.ref().id());
                        plugin.conversationMemories.put(playerId, ConversationHistory.fromMessages(plugin.historyMode,
                                plugin.economyManager.getConversationRoundLimit(player), session.messages()));
                    }
                }
            }
            if (clear || delete || id == null) player.sendMessage(text(clear ? "history-cleared" : delete ? "gui-session-delete-success" : "gui-session-created"));
            if (!delete && !clear && id != null && owner.type() == ConversationOwner.Type.PLAYER) main();
            else list(0);
        });
    }
    private CompletableFuture<?> changeInDatabase(ConversationRepository db, Long id, boolean delete, boolean clear) {
        return clear ? db.deleteAllConversations(owner) : delete ? db.deleteConversation(owner, id)
                : id == null ? db.createConversation(owner) : db.setActiveConversation(owner, id);
    }
}
