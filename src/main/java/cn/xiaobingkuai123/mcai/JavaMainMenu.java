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
        meta.setDisplayName(plugin.languages().get(viewer, action.label));
        meta.setLore(List.of(plugin.languages().get(viewer, action.lore())));
        item.setItemMeta(meta);
        return item;
    }

    public void open() { GroupMenus.main(plugin,viewer); }
}
