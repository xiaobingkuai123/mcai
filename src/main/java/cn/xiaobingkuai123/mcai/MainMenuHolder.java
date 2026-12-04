package cn.xiaobingkuai123.mcai;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.Inventory;
public class MainMenuHolder implements InventoryHolder {
    enum View { MAIN, HISTORY_CLEAR }
    final View view;
    final boolean purchase;
    MainMenuHolder(View view) { this(view, false); }
    MainMenuHolder(View view, boolean purchase) {
        this.view = view;
        this.purchase = purchase;
    }
    @Override public Inventory getInventory() { return null; }
}
