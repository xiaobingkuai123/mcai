package cn.xiaobingkuai123.mcai;
import org.bukkit.entity.Player;
import org.geysermc.cumulus.form.SimpleForm;
import org.geysermc.cumulus.form.CustomForm;
import org.geysermc.cumulus.util.FormImage;
import java.util.ArrayList;

public class BedrockForms {
    public static void openNextRoundForm(McAI plugin, Player player) {
        var lang = plugin.languageManager.forRecipient(player);
        SimpleForm form = SimpleForm.builder().title(lang.get("round-limit-title")).content(lang.get("round-limit-content"))
                .button(lang.get("round-limit-next")).button(lang.get("round-limit-cancel"))
                .validResultHandler(r -> plugin.schedulerAdapter.runTask(player, () -> { if (!player.isOnline()) return; if (r.clickedButtonId() == 0) { new SessionMenus(plugin, player, ConversationOwner.player(player.getUniqueId())).create(); } }))
                .closedResultHandler(() -> {}).build();
        plugin.getFloodgateApi().sendForm(player.getUniqueId(), form);
    }

    private static void handleFormClosed(McAI plugin, Player player) {
        plugin.waitingInputType.remove(player.getUniqueId());
        plugin.selectedChatMode.remove(player.getUniqueId());
        plugin.isProMode.remove(player.getUniqueId());
    }

    public static void openMainMenu(McAI plugin, Player player) {
        plugin.soundManager.playMenuOpen(player);
        var lang = plugin.languageManager.forRecipient(player);
        var uuid = player.getUniqueId();
        var token = new Object();
        plugin.sessionViews.put(uuid, token);
        var form = SimpleForm.builder().title(lang.get("bedrock-main-title"));
        var buttons = new ArrayList<Runnable>();
        var menu = new SessionMenus(plugin, player, ConversationOwner.player(uuid));
        if (player.hasPermission("mcai.use")) {
            button(form, buttons, lang.get("bedrock-normal-btn"), "items/paper", () -> openChatForm(plugin, player, false));
            button(form, buttons, lang.get("bedrock-pro-btn"), "items/diamond", () -> openChatForm(plugin, player, true));
            button(form, buttons, lang.get("gui-sessions-btn"), "items/book_normal", () -> menu.list(0));
            button(form, buttons, lang.get("gui-new-session-btn"), "items/book_writable", menu::create);
        }
        if (player.hasPermission("mcai.admin")) {
            button(form, buttons, lang.get("gui-session-server-management"), "items/compass_item", () ->
                    new SessionMenus(plugin, player, ConversationOwner.publicAi()).server());
        }
        if (player.hasPermission("mcai.use")) {
            button(form, buttons, lang.get("bedrock-clear-btn"), "blocks/barrier", menu::confirmClear);
            if (plugin.economyManager.isPointPurchaseAvailable()) {
                button(form, buttons, lang.get("bedrock-buy-btn"), "items/gold_ingot", () -> openBuyForm(plugin, player));
            }
        }
        form.validResultHandler(response -> plugin.schedulerAdapter.runTask(player, () -> {
            if (!plugin.isEnabled() || !player.isOnline() || !plugin.sessionViews.remove(uuid, token)) return;
            int id = response.clickedButtonId();
            if (id >= 0 && id < buttons.size()) buttons.get(id).run();
        }));
        form.closedOrInvalidResultHandler(() -> plugin.sessionViews.remove(uuid, token));
        plugin.getFloodgateApi().sendForm(uuid, form.build());
    }

    public static void openChatForm(McAI plugin, Player player, boolean isPro) {
        if (!player.isOnline() || !player.hasPermission("mcai.use")) return;
        var lang = plugin.languageManager.forRecipient(player);
        int thinkCost = isPro ? plugin.proThinkCostPoints : plugin.normalThinkCostPoints;
        CustomForm form = CustomForm.builder()
                .title(lang.get("bedrock-chat-title"))
                .input(lang.get("bedrock-chat-input"), lang.get("bedrock-chat-placeholder"))
                .toggle(lang.get("bedrock-think-toggle", "cost", String.valueOf(thinkCost)), false)
                .validResultHandler(response -> plugin.schedulerAdapter.runTask(player, () -> {
                    if (!player.isOnline() || !player.hasPermission("mcai.use")) return;
                    String question = response.asInput(0).trim();
                    if (question.isEmpty()) return;
                    boolean thinking = response.asToggle(1);
                    String mode = isPro ? (thinking ? "pro_think" : "pro") : (thinking ? "normal_think" : "normal");
                    plugin.selectedChatMode.put(player.getUniqueId(), mode);
                    if (!plugin.economyManager.performPreChecks(player, question, mode)) return;
                    plugin.soundManager.playThinkingStart(player);
                    player.sendMessage(plugin.languageManager.get(player, "thinking"));
                    plugin.chatManager.askPlayer(player, question, mode);
                }))
                .closedResultHandler(() -> plugin.schedulerAdapter.runTask(
                        player, () -> handleFormClosed(plugin, player)))
                .build();
        plugin.getFloodgateApi().sendForm(player.getUniqueId(), form);
    }

    private static void button(SimpleForm.Builder form, ArrayList<Runnable> buttons,
                               String label, String texture, Runnable action) {
        form.button(label, FormImage.Type.PATH, "textures/" + texture);
        buttons.add(action);
    }

    private static void openBuyForm(McAI plugin, Player player) {
        if (!player.isOnline() || !player.hasPermission("mcai.use")) return;
        var economy = plugin.economyManager.purchaseProvider();
        if (economy == null) {
            player.sendMessage(plugin.languageManager.get(player, "buy-disabled"));
            return;
        }
        var lang = plugin.languageManager.forRecipient(player);
        int freePoints = plugin.economyManager.getRemainingPoints(player);
        String maxStr = plugin.maxBuyPerDay < 0 ? "∞" : String.valueOf(plugin.maxBuyPerDay);
        var record = plugin.economyManager.dailyUsageRecords.get(player.getUniqueId());
        CustomForm form = CustomForm.builder()
                .title(lang.get("bedrock-buy-title"))
                .label(lang.get("bedrock-buy-info",
                        "free", String.valueOf(freePoints),
                        "bought", String.valueOf(record != null ? record.pointsBought : 0),
                        "max", maxStr,
                        "price", economy.format(plugin.costPerPoint),
                        "balance", economy.format(economy.getBalance(player))))
                .input(lang.get("bedrock-buy-input"), lang.get("bedrock-buy-placeholder"))
                .validResultHandler(response -> plugin.schedulerAdapter.runTask(player, () -> {
                    if (!player.isOnline() || !player.hasPermission("mcai.use")) return;
                    int amount;
                    try {
                        amount = Integer.parseInt(response.asInput(1).trim());
                    } catch (NumberFormatException e) {
                        player.sendMessage(lang.get("buy-invalid-number"));
                        return;
                    }
                    plugin.economyManager.performPurchase(player, amount);
                }))
                .closedResultHandler(() -> plugin.schedulerAdapter.runTask(
                        player, () -> handleFormClosed(plugin, player)))
                .build();
        plugin.getFloodgateApi().sendForm(player.getUniqueId(), form);
    }
}
