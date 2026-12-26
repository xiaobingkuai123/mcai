package cn.xiaobingkuai123.mcai;

import org.bukkit.entity.Player;
import java.util.*;

final class PurchaseMenus {
    static void open(McAI plugin,Player player,int requested,boolean bedrock,Runnable back) {
        var rules=plugin.economyManager.plan(player).values();
        var provider=plugin.economyManager.purchaseProvider();
        if(provider==null||!rules.getBoolean("purchase.enabled",true)) {player.sendMessage(plugin.languages().get(player,"buy-disabled"));return;}
        int min=rules.getInt("purchase.min",1),max=rules.getInt("purchase.max",100);
        var entries=new ArrayList<GroupMenus.Entry>();
        int points=plugin.economyManager.getRemainingPoints(player);
        entries.add(new GroupMenus.Entry("balance",plugin.languages().get(player,"help-points-no-economy","free",String.valueOf(points)),List.of(provider.format(plugin.economyManager.purchasePrice(player))),null));
        var quantities=new LinkedHashSet<Integer>(List.of(min,5,10,max));
        for(int amount:quantities)if(amount>=min&&amount<=max)entries.add(GroupMenus.Entry.fromPage("quantity-"+amount,"text:"+amount,List.of(provider.format(amount*plugin.economyManager.purchasePrice(player))),page->confirm(plugin,player,amount,bedrock,()->open(plugin,player,page,bedrock,back))));
        entries.add(GroupMenus.Entry.fromPage("custom","lang:bedrock-buy-input",List.of(),page->custom(plugin,player,bedrock,()->open(plugin,player,page,bedrock,back))));
        GroupMenus.show(plugin,player,"purchase","lang:bedrock-buy-title","",entries,requested,back,bedrock);
    }
    private static void custom(McAI plugin,Player player,boolean bedrock,Runnable back) {
        if(!plugin.isBedrockPlayer(player)){
            plugin.economyManager.startPurchaseInput(player,amount->confirm(plugin,player,amount,bedrock,back));
            return;
        }
        var generation=plugin.runtime;var gui=generation.bedrockGui;var token=new Object();
        plugin.sessionViews.put(player.getUniqueId(),token);
        var form=org.geysermc.cumulus.form.CustomForm.builder()
            .title(GroupMenus.render(plugin,player,gui.getString("purchase-input.title","lang:bedrock-buy-title")))
            .input(GroupMenus.render(plugin,player,gui.getString("purchase-input.label","lang:bedrock-buy-input")),GroupMenus.render(plugin,player,gui.getString("purchase-input.placeholder","lang:bedrock-buy-placeholder")))
            .validResultHandler(result->plugin.schedulerAdapter.runTask(player,()->{
                if(!player.isOnline()||!player.hasPermission("mcai.use")||!plugin.sessionViews.remove(player.getUniqueId(),token))return;
                if(plugin.runtime.version!=generation.version){player.sendMessage(plugin.languages().get(player,"configuration-changed"));return;}
                try{confirm(plugin,player,Integer.parseInt(result.asInput(0).trim()),bedrock,back);}
                catch(RuntimeException invalid){player.sendMessage(plugin.languages().get(player,"buy-invalid-number"));}
            })).closedOrInvalidResultHandler(()->plugin.sessionViews.remove(player.getUniqueId(),token));
        plugin.getFloodgateApi().sendForm(player.getUniqueId(),form.build());
    }
    static void confirm(McAI plugin,Player player,int amount) {
        boolean bedrock=plugin.shouldUseBedrockGui(player);
        confirm(plugin,player,amount,bedrock,()->open(plugin,player,0,bedrock,()->GroupMenus.main(plugin,player,0,bedrock)));
    }
    private static void confirm(McAI plugin,Player player,int amount,boolean bedrock,Runnable back) {
        if(!player.isOnline()||!player.hasPermission("mcai.use"))return;
        var provider=plugin.economyManager.purchaseProvider();if(provider==null)return;
        var quote=plugin.economyManager.quote(player,amount);
        double price=quote.price();
        var entries=List.of(new GroupMenus.Entry("confirm","lang:clear-confirm-yes",List.of(String.valueOf(amount),provider.format(price*amount)),()->{
            plugin.economyManager.performPurchase(player,quote);back.run();
        }),new GroupMenus.Entry("cancel","lang:clear-confirm-no",List.of(),back));
        GroupMenus.show(plugin,player,"purchase-confirm","lang:bedrock-buy-title","",entries,0,back,bedrock);
    }
}
