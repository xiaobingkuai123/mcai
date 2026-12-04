package cn.xiaobingkuai123.mcai;

import org.bukkit.Material;

import java.util.List;

/** Shared layout and click bindings for the Java main menu's session actions. */
enum MainSessionAction {
    LIST(14, Material.BOOK, "gui-sessions-btn"),
    CREATE(16, Material.WRITABLE_BOOK, "gui-new-session-btn"),
    SERVER(20, Material.COMPASS, "gui-session-server-management"),
    CLEAR(22, Material.BARRIER, "gui-clear-btn");

    final int slot;
    final Material material;
    final String label;

    MainSessionAction(int slot, Material material, String label) {
        this.slot = slot;
        this.material = material;
        this.label = label;
    }

    boolean allowed(boolean canUse, boolean admin) {
        return this == SERVER ? admin : canUse;
    }

    String lore() { return this == CLEAR ? "gui-clear-lore" : label + "-lore"; }

    static List<MainSessionAction> visible(boolean canUse, boolean admin) {
        return java.util.Arrays.stream(values()).filter(action -> action.allowed(canUse, admin)).toList();
    }

    int slot(boolean purchase) {
        return !purchase && (this == SERVER || this == CLEAR) ? slot + 1 : slot;
    }

    static MainSessionAction click(int slot, Material material, boolean canUse, boolean admin, boolean purchase) {
        for (var action : values()) {
            if (action.slot(purchase) == slot && action.material == material && action.allowed(canUse, admin)) return action;
        }
        return null;
    }
}
