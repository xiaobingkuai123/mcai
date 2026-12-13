package cn.xiaobingkuai123.mcai;

import org.bukkit.entity.Player;
import java.util.*;

final class PurchaseMenus {
    static void open(McAI plugin,Player player) {
        var rules=plugin.economyManager.plan(player).values();
        var provider=plugin.economyManager.purchaseProvider();
        if(provider==null||!rules.getBoolean("purchase.enabled",true)) {player.sendMessage(plugin.languages().get(player,"buy-disabled"));return;}
        int min=rules.getInt("purchase.min",1),max=rules.getInt("purchase.max",100);
        var entries=new ArrayList<GroupMenus.Entry>();
        int points=plugin.economyManager.getRemainingPoints(player);
        entries.add(new GroupMenus.Entry("balance",plugin.languages().get(player,"help-points-no-economy","free",String.valueOf(points)),List.of(provider.format(plugin.economyManager.purchasePrice(player))),null));
        var quantities=new LinkedHashSet<Integer>(List.of(min,5,10,max));
        for(int amount:quantities)if(amount>=min&&amount<=max)entries.add(new GroupMenus.Entry("quantity-"+amount,"text:"+amount,List.of(provider.format(amount*plugin.economyManager.purchasePrice(player))),()->confirm(plugin,player,amount)));
        entries.add(new GroupMenus.Entry("custom","lang:bedrock-buy-input",List.of(),()->custom(plugin,player)));
        GroupMenus.show(plugin,player,"purchase","lang:bedrock-buy-title",entries,0,()->GroupMenus.main(plugin,player));
    }
    static void custom(McAI plugin,Player player) {
        if(!plugin.isBedrockPlayer(player)){plugin.economyManager.startPurchaseInput(player);return;}
        var generation=plugin.runtime;var gui=generation.bedrockGui;var token=new Object();
        plugin.sessionViews.put(player.getUniqueId(),token);
        var form=org.geysermc.cumulus.form.CustomForm.builder()
            .title(GroupMenus.render(plugin,player,gui.getString("purchase-input.title","lang:bedrock-buy-title")))
            .input(GroupMenus.render(plugin,player,gui.getString("purchase-input.label","lang:bedrock-buy-input")),GroupMenus.render(plugin,player,gui.getString("purchase-input.placeholder","lang:bedrock-buy-placeholder")))
            .validResultHandler(result->plugin.schedulerAdapter.runTask(player,()->{
                if(!player.isOnline()||!player.hasPermission("mcai.use")||!plugin.sessionViews.remove(player.getUniqueId(),token))return;
                if(plugin.runtime.version!=generation.version){player.sendMessage(plugin.languages().get(player,"configuration-changed"));return;}
                try{confirm(plugin,player,Integer.parseInt(result.asInput(0).trim()));}
                catch(RuntimeException invalid){player.sendMessage(plugin.languages().get(player,"buy-invalid-number"));}
            })).closedOrInvalidResultHandler(()->plugin.sessionViews.remove(player.getUniqueId(),token));
        plugin.getFloodgateApi().sendForm(player.getUniqueId(),form.build());
    }
    static void confirm(McAI plugin,Player player,int amount) {
        var provider=plugin.economyManager.purchaseProvider();if(provider==null)return;
        var quote=plugin.economyManager.quote(player,amount);
        double price=quote.price();
        var entries=List.of(new GroupMenus.Entry("confirm","lang:clear-confirm-yes",List.of(String.valueOf(amount),provider.format(price*amount)),()->{
            plugin.economyManager.performPurchase(player,quote);player.closeInventory();
        }),new GroupMenus.Entry("cancel","lang:clear-confirm-no",List.of(),()->open(plugin,player)));
        GroupMenus.show(plugin,player,"purchase-confirm","lang:bedrock-buy-title",entries,0,()->open(plugin,player));
    }
}
