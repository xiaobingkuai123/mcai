package cn.xiaobingkuai123.mcai;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.*;
import org.geysermc.cumulus.form.SimpleForm;

import java.time.ZoneId;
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
    private String text(String key, String... values) { return plugin.languageManager.get(player, key, values); }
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
                    } else if (cause instanceof NoSuchElementException) {
                        player.sendMessage(text("session-command-not-found"));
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
                buttons.add(new Button(SLOTS[i], Material.BOOK, label(ref) + (bedrock ? "\n" + String.join("\n", summary(ref)) : ""),
                        info, () -> detail(ref.id(), page)));
            }
            if (page > 0) buttons.add(button(45, Material.ARROW, "gui-session-prev", () -> list(page - 1)));
            buttons.add(button(49, Material.ARROW, "gui-session-back", owner.type() == ConversationOwner.Type.PLAYER ? this::main : this::server));
            buttons.add(button(50, Material.WRITABLE_BOOK, "gui-new-session-btn", this::create));
            if (owner.type() != ConversationOwner.Type.PLAYER) buttons.add(button(48, Material.BARRIER, "gui-session-clear-all", this::confirmClear));
            if ((long) (page + 1) * size < view.count()) buttons.add(button(53, Material.ARROW, "gui-session-next", () -> list(page + 1)));
            String title = text("gui-session-list-title") + " " + (page + 1);
            show(View.LIST, title, 54, view.rows().isEmpty() ? text("gui-session-empty") : "", buttons);
            plugin.soundManager.play(player, "session-open");
        });
    }
    private record Page(long active, List<ConversationRef> rows, int count) {}
    private String displayName(ConversationRef ref) {
        return "NOT_STARTED".equals(ref.titleStatus()) ? text("gui-session-new") : ref.title();
    }
    private String label(ConversationRef ref) {
        return "#" + ref.historyNo() + " | " + displayName(ref);
    }
    private ZoneId displayZone() {
        return SessionDisplay.zone(plugin.getConfig(), ZoneId.systemDefault());
    }

    private List<String> summary(ConversationRef ref) {
        var lines = new ArrayList<String>();
        var config = plugin.getConfig();
        boolean admin = player.hasPermission("mcai.admin");
        if (SessionDisplay.showProviderAndModel(config, admin)) {
            lines.add(text("gui-session-provider", "value", Objects.toString(ref.lastProvider(), "—")));
            lines.add(text("gui-session-model", "value", Objects.toString(ref.lastModel(), "—")));
        }
        lines.add(text("gui-session-rounds", "value", String.valueOf(ref.roundCount())));
        if (SessionDisplay.showTitleStatus(config, admin)) {
            lines.add(text("gui-session-title-status", "value", text(SessionDisplay.titleStatusKey(ref.titleStatus()))));
        }
        return lines;
    }

    private List<String> info(ConversationRef ref, boolean active) {
        ZoneId zone = displayZone();
        var lines = new ArrayList<String>();
        lines.add(text("gui-session-created-at", "value", SessionDisplay.timestamp(ref.createdAt(), zone)));
        lines.add(text("gui-session-updated-at", "value", SessionDisplay.timestamp(ref.updatedAt(), zone)));
        lines.addAll(summary(ref));
        if (active) lines.add(text("gui-session-active"));
        return lines;
    }

    private void detail(long id, int page) {
        result(plugin.sessions.getConversation(owner, id), ref -> show(View.DETAIL, text("gui-session-detail-title"), 27,
                label(ref) + "\n" + String.join("\n", info(ref, false)), List.of(
                        new Button(4, Material.BOOK, label(ref), info(ref, false), () -> {}),
                        button(11, Material.GREEN_WOOL, "gui-session-continue", () -> change(id, false, false)),
                        button(13, Material.BOOK, "gui-session-view", () -> messages(id, page, 0)),
                        button(14, Material.NAME_TAG, "gui-session-rename", () -> renameInput(id, page)),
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
                        List.of(preview), () -> openMessage(id, listPage, page, role, row.content())));
            }
            if (page > 0) buttons.add(button(45, Material.ARROW, "gui-session-prev", () -> messages(id, listPage, page - 1)));
            buttons.add(button(49, Material.ARROW, "gui-session-back", () -> detail(id, listPage)));
            if ((page + 1) * size < rows.size()) buttons.add(button(53, Material.ARROW, "gui-session-next", () -> messages(id, listPage, page + 1)));
            show(View.MESSAGES, text("gui-session-view-title") + " " + (page + 1), 54, String.join("\n", previews), buttons);
        });
    }
    private void openMessage(long id, int listPage, int page, String role, String content) {
        if (bedrock) {
            var parts = DisplayText.chunks(DisplayText.normalize(content), 500);
            messageForm(id, listPage, page, role, parts.isEmpty() ? List.of("") : parts, 0);
            return;
        }
        var pages = DisplayText.bookPages(content);
        if (pages.size() <= 100) openBook(role, pages);
        else bookVolumes(id, listPage, page, role, pages, 0);
    }

    private void messageForm(long id, int listPage, int page, String role, List<String> parts, int part) {
        var buttons = new ArrayList<Button>();
        if (part > 0) buttons.add(button(18, Material.ARROW, "gui-session-prev",
                () -> messageForm(id, listPage, page, role, parts, part - 1)));
        buttons.add(button(22, Material.ARROW, "gui-session-back", () -> messages(id, listPage, page)));
        if (part + 1 < parts.size()) buttons.add(button(26, Material.ARROW, "gui-session-next",
                () -> messageForm(id, listPage, page, role, parts, part + 1)));
        show(View.MESSAGES, role, 27, parts.get(part), buttons);
    }

    private void bookVolumes(long id, int listPage, int page, String role, List<String> pages, int volume) {
        var buttons = new ArrayList<Button>();
        int first = volume * 100;
        buttons.add(new Button(13, Material.WRITTEN_BOOK, role + " " + (volume + 1), List.of(),
                () -> openBook(role, pages.subList(first, Math.min(first + 100, pages.size())))));
        if (volume > 0) buttons.add(button(18, Material.ARROW, "gui-session-prev",
                () -> bookVolumes(id, listPage, page, role, pages, volume - 1)));
        buttons.add(button(22, Material.ARROW, "gui-session-back", () -> messages(id, listPage, page)));
        if (first + 100 < pages.size()) buttons.add(button(26, Material.ARROW, "gui-session-next",
                () -> bookVolumes(id, listPage, page, role, pages, volume + 1)));
        show(View.MESSAGES, role, 27, "", buttons);
    }

    private void openBook(String role, List<String> pages) {
        plugin.schedulerAdapter.runTask(player, () -> {
            if (!allowed() || bedrock) return;
            var book = new ItemStack(Material.WRITTEN_BOOK);
            var meta = (org.bukkit.inventory.meta.BookMeta) book.getItemMeta();
            meta.title(net.kyori.adventure.text.Component.text("McAI"));
            meta.author(net.kyori.adventure.text.Component.text(role));
            meta.pages(pages.stream().<net.kyori.adventure.text.Component>map(net.kyori.adventure.text.Component::text).toList());
            book.setItemMeta(meta);
            player.openBook(book);
        }, null);
    }

    void create() { change(null, false, false); }

    private static final int COMMAND_PAGE_SIZE = 8;
    private static final List<String> COMMANDS = List.of("list", "new", "open", "rename", "delete", "view", "clear");

    void command(String[] args) {
        if (!allowed() || owner.type() != ConversationOwner.Type.PLAYER) return;
        if (args.length == 1) {
            player.sendMessage(text("session-command-help"));
            list(0);
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        if (action.equals("new") || action.equals("clear")) {
            if (args.length != 2) player.sendMessage(text("session-command-invalid"));
            else if (action.equals("new")) change(null, false, false, true);
            else confirmClear();
            return;
        }
        if (action.equals("list")) {
            long page = args.length == 2 ? 1 : positive(args[2]);
            if (args.length > 3 || page < 1 || page > Integer.MAX_VALUE / COMMAND_PAGE_SIZE) {
                player.sendMessage(text("session-command-page-invalid"));
            } else commandList((int) page);
            return;
        }
        if (!COMMANDS.contains(action) || args.length < 3 || (!action.equals("rename") && args.length != 3)) {
            player.sendMessage(text("session-command-invalid"));
            return;
        }
        long id = positive(args[2]);
        if (id < 1) {
            player.sendMessage(text("session-command-id-invalid"));
            return;
        }
        if (action.equals("rename")) {
            String name = String.join(" ", java.util.Arrays.copyOfRange(args, 3, args.length)).strip();
            rename(id, name, null);
        } else {
            result(plugin.sessions.getConversation(owner, id), ref -> {
                switch (action) {
                    case "open" -> change(id, false, false, true);
                    case "delete" -> confirm("gui-session-delete-confirm", () -> change(id, true, false, true), () -> list(0));
                    case "view" -> messages(id, 0, 0);
                    default -> throw new IllegalStateException("Unknown session action");
                }
            });
        }
    }

    private void renameInput(long id, int page) {
        if (!allowed()) return;
        if (bedrock) {
            Object token = new Object();
            plugin.sessionViews.put(playerId, token);
            var form = org.geysermc.cumulus.form.CustomForm.builder()
                    .title(text("gui-session-rename")).input(text("gui-session-rename-input"))
                    .validResultHandler(response -> plugin.schedulerAdapter.runTask(player, () -> {
                        if (!allowed() || !plugin.sessionViews.remove(playerId, token)) return;
                        rename(id, response.asInput(0), () -> detail(id, page));
                    })).closedOrInvalidResultHandler(() -> plugin.sessionViews.remove(playerId, token));
            plugin.getFloodgateApi().sendForm(playerId, form.build());
        } else {
            player.closeInventory();
            plugin.sessionRenameInputs.put(playerId, name -> rename(id, name, () -> detail(id, page)));
            plugin.waitingInputType.put(playerId, "session-rename");
            player.sendMessage(text("gui-session-rename-input"));
        }
    }

    private void rename(long id, String name, Runnable after) {
        if (!allowed()) return;
        String normalized = name == null ? null : name.strip();
        if (!ConversationRepository.validSessionName(normalized)) {
            player.sendMessage(text("session-command-name-invalid", "limit", Integer.toString(ConversationRepository.MAX_SESSION_NAME)));
            if (after != null) after.run();
            return;
        }
        result(plugin.sessions.renameConversation(owner, id, normalized), ref -> {
            plugin.soundManager.play(player, "session-rename");
            player.sendMessage(text("session-command-renamed", "name", ref.title()));
            if (after != null) after.run();
        });
    }

    private void commandList(int page) {
        var db = plugin.sessions;
        result(db.listConversations(owner, page - 1, COMMAND_PAGE_SIZE).thenCombine(db.countConversations(owner),
                (rows, count) -> new Page(-1, rows, count)), data -> {
            int pages = pageCount(data.count());
            if (page > pages) {
                player.sendMessage(text("session-command-page-invalid"));
                return;
            }
            plugin.soundManager.play(player, "session-open");
            player.sendMessage(text("session-command-page", "page", Integer.toString(page), "pages", Integer.toString(pages)));
            if (data.rows().isEmpty()) player.sendMessage(text("gui-session-empty"));
            ZoneId zone = displayZone();
            for (ConversationRef ref : data.rows()) player.sendMessage(text("session-command-row", "id", Long.toString(ref.id()),
                    "name", displayName(ref), "updated", SessionDisplay.timestamp(ref.updatedAt(), zone)));
        });
    }

    List<String> completeCommand(String[] args) {
        if (!allowed() || owner.type() != ConversationOwner.Type.PLAYER) return List.of();
        if (args.length == 2) return matching(COMMANDS, args[1]);
        if (args.length != 3) return List.of();
        String action = args[1].toLowerCase(Locale.ROOT);
        try {
            if (action.equals("list")) {
                int pages = pageCount(plugin.sessions.countConversations(owner).get(100, java.util.concurrent.TimeUnit.MILLISECONDS));
                return matching(java.util.stream.IntStream.rangeClosed(1, pages).mapToObj(Integer::toString).toList(), args[2]);
            }
            if (List.of("open", "rename", "delete", "view").contains(action)) {
                var rows = plugin.sessions.listConversations(owner, 0, Integer.MAX_VALUE).get(100, java.util.concurrent.TimeUnit.MILLISECONDS);
                return matching(rows.stream().map(ref -> Long.toString(ref.id())).toList(), args[2]);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException unavailable) {
            return List.of();
        }
        return List.of();
    }

    private static int pageCount(int count) { return Math.max(1, Math.ceilDiv(count, COMMAND_PAGE_SIZE)); }

    private static List<String> matching(List<String> choices, String prefix) {
        String normalized = prefix.toLowerCase(Locale.ROOT);
        return choices.stream().filter(choice -> choice.startsWith(normalized)).toList();
    }

    private static long positive(String value) {
        try { return Long.parseLong(value); }
        catch (NumberFormatException invalid) { return -1; }
    }
    void confirmClear() { confirm("gui-session-clear-all-confirm", () -> change(null, false, true), () -> list(0)); }
    private void confirm(String key, Runnable action, Runnable back) {
        show(text(key), 27, text(key), List.of(button(11, Material.GREEN_WOOL, "clear-confirm-yes", action),
                button(15, Material.RED_WOOL, "clear-confirm-no", back)));
    }
    private void change(Long id, boolean delete, boolean clear) {
        change(id, delete, clear, false);
    }

    private void change(Long id, boolean delete, boolean clear, boolean fromCommand) {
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
                operation = changeInDatabase(db, id, delete, clear).thenCompose(ignored -> db.loadActiveSession(owner));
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
            if (!clear) {
                plugin.soundManager.play(player, delete ? "session-delete" : id == null ? "session-create" : "session-switch");
            }
            if (id != null && !delete) player.sendMessage(text("session-command-opened"));
            if (fromCommand) {
                if (delete) player.closeInventory();
                return;
            }
            if (!delete && !clear && id != null && owner.type() == ConversationOwner.Type.PLAYER) main();
            else list(0);
        });
    }
    private CompletableFuture<?> changeInDatabase(ConversationRepository db, Long id, boolean delete, boolean clear) {
        return clear ? db.deleteAllConversations(owner) : delete ? db.deleteConversation(owner, id)
                : id == null ? db.createConversation(owner) : db.setActiveConversation(owner, id);
    }
}
