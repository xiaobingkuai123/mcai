package cn.xiaobingkuai123.mcai;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import java.util.List;

public class GUIListener implements Listener {
    private final McAI plugin;
    public GUIListener(McAI plugin) { this.plugin = plugin; }

    @EventHandler
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) return;
        Inventory top = event.getView().getTopInventory();
        InventoryHolder holder = top.getHolder();
        if (!(holder instanceof MainMenuHolder || holder instanceof ModeMenuHolder
                || holder instanceof ClearConfirmHolder || holder instanceof RoundLimitHolder || holder instanceof SessionMenus.Holder)) return;

        event.setCancelled(true);
        if (event.getRawSlot() < 0 || event.getRawSlot() >= top.getSize()) return;
        ItemStack item = top.getItem(event.getRawSlot());
        if (item == null || item.getType() == Material.AIR) return;

        int slot = event.getRawSlot();
        Material type = item.getType();
        plugin.schedulerAdapter.runTask(player, () -> {
            if (!player.isOnline() || player.getOpenInventory().getTopInventory() != top) return;
            if (holder instanceof SessionMenus.Holder session) {
                session.click(slot);
                return;
            }
            if (holder instanceof ClearConfirmHolder confirm) {
                boolean allowed = confirm.action == ClearConfirmHolder.Action.CLEAR_PERSONAL_HISTORY
                        ? player.hasPermission("mcai.use") || player.hasPermission("mcai.admin") : player.hasPermission("mcai.admin");
                if (allowed) handleClearConfirmClick(type, player, confirm);
                return;
            }
            if (!player.hasPermission("mcai.use") && !player.hasPermission("mcai.admin")) return;
            if (holder instanceof MainMenuHolder menu) {
                if (menu.view == MainMenuHolder.View.HISTORY_CLEAR) {
                    if (type == Material.PAPER) openConfirmation(plugin, player, ClearConfirmHolder.Action.CLEAR_PERSONAL_HISTORY, 0);
                    else if (type == Material.BARRIER && player.hasPermission("mcai.admin")) openConfirmation(plugin, player, ClearConfirmHolder.Action.CLEAR_PUBLIC_HISTORY, 0);
                } else {
                    boolean canUse = player.hasPermission("mcai.use");
                    var action = MainSessionAction.click(slot, type, canUse, player.hasPermission("mcai.admin"), menu.purchase);
                    if (action != null) handleSessionAction(action, player);
                    else if (canUse && (slot != JavaMainMenu.BUY_SLOT || menu.purchase)) handleMainMenuClick(slot, type, player);
                }
            } else if (player.hasPermission("mcai.use")) {
                if (holder instanceof ModeMenuHolder) handleModeMenuClick(type, player);
                else handleRoundLimitClick(type, player);
            }
        });
    }

    @EventHandler
    public void onInventoryDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        Inventory top = event.getView().getTopInventory();
        InventoryHolder holder = top.getHolder();
        if (!(holder instanceof MainMenuHolder || holder instanceof ModeMenuHolder
                || holder instanceof ClearConfirmHolder || holder instanceof RoundLimitHolder || holder instanceof SessionMenus.Holder)) return;
        java.util.Set<Integer> rawSlots = event.getRawSlots();
        for (Integer slot : rawSlots) {
            if (slot < top.getSize()) {
                event.setCancelled(true);
                return;
            }
        }
    }

    private void handleMainMenuClick(int slot, Material type, Player player) {
        if (slot == JavaMainMenu.NORMAL_SLOT && type == Material.PAPER) {
            plugin.soundManager.playButtonClick(player);
            player.closeInventory();
            plugin.isProMode.put(player.getUniqueId(), false);
            new ModeMenu(plugin, player, false).open();
        } else if (slot == JavaMainMenu.PRO_SLOT && type == Material.DIAMOND) {
            plugin.soundManager.playButtonClick(player);
            player.closeInventory();
            plugin.isProMode.put(player.getUniqueId(), true);
            new ModeMenu(plugin, player, true).open();
        } else if (slot == JavaMainMenu.BUY_SLOT && type == Material.GOLD_INGOT) {
            plugin.soundManager.playButtonClick(player);
            player.closeInventory();
            if (!plugin.economyManager.isPointPurchaseAvailable()) {
                player.sendMessage(plugin.languageManager.get(player, "buy-disabled"));
            } else {
                plugin.economyManager.startPurchaseInput(player);
            }
        }
    }

    private void handleSessionAction(MainSessionAction action, Player player) {
        var menu = new SessionMenus(plugin, player, ConversationOwner.player(player.getUniqueId()));
        switch (action) {
            case LIST -> menu.list(0);
            case CREATE -> menu.create();
            case CLEAR -> menu.confirmClear();
            case SERVER -> new SessionMenus(plugin, player, ConversationOwner.publicAi()).server();
        }
    }

    private void handleModeMenuClick(Material type, Player player) {
        boolean isPro = plugin.isProMode.getOrDefault(player.getUniqueId(), false);
        if (type == Material.IRON_INGOT) {
            plugin.soundManager.playButtonClick(player);
            String mode = isPro ? "pro" : "normal";
            plugin.selectedChatMode.put(player.getUniqueId(), mode);
            startChatInput(player);
        } else if (type == Material.DIAMOND) {
            plugin.soundManager.playButtonClick(player);
            String mode = isPro ? "pro_think" : "normal_think";
            plugin.selectedChatMode.put(player.getUniqueId(), mode);
            startChatInput(player);
        } else if (type == Material.ARROW) {
            plugin.soundManager.playButtonClick(player);
            player.closeInventory();
            new JavaMainMenu(plugin, player).open();
        }
    }

    private void handleRoundLimitClick(Material type, Player player) {
        if (type == Material.GREEN_WOOL) new SessionMenus(plugin, player, ConversationOwner.player(player.getUniqueId())).create();
        else if (type == Material.RED_WOOL) player.closeInventory();
    }

    private void handleClearConfirmClick(Material type, Player player, ClearConfirmHolder holder) {
        if (holder.action == ClearConfirmHolder.Action.PUBLIC_RESET_DECISION) {
            if (type == Material.GREEN_WOOL || type == Material.RED_WOOL) {
                plugin.publicAiManager.resolveAdminDecision(player, holder.decisionId, type == Material.GREEN_WOOL);
                player.closeInventory();
            }
            return;
        }
        if (type == Material.GREEN_WOOL) {
            plugin.soundManager.playHistoryCleared(player);
            if (holder.action == ClearConfirmHolder.Action.CLEAR_PUBLIC_HISTORY) plugin.publicAiManager.clearHistory();
            else plugin.clearPlayerHistory(player.getUniqueId());
            player.sendMessage(plugin.languageManager.get(player, holder.action == ClearConfirmHolder.Action.CLEAR_PUBLIC_HISTORY ? "public-ai-cleared" : "history-cleared"));
            player.closeInventory();
        } else if (type == Material.RED_WOOL) {
            plugin.soundManager.playButtonClick(player);
            new JavaMainMenu(plugin, player).open();
        }
    }

    private void startChatInput(Player player) {
        player.closeInventory();
        plugin.waitingInputType.put(player.getUniqueId(), "chat");
        int points = plugin.economyManager.getRemainingPoints(player);
        player.sendMessage(plugin.languageManager.get(player, "chat-input-prompt"));
        player.sendMessage(plugin.languageManager.get(player, "chat-input-balance", "points", String.valueOf(points)));
    }

    static void openConfirmation(McAI plugin, Player player, ClearConfirmHolder.Action action, long decisionId) {
        boolean decision = action == ClearConfirmHolder.Action.PUBLIC_RESET_DECISION;
        String title = decision ? "public-ai-decision-title" : action == ClearConfirmHolder.Action.CLEAR_PUBLIC_HISTORY
                ? "public-ai-clear-confirm" : "public-ai-personal-confirm";
        var lang = plugin.languageManager.forRecipient(player);
        Inventory inv = Bukkit.createInventory(new ClearConfirmHolder(action, decisionId), 9, lang.get(title));
        inv.setItem(3, button(lang, Material.GREEN_WOOL, decision ? "public-ai-accept" : "clear-confirm-yes"));
        inv.setItem(5, button(lang, Material.RED_WOOL, decision ? "public-ai-reject" : "clear-confirm-no"));
        player.openInventory(inv);
    }

    private static ItemStack button(LanguageManager.Messages lang, Material material, String key) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(lang.get(key));
        meta.setLore(List.of(lang.get("public-ai-gui-lore")));
        item.setItemMeta(meta);
        return item;
    }
}
