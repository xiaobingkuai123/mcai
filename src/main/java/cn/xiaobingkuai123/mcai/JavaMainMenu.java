package cn.xiaobingkuai123.mcai;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.ItemMeta;
import java.util.List;

public class JavaMainMenu {
    static final int SIZE = 36;
    static final int NORMAL_SLOT = 10;
    static final int PRO_SLOT = 12;
    static final int BUY_SLOT = 24;
    private static final int COLUMNS = 9;

    static boolean isBorderSlot(int slot) {
        return slot >= 0 && slot < SIZE && (slot < COLUMNS || slot >= SIZE - COLUMNS
                || slot % COLUMNS == 0 || slot % COLUMNS == COLUMNS - 1);
    }

    private final McAI plugin;
    private final Player viewer;
    public JavaMainMenu(McAI plugin, Player viewer) { this.plugin = plugin; this.viewer = viewer; }

    private ItemStack sessionButton(MainSessionAction action) {
        ItemStack item = new ItemStack(action.material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(plugin.languageManager.get(viewer, action.label));
        meta.setLore(List.of(plugin.languageManager.get(viewer, action.lore())));
        item.setItemMeta(meta);
        return item;
    }

    public void open() {
        var lang = plugin.languageManager.forRecipient(viewer);
        boolean purchase = plugin.economyManager.isPointPurchaseAvailable();
        Inventory inventory = Bukkit.createInventory(new MainMenuHolder(MainMenuHolder.View.MAIN, purchase), SIZE, lang.get("gui-main-title"));
        ItemStack glassPane = new ItemStack(Material.BLACK_STAINED_GLASS_PANE);
        ItemMeta glassMeta = glassPane.getItemMeta();
        glassMeta.setDisplayName(" ");
        glassPane.setItemMeta(glassMeta);
        for (int slot = 0; slot < inventory.getSize(); slot++) {
            if (isBorderSlot(slot)) inventory.setItem(slot, glassPane);
        }

        ItemStack normalButton = new ItemStack(Material.PAPER);
        ItemMeta normalMeta = normalButton.getItemMeta();
        normalMeta.setDisplayName(lang.get("gui-normal-btn"));
        normalMeta.setLore(List.of(lang.get("gui-normal-lore")));
        normalButton.setItemMeta(normalMeta);
        inventory.setItem(NORMAL_SLOT, normalButton);

        ItemStack proButton = new ItemStack(Material.DIAMOND);
        ItemMeta proMeta = proButton.getItemMeta();
        proMeta.setDisplayName(lang.get("gui-pro-btn"));
        proMeta.setLore(List.of(lang.get("gui-pro-lore")));
        proButton.setItemMeta(proMeta);
        inventory.setItem(PRO_SLOT, proButton);
        for (var action : MainSessionAction.visible(viewer.hasPermission("mcai.use"), viewer.hasPermission("mcai.admin"))) {
            inventory.setItem(action.slot(purchase), sessionButton(action));
        }

        if (purchase && viewer.hasPermission("mcai.use")) {
            ItemStack item = new ItemStack(Material.GOLD_INGOT);
            ItemMeta meta = item.getItemMeta();
            meta.setDisplayName(lang.get("gui-buy-btn"));
            int free = plugin.economyManager.getRemainingPoints(viewer);
            var record = plugin.economyManager.dailyUsageRecords.get(viewer.getUniqueId());
            meta.setLore(List.of(lang.get("gui-buy-action-lore"), lang.get("gui-buy-lore",
                    "free", String.valueOf(free), "bought", String.valueOf(record == null ? 0 : record.pointsBought))));
            item.setItemMeta(meta);
            inventory.setItem(BUY_SLOT, item);
        }
        viewer.openInventory(inventory);
    }
}
