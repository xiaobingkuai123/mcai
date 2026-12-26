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
        if(!(event.getWhoClicked() instanceof Player player))return;
        Inventory top=event.getView().getTopInventory();
        if(!(top.getHolder() instanceof GroupMenus.Holder holder))return;
        event.setCancelled(true);
        if (!event.getClick().isLeftClick() && !event.getClick().isRightClick() || event.isShiftClick()) return;
        int slot=event.getRawSlot();
        if(slot<0||slot>=top.getSize())return;
        Runnable action=holder.actions.get(slot);
        if(action==null)return;
        plugin.schedulerAdapter.runTask(player,()->{
            if(player.isOnline()&&player.getOpenInventory().getTopInventory()==top)action.run();
        });
    }
    @EventHandler
    public void onInventoryDrag(org.bukkit.event.inventory.InventoryDragEvent event) {
        if(event.getView().getTopInventory().getHolder() instanceof GroupMenus.Holder)event.setCancelled(true);
    }

    @EventHandler
    public void onInventoryClose(org.bukkit.event.inventory.InventoryCloseEvent event) {
        if(event.getInventory().getHolder() instanceof GroupMenus.Holder holder)
            plugin.sessionViews.remove(event.getPlayer().getUniqueId(),holder.token);
    }

    static void openConfirmation(McAI plugin, Player player, ClearConfirmHolder.Action action, long decisionId) {
        boolean bedrock=plugin.shouldUseBedrockGui(player);
        Runnable back=()->GroupMenus.main(plugin,player,0,bedrock);
        boolean decision=action==ClearConfirmHolder.Action.PUBLIC_RESET_DECISION;
        var entries=List.of(
            new GroupMenus.Entry("confirm",decision?"lang:public-ai-accept":"lang:clear-confirm-yes",List.of(),()->{
                if(decision){plugin.publicAiManager.resolveAdminDecision(player,decisionId,true);return;}
                if(action==ClearConfirmHolder.Action.CLEAR_PUBLIC_HISTORY){if(player.hasPermission("mcai.admin"))plugin.publicAiManager.clearHistory();}
                else if(plugin.economyManager.sessionAllowed(player,"clear"))plugin.clearPlayerHistory(player.getUniqueId());
                player.closeInventory();
            }),new GroupMenus.Entry("cancel",decision?"lang:public-ai-reject":"lang:clear-confirm-no",List.of(),()->{
                if(decision)plugin.publicAiManager.resolveAdminDecision(player,decisionId,false);else back.run();
            }));
        GroupMenus.show(plugin,player,decision?"public-decision":"clear-confirm",decision?"lang:public-ai-decision-title":"lang:public-ai-personal-confirm","",entries,0,back,bedrock);
    }

}
