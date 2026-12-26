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
    private final McAI plugin;
    private final Player player;
    private final UUID playerId;
    private final boolean bedrock;
    private final ConversationOwner owner;
    private final Runnable parent;

    SessionMenus(McAI plugin, Player player, ConversationOwner owner) {
        this(plugin,player,owner,plugin.shouldUseBedrockGui(player));
    }
    private SessionMenus(McAI plugin,Player player,ConversationOwner owner,boolean bedrock) {
        this(plugin,player,owner,bedrock,()->GroupMenus.main(plugin,player,0,bedrock));
    }
    SessionMenus(McAI plugin,Player player,ConversationOwner owner,boolean bedrock,Runnable parent) {
        this.plugin = plugin;
        this.player = player;
        this.playerId = player.getUniqueId();
        this.bedrock = bedrock;
        this.owner = owner;
        this.parent = parent;
    }

    private record Button( Material material, String label, List<String> lore, Runnable action, String id) {
        Button(Material material,String label,List<String> lore,Runnable action){this(material,label,lore,action,"session-entry");}
    }
    private Button button( Material material, String key, Runnable action) {
        return new Button( material, text(key), List.of(), action,switch(key){case "gui-session-prev"->"previous";case "gui-session-next"->"next";case "gui-session-back"->"back";default->key;});
    }
    private String text(String key, String... values) { return plugin.languages().get(player, key, values); }
    private boolean allowed() {
        return plugin.isEnabled() && player.isOnline() && (owner.type() == ConversationOwner.Type.PLAYER
                ? player.hasPermission("mcai.use") && owner.key().equals(playerId.toString()) : player.hasPermission("mcai.admin"));
    }
    private boolean operationAllowed(String operation) {
        boolean result=allowed()&&(owner.type()!=ConversationOwner.Type.PLAYER||plugin.economyManager.sessionAllowed(player,operation));
        if(!result)player.sendMessage(text("no-permission"));return result;
    }
    private void main() {
        parent.run();
    }
    private enum View { LIST, DETAIL, MESSAGES, SERVER, DELETE_CONFIRM, CLEAR_CONFIRM, MESSAGE_PART, BOOK_VOLUMES }

    private void show(View view, String title, String content, List<Button> buttons) {
        show(view,title,content,buttons,0,1);
    }
    private void show(View view, String title, String content, List<Button> buttons,int page,int pages) {
        if (!allowed()) return;
        long configurationVersion=plugin.runtime.version;
        Object token = new Object();
        plugin.sessionViews.put(playerId, token);
        var gui=bedrock?plugin.runtime.bedrockGui:plugin.runtime.javaGui;
        String menu="sessions-"+view.name().toLowerCase(Locale.ROOT).replace('_','-');
        String path="menus."+menu;
        String configuredTitle=GroupMenus.render(plugin,player,gui.getString(path+".title",title));
        var entries=new ArrayList<GroupMenus.Entry>();
        for(var button:buttons) {
            String operation=switch(button.id()) {
                case "gui-new-session-btn" -> "new";
                case "gui-session-continue" -> "open";
                case "gui-session-view" -> "view";
                case "gui-session-rename" -> "rename";
                case "gui-session-delete" -> "delete";
                case "gui-session-clear-all" -> "clear";
                default -> null;
            };
            if(operation!=null&&owner.type()==ConversationOwner.Type.PLAYER&&!plugin.economyManager.sessionAllowed(player,operation))continue;
            String name=GroupMenus.render(plugin,player,gui.getString(path+".buttons."+button.id()+".text",button.label()));
            entries.add(new GroupMenus.Entry(button.id(),name,button.lore(),button.action()==null?null:()->{if(allowed()&&plugin.runtime.version==configurationVersion)button.action().run();},button.material()));
        }
        GroupMenus.show(plugin,player,menu,configuredTitle,content,entries,0,this::main,new GroupMenus.Pagination(page,pages),bedrock);

    }
    private <T> void result(CompletableFuture<T> future, Consumer<T> action) {
        long configurationVersion=plugin.runtime.version;
        Object token = new Object();
        plugin.sessionViews.put(playerId, token);
        var inventory = bedrock ? null : player.getOpenInventory().getTopInventory();
        future.whenComplete((value, error) -> {
            if (!plugin.isEnabled()) return;
            plugin.schedulerAdapter.runTask(player, () -> {
                if (!allowed() || plugin.runtime.version!=configurationVersion || plugin.sessionViews.get(playerId) != token
                        || (!bedrock && inventory != player.getOpenInventory().getTopInventory())) return;
                if (error == null) action.accept(value);
                else {
                    Throwable cause = error instanceof CompletionException ? error.getCause() : error;
                    if (cause instanceof ConversationRepository.SessionLimitException limit) {
                        player.sendMessage(text("gui-session-limit-reached", "limit", String.valueOf(limit.limit())));
                    } else if (cause instanceof NoSuchElementException) {
                        player.sendMessage(text("session-command-not-found"));
                        return;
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
        show(View.SERVER,text("gui-session-server-management"), "", List.of(
                button(Material.BOOK, "gui-session-public-ai", () -> new SessionMenus(plugin, player, ConversationOwner.publicAi(),bedrock,this::server).list(0)),
                button(Material.WRITABLE_BOOK, "gui-session-console", () -> new SessionMenus(plugin, player, ConversationOwner.console(),bedrock,this::server).list(0)),
                button(Material.ARROW, "gui-session-back", this::main)));
    }

    void list(int page) {
        if (!allowed()) return;
        int size = pageSize("sessions-list",10);
        var sessions = plugin.sessions;
        var data = sessions.getActiveConversation(owner).thenCompose(active ->
                sessions.listConversations(owner, page, size).thenCombine(sessions.countConversations(owner),
                        (rows, count) -> new Page(active.sessionNo(), rows, count)));
        result(data, view -> {
            if (view.rows().isEmpty() && page > 0) { list(Math.max(0,Math.ceilDiv(view.count(),size)-1)); return; }
            var buttons = new ArrayList<Button>();
            for (int i = 0; i < view.rows().size(); i++) {
                ConversationRef ref = view.rows().get(i);
                List<String> info = info(ref, ref.sessionNo() == view.active());
                buttons.add(new Button(Material.BOOK, label(ref) + (bedrock ? "\n" + String.join("\n", summary(ref)) : ""),
                        info, () -> detail(ref.stamp(), page)));
            }
            if (page > 0) buttons.add(button(Material.ARROW, "gui-session-prev", () -> list(page - 1)));
            buttons.add(button(Material.ARROW, "gui-session-back", this::main));
            buttons.add(button(Material.WRITABLE_BOOK, "gui-new-session-btn", () -> create(() -> list(page))));
            if (owner.type() != ConversationOwner.Type.PLAYER) buttons.add(button(Material.BARRIER, "gui-session-clear-all", () -> confirmClear(page)));
            if (((long)page + 1) * size < view.count()) buttons.add(button(Material.ARROW, "gui-session-next", () -> list(page + 1)));
            String title = text("gui-session-list-title") + " " + (page + 1);
            show(View.LIST, title, view.rows().isEmpty() ? text("gui-session-empty") : "", buttons,page,Math.max(1,Math.ceilDiv(view.count(),size)));
            plugin.sounds().play(player, "session-open");
        });
    }
    private int pageSize(String menu,int fallback) {
        if(!bedrock)return plugin.runtime.layout(menu).capacity();
        int value=plugin.runtime.bedrockMenus.style(menu,"").getInt("page-size",fallback);
        return value==0?Integer.MAX_VALUE:Math.clamp(value,1,10000);
    }
    private record Page(int active, List<ConversationRef> rows, int count) {}
    private String displayName(ConversationRef ref) {
        return "NOT_STARTED".equals(ref.titleStatus()) ? text("gui-session-new") : ref.title();
    }
    private String label(ConversationRef ref) {
        return "#" + ref.sessionNo() + " | " + displayName(ref);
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

    private void detail(SessionStamp target, int page) {
        result(plugin.sessions.getConversation(target), ref -> show(View.DETAIL, text("gui-session-detail-title"),
                label(ref) + "\n" + String.join("\n", info(ref, false)), List.of(
                        new Button(Material.BOOK, label(ref), info(ref, false), null, "information"),
                        button(Material.GREEN_WOOL, "gui-session-continue", () -> change(target,false,false,false,()->list(page))),
                        button(Material.BOOK, "gui-session-view", () -> messages(target, page, 0)),
                        button(Material.NAME_TAG, "gui-session-rename", () -> renameInput(target, page)),
                        button(Material.BARRIER, "gui-session-delete", () -> confirm("gui-session-delete-confirm", () -> change(target,true,false,false,()->list(page)), () -> detail(target, page))),
                        button(Material.ARROW, "gui-session-back", () -> list(page)))));
    }
    private void messages(SessionStamp target, int listPage, int page) {
        if(!operationAllowed("view"))return;
        result(plugin.sessions.loadMessages(target), rows -> {
            if (!operationAllowed("view")) return;
            int size = pageSize("sessions-messages",6);
            var buttons = new ArrayList<Button>();
            var previews = new ArrayList<String>();
            int safePage=Math.clamp(page,0,Math.max(0,Math.ceilDiv(rows.size(),size)-1));

            int first=(int)Math.min(rows.size(),(long)safePage*size);
            int end=(int)Math.min(rows.size(),(long)first+size);
            for (int i = first; i < end; i++) {
                var row = rows.get(i);
                boolean user = "user".equals(row.role());
                String role = text(user ? "gui-session-user" : "gui-session-assistant");
                String preview = PublicAiManager.splitCodePoints(row.content().replaceAll("\\s+", " "), 60).stream().findFirst().orElse("");
                previews.add(role + " · " + preview);
                buttons.add(new Button(user ? Material.PAPER : Material.WRITABLE_BOOK, role,
                        List.of(preview), () -> openMessage(target, listPage, safePage, role, row.content()),user?"user-message":"assistant-message"));
            }
            if (safePage > 0) buttons.add(button(Material.ARROW, "gui-session-prev", () -> messages(target, listPage, safePage - 1)));
            buttons.add(button(Material.ARROW, "gui-session-back", () -> detail(target, listPage)));
            if (((long)safePage + 1) * size < rows.size()) buttons.add(button(Material.ARROW, "gui-session-next", () -> messages(target, listPage, safePage + 1)));
            show(View.MESSAGES, text("gui-session-view-title") + " " + (safePage + 1), String.join("\n", previews), buttons,safePage,Math.max(1,Math.ceilDiv(rows.size(),size)));
        });
    }
    private void openMessage(SessionStamp target, int listPage, int page, String role, String content) {
        if (!operationAllowed("view")) return;
        if (bedrock) {
            var parts = DisplayText.chunks(DisplayText.normalize(content), 500);
            messageForm(target, listPage, page, role, parts.isEmpty() ? List.of("") : parts, 0);
            return;
        }
        var pages = DisplayText.bookPages(content);
        if (pages.size() <= 100) openBook(role, pages);
        else bookVolumes(target, listPage, page, role, pages, 0);
    }

    private void messageForm(SessionStamp target, int listPage, int page, String role, List<String> parts, int part) {
        var buttons = new ArrayList<Button>();
        if (part > 0) buttons.add(button(Material.ARROW, "gui-session-prev",
                () -> messageForm(target, listPage, page, role, parts, part - 1)));
        buttons.add(button(Material.ARROW, "gui-session-back", () -> messages(target, listPage, page)));
        if (part + 1 < parts.size()) buttons.add(button(Material.ARROW, "gui-session-next",
                () -> messageForm(target, listPage, page, role, parts, part + 1)));
        show(View.MESSAGE_PART, role, parts.get(part), buttons,part,parts.size());
    }

    private void bookVolumes(SessionStamp target, int listPage, int page, String role, List<String> pages, int volume) {
        var buttons = new ArrayList<Button>();
        int first = volume * 100;
        buttons.add(new Button(Material.WRITTEN_BOOK, role + " " + (volume + 1), List.of(),
                () -> openBook(role, pages.subList(first, Math.min(first + 100, pages.size())))));
        if (volume > 0) buttons.add(button(Material.ARROW, "gui-session-prev",
                () -> bookVolumes(target, listPage, page, role, pages, volume - 1)));
        buttons.add(button(Material.ARROW, "gui-session-back", () -> messages(target, listPage, page)));
        if (first + 100 < pages.size()) buttons.add(button(Material.ARROW, "gui-session-next",
                () -> bookVolumes(target, listPage, page, role, pages, volume + 1)));
        show(View.BOOK_VOLUMES, role, "", buttons,volume,Math.max(1,Math.ceilDiv(pages.size(),100)));
    }

    private void openBook(String role, List<String> pages) {
        plugin.schedulerAdapter.runTask(player, () -> {
            if (!operationAllowed("view") || bedrock) return;
            var book = new ItemStack(Material.WRITTEN_BOOK);
            var meta = (org.bukkit.inventory.meta.BookMeta) book.getItemMeta();
            meta.title(net.kyori.adventure.text.Component.text("McAI"));
            meta.author(net.kyori.adventure.text.Component.text(role));
            meta.pages(pages.stream().<net.kyori.adventure.text.Component>map(net.kyori.adventure.text.Component::text).toList());
            book.setItemMeta(meta);
            player.openBook(book);
        }, null);
    }

    void create() { create(this::main); }
    private void create(Runnable after) {
        if(operationAllowed("new"))change(null,false,false,false,after);
    }

    private static final int COMMAND_PAGE_SIZE = 8;
    private static final List<String> COMMANDS = List.of("list", "new", "open", "rename", "delete", "view", "clear");

    void command(String[] args) {
        if (!allowed() || owner.type() != ConversationOwner.Type.PLAYER) return;
        if (args.length == 1) {
            player.sendMessage(text("session-command-help"));
            if (player.hasPermission("mcai.admin")) AdminSessionCommands.help(plugin, player);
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
            long page = args.length == 2 ? 1 : SessionNumbers.parse(args[2]);
            if (args.length > 3 || page < 1 || page > Integer.MAX_VALUE / COMMAND_PAGE_SIZE) {
                player.sendMessage(text("session-command-page-invalid"));
            } else commandList((int) page);
            return;
        }
        if (!List.of("open", "view", "rename", "delete").contains(action)) {
            player.sendMessage(text("session-command-invalid")); return;
        }
        int number = args.length > 2 ? SessionNumbers.parse(args[2]) : -1;
        if (number < 1 || (action.equals("rename") ? args.length < 4 : args.length != 3)) {
            player.sendMessage(text("session-command-invalid")); return;
        }
        SessionKey key = new SessionKey(owner, number);
        switch (action) {
            case "rename" -> rename(key, String.join(" ", Arrays.copyOfRange(args, 3, args.length)), null);
            case "open" -> change(key, false, false, true);
            case "delete" -> {
                if (!operationAllowed(action)) return;
                result(plugin.sessions.getConversation(key), ref -> {
                    if (operationAllowed("delete")) confirm("gui-session-delete-confirm",
                            () -> change(ref.stamp(), true, false, true), () -> list(0));
                });
            }
            case "view" -> {
                if (!operationAllowed(action)) return;
                result(plugin.sessions.getConversation(key), ref -> messages(ref.stamp(), 0, 0));
            }
        }
    }

    private void renameInput(SessionStamp target, int page) {
        if (!operationAllowed("rename")) return;
        if (plugin.isBedrockPlayer(player)) {
            long version = plugin.runtime.version;
            Object token = new Object();
            plugin.sessionViews.put(playerId, token);
            var form = org.geysermc.cumulus.form.CustomForm.builder()
                    .title(GroupMenus.render(plugin,player,plugin.runtime.bedrockGui.getString("rename-input.title","lang:gui-session-rename")))
                    .input(GroupMenus.render(plugin,player,plugin.runtime.bedrockGui.getString("rename-input.label","lang:gui-session-rename-input")),
                        GroupMenus.render(plugin,player,plugin.runtime.bedrockGui.getString("rename-input.placeholder","text:")))
                    .validResultHandler(response -> plugin.schedulerAdapter.runTask(player, () -> {
                        if (!allowed() || !plugin.sessionViews.remove(playerId, token)) return;
                        if(plugin.runtime.version!=version){player.sendMessage(text("configuration-changed"));return;}
                        rename(target, response.asInput(0), () -> detail(target, page));
                    })).closedOrInvalidResultHandler(() -> plugin.sessionViews.remove(playerId, token));
            plugin.getFloodgateApi().sendForm(playerId, form.build());
        } else {
            player.closeInventory();
            long version = plugin.runtime.version;
            plugin.sessionRenameInputs.put(playerId, name -> {
                if (plugin.runtime.version == version) rename(target, name, () -> detail(target, page));
                else player.sendMessage(text("configuration-changed"));
            });
            plugin.waitingInputType.put(playerId, "session-rename");
            player.sendMessage(text("gui-session-rename-input"));
        }
    }

    private void rename(SessionTarget target, String name, Runnable after) {
        if (!operationAllowed("rename")) return;
        String normalized = name == null ? null : name.strip();
        if (!ConversationRepository.validSessionName(normalized)) {
            player.sendMessage(text("session-command-name-invalid", "limit", Integer.toString(ConversationRepository.MAX_SESSION_NAME)));
            if (after != null) after.run();
            return;
        }
        result(plugin.sessions.renameConversation(target, normalized), ref -> {
            plugin.sounds().play(player, "session-rename");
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
            plugin.sounds().play(player, "session-open");
            player.sendMessage(text("session-command-page", "page", Integer.toString(page), "pages", Integer.toString(pages)));
            if (data.rows().isEmpty()) player.sendMessage(text("gui-session-empty"));
            ZoneId zone = displayZone();
            for (ConversationRef ref : data.rows()) player.sendMessage(text("session-command-row", "number", Integer.toString(ref.sessionNo()),
                    "name", displayName(ref), "updated", SessionDisplay.timestamp(ref.updatedAt(), zone)));
        });
    }

    List<String> completeCommand(String[] args) {
        if (!allowed() || owner.type() != ConversationOwner.Type.PLAYER) return List.of();
        if (args.length == 2) return matching(COMMANDS.stream()
                .filter(action -> action.equals("list") || plugin.economyManager.sessionAllowed(player, action)).toList(), args[1]);
        String action = args[1].toLowerCase(Locale.ROOT);
        if (!List.of("open", "rename", "delete", "view").contains(action)
                || !plugin.economyManager.sessionAllowed(player, action)) return List.of();
        if (args.length != 3) return List.of();
        var choices = new ArrayList<String>();
        for (var ref : plugin.sessions.completionCandidates(owner)) choices.add(Integer.toString(ref.sessionNo()));
        return matching(choices, args[args.length - 1]);
    }

    private static int pageCount(int count) { return Math.max(1, Math.ceilDiv(count, COMMAND_PAGE_SIZE)); }

    private static List<String> matching(List<String> choices, String prefix) {
        String normalized = prefix.toLowerCase(Locale.ROOT);
        return choices.stream().filter(choice -> choice.startsWith(normalized)).toList();
    }

    void confirmClear() { confirmClear(0); }
    private void confirmClear(int page) {
        confirm("gui-session-clear-all-confirm", () -> change(null,false,true,false,()->list(page)), () -> list(page));
    }
    private void confirm(String key, Runnable action, Runnable back) {
        show(key.equals("gui-session-delete-confirm")?View.DELETE_CONFIRM:View.CLEAR_CONFIRM,text(key), text(key), List.of(button(Material.GREEN_WOOL, "clear-confirm-yes", action),
                button(Material.RED_WOOL, "clear-confirm-no", back),button(Material.ARROW,"gui-session-back",back)));
    }
    private void change(SessionTarget target, boolean delete, boolean clear, boolean fromCommand) {
        change(target,delete,clear,fromCommand,()->list(0));
    }
    private void change(SessionTarget target, boolean delete, boolean clear, boolean fromCommand,Runnable after) {
        if (target != null && !owner.equals(target.key().owner())) throw new IllegalArgumentException("Wrong menu owner");
        if (!operationAllowed(clear?"clear":delete?"delete":target==null?"new":"open")) return;
        var db = plugin.sessions;
        CompletableFuture<?> operation;
        if (owner.type() == ConversationOwner.Type.PUBLIC_AI) {
            var publicAi = plugin.publicAiManager;
            operation = clear ? publicAi.clearHistory() : delete ? publicAi.deleteSession(target)
                    : target == null ? publicAi.newSession() : publicAi.switchSession(target);
        } else if (owner.type() == ConversationOwner.Type.CONSOLE) {
            plugin.chatManager.invalidateConsoleRequest();
            operation = changeInDatabase(db, target, delete, clear);
        } else {
            synchronized (plugin.playerHistoryLock(playerId)) {
                if (!delete && !clear && target != null && plugin.activePlayerRequests.containsKey(playerId)) {
                    player.sendMessage(text("gui-session-busy"));
                    return;
                }
                plugin.invalidatePlayerRequests(playerId);
                var output = plugin.activeStreamOutputs.remove(playerId);
                if (output != null) output.closeNow();
                operation = changeInDatabase(db, target, delete, clear);
            }
        }
        result(operation, value -> {
            if (clear || delete || target == null) player.sendMessage(text(clear ? "history-cleared" : delete ? "gui-session-delete-success" : "gui-session-created"));
            if (!clear) {
                plugin.sounds().play(player, delete ? "session-delete" : target == null ? "session-create" : "session-switch");
            }
            if (target != null && !delete && owner.type() == ConversationOwner.Type.PLAYER && value instanceof ConversationRef current)
                player.sendMessage(text("session-command-opened", "number", Integer.toString(current.sessionNo())));
            if (fromCommand) {
                if (delete) player.closeInventory();
                return;
            }
            after.run();
        });
    }
    private CompletableFuture<?> changeInDatabase(ConversationRepository db, SessionTarget target, boolean delete, boolean clear) {
        return clear ? db.deleteAllConversations(owner) : delete ? db.deleteConversation(target)
                : target == null ? db.createConversation(owner) : db.setActiveConversation(target);
    }
}
