package cn.xiaobingkuai123.mcai;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.*;
import org.geysermc.cumulus.form.SimpleForm;
import org.geysermc.cumulus.form.CustomForm;
import java.util.*;

/** One filtered action list, rendered through the platform-specific configuration. */
final class GroupMenus {
    record Entry(String id,String label,List<String> lore,Runnable action,Material material) {
        Entry(String id,String label,List<String> lore,Runnable action){this(id,label,lore,action,Material.PAPER);}
    }
    static final class Holder implements InventoryHolder {
        Object token;
        Inventory inventory;
        final Map<Integer,Runnable> actions=new HashMap<>();
        @Override public Inventory getInventory(){return inventory;}
    }
    static void main(McAI plugin,Player player) {
        var entries=new ArrayList<Entry>();
        if(player.hasPermission("mcai.use")) {
            var gui=plugin.isBedrockPlayer(player)?plugin.runtime.bedrockGui:plugin.runtime.javaGui;
            if(gui.getBoolean("menus.main.direct-groups",false)) {
                var generation=plugin.runtime;var plan=generation.plan(player::hasPermission);
                for(var group:generation.groups.values())if(group.options().values().stream().anyMatch(o->generation.accessible(plan,o)))
                    entries.add(new Entry(group.id(),group.name(),group.description(),()->options(plugin,player,group.id(),0)));
            } else entries.add(new Entry("chat", "lang:gui-normal-btn",List.of(),()->groups(plugin,player,0)));
            entries.add(new Entry("sessions","lang:gui-sessions-btn",List.of(),()->new SessionMenus(plugin,player,ConversationOwner.player(player.getUniqueId())).list(0)));
            if(plugin.economyManager.sessionAllowed(player,"new"))entries.add(new Entry("new-session","lang:gui-new-session-btn",List.of(),()->new SessionMenus(plugin,player,ConversationOwner.player(player.getUniqueId())).create()));
            if(plugin.economyManager.isPointPurchaseAvailable()&&plugin.economyManager.plan(player).values().getBoolean("purchase.enabled",true)) entries.add(new Entry("buy","lang:gui-buy-btn",List.of(),()->PurchaseMenus.open(plugin,player)));
        }
        if(player.hasPermission("mcai.admin"))entries.add(new Entry("server","lang:gui-session-server-management",List.of(),()->new SessionMenus(plugin,player,ConversationOwner.publicAi()).server()));
        show(plugin,player,"main","lang:gui-main-title",entries,0,()->player.closeInventory());
    }
    static void groups(McAI plugin,Player player,int page) {
        var config=plugin.runtime;var plan=config.plan(player::hasPermission);var entries=new ArrayList<Entry>();
        for(var group:config.groups.values())if(group.options().values().stream().anyMatch(o->config.accessible(plan,o)))entries.add(new Entry(group.id(),group.name(),group.description(),()->options(plugin,player,group.id(),0,page)));
        show(plugin,player,"groups","lang:gui-normal-btn",entries,page,()->main(plugin,player));
    }
    static void options(McAI plugin,Player player,String id,int page) {options(plugin,player,id,page,0);}
    static void options(McAI plugin,Player player,String id,int page,int parentPage) {
        var config=plugin.runtime;var group=config.groups.get(id);if(group==null)return;
        var plan=config.plan(player::hasPermission);var entries=new ArrayList<Entry>();
        for(var option:group.options().values())if(config.accessible(plan,option)) {
            var lore=new ArrayList<>(option.description());
            entries.add(new Entry(option.id(),option.name(),lore,()->input(plugin,player,option.key(),config.version)));
        }
        show(plugin,player,"options-"+id,group.name(),entries,page,()->groups(plugin,player,parentPage));
    }
    static void input(McAI plugin,Player player,String key,long version) {
        var config=plugin.runtime;
        if(!player.hasPermission("mcai.use")||config.version!=version||!config.accessible(config.plan(player::hasPermission),config.options.get(key))) {groups(plugin,player,0);return;}
        if(plugin.isBedrockPlayer(player)) {
            Object token=new Object();plugin.sessionViews.put(player.getUniqueId(),token);
            var gui=config.bedrockGui;
            var form=CustomForm.builder().title(render(plugin,player,gui.getString("input.title","lang:bedrock-chat-title")))
                .input(render(plugin,player,gui.getString("input.label","lang:bedrock-chat-input")),render(plugin,player,gui.getString("input.placeholder","lang:bedrock-chat-placeholder")))
                .validResultHandler(result->plugin.schedulerAdapter.runTask(player,()->{
                    if(!player.isOnline()||!plugin.sessionViews.remove(player.getUniqueId(),token))return;
                    if(plugin.runtime.version!=version){player.sendMessage(plugin.languages().get(player,"configuration-changed"));return;}
                    String question=result.asInput(0);if(question!=null&&!question.isBlank())plugin.chatManager.askPlayer(player,question,key);
                })).closedOrInvalidResultHandler(()->plugin.sessionViews.remove(player.getUniqueId(),token)).build();
            plugin.getFloodgateApi().sendForm(player.getUniqueId(),form);
        } else {
            plugin.inputVersions.put(player.getUniqueId(),version);
            plugin.selectedChatMode.put(player.getUniqueId(),key);
            plugin.waitingInputType.put(player.getUniqueId(),"chat");player.closeInventory();
            player.sendMessage(plugin.languages().get(player,"chat-input-prompt"));
        }
    }
    static String render(McAI plugin,Player player,String value) {return value.startsWith("lang:")?plugin.languages().get(player,value.substring(5)):value.startsWith("text:")?value.substring(5):value;}
    static void clickSound(McAI plugin,Player player,org.bukkit.configuration.ConfigurationSection gui,String path,String id) {
        var selected=MenuStyle.resolve(gui,path.substring("menus.".length()),id).getConfigurationSection("click-sound");
        if(selected==null){plugin.sounds().playButtonClick(player);return;}
        plugin.sounds().playConfigured(player,selected);
    }
    static Map<String,String> values(McAI plugin,Player player,String menu,Entry entry,int page,int pages) {
        var result=new LinkedHashMap<String,String>();
        result.put("name",render(plugin,player,entry.label()));result.put("description",String.join("\n",entry.lore()));
        result.put("page",Integer.toString(page+1));result.put("pages",Integer.toString(pages));
        result.put("points",Integer.toString(plugin.economyManager.getRemainingPoints(player)));
        var session=plugin.activeSessionIds.get(player.getUniqueId());result.put("session",session==null?"—":session.toString());
        if(menu.startsWith("options-")) {
            var option=plugin.runtime.options.get(menu.substring(8)+"/"+entry.id());
            if(option!=null){result.put("cost",Integer.toString(option.cost()));result.put("thinking",option.state());result.put("display",option.display());result.put("model",option.model());}
        }
        return result;
    }
    static void show(McAI plugin,Player player,String menu,String fallback,List<Entry> entries,int requested,Runnable back) {
        show(plugin,player,menu,fallback,"",entries,requested,back);
    }
    record Pagination(int page,int pages) {}
    static void show(McAI plugin,Player player,String menu,String fallback,String content,List<Entry> entries,int requested,Runnable back) {
        show(plugin,player,menu,fallback,content,entries,requested,back,null);
    }
    static void show(McAI plugin,Player player,String menu,String fallback,String content,List<Entry> entries,int requested,Runnable back,Pagination pagination) {
        var config=plugin.runtime;long version=config.version;Object token=new Object();plugin.sessionViews.put(player.getUniqueId(),token);
        boolean bedrock=plugin.isBedrockPlayer(player);var gui=bedrock?config.bedrockGui:config.javaGui;
        var pinned=new ArrayList<Entry>();
        var contentEntries=new ArrayList<Entry>();
        for(var entry:entries) {
            if(menu.startsWith("sessions-")&&Set.of("previous","next","back","gui-new-session-btn","gui-session-clear-all").contains(entry.id()))pinned.add(entry);
            else contentEntries.add(entry);
        }
        var order=gui.getStringList("menus."+menu+".button-order");
        if(!order.isEmpty())contentEntries.sort(java.util.Comparator.comparingInt(e->{int index=order.indexOf(e.id());return index<0?Integer.MAX_VALUE:index;}));
        entries=List.copyOf(contentEntries);
        var allEntries=new ArrayList<Entry>(entries);allEntries.addAll(pinned);
        final List<Entry> pageEntries=List.copyOf(allEntries);
        String path="menus."+menu;var menuStyle=MenuStyle.resolve(gui,menu,"");int size=menuStyle.getInt("page-size",bedrock?8:28);if(size==0)size=Math.max(1,entries.size());
        // Session rows have already been paged by the repository/message view.
        if (menu.startsWith("sessions-")) size = Math.max(1, entries.size());
        size=Math.max(1,Math.min(bedrock?Integer.MAX_VALUE:28,size));
        int minRows=menuStyle.getInt("min-rows",3),maxRows=menuStyle.getInt("max-rows",6);
        if(!bedrock)size=Math.min(size,(maxRows-2)*7);
        int pages=Math.max(1,Math.ceilDiv(entries.size(),size)),page=Math.clamp(requested,0,pages-1),first=page*size;
        var current=new ArrayList<Entry>(entries.subList(first,Math.min(entries.size(),(int)Math.min(entries.size(),(long)first+size))));
        if(current.isEmpty())current.add(new Entry("empty",menuStyle.getString("empty-text","lang:gui-session-empty"),List.of(),null,Material.GRAY_STAINED_GLASS_PANE));
        if(page>0)current.add(new Entry("previous",gui.getString("navigation.previous.text","lang:gui-session-prev"),List.of(),()->show(plugin,player,menu,fallback,content,pageEntries,page-1,back,pagination)));
        if(page+1<pages)current.add(new Entry("next",gui.getString("navigation.next.text","lang:gui-session-next"),List.of(),()->show(plugin,player,menu,fallback,content,pageEntries,page+1,back,pagination)));
        current.addAll(pinned);
        if(pinned.stream().noneMatch(e->e.id().equals("back")))current.add(new Entry("back",gui.getString("navigation.back.text","lang:gui-session-back"),List.of(),back));
        if(menuStyle.getBoolean("show-close",true))current.add(new Entry("close",gui.getString("navigation.close.text","text:Close"),List.of(),player::closeInventory));
        final int displayPage=pagination==null?page:pagination.page(),displayPages=pagination==null?pages:pagination.pages();
        String title=render(plugin,player,menuStyle.getString("title",fallback)).replace("{page}",""+(displayPage+1)).replace("{pages}",""+displayPages);
        var gate=new MenuActionGate();
        java.util.function.Consumer<Entry> invoke=entry->{
            if(entry.action()==null) {
                if(bedrock&&plugin.sessionViews.remove(player.getUniqueId(),token)&&plugin.runtime.version==version)
                    show(plugin,player,menu,fallback,content,pageEntries,page,back,pagination);
                return;
            }
            if(!plugin.isEnabled()||!player.isOnline()||!player.hasPermission("mcai.use")&&!player.hasPermission("mcai.admin"))return;
            if(plugin.runtime.version!=version){player.sendMessage(plugin.languages().get(player,"configuration-changed"));return;}
            if(plugin.sessionViews.get(player.getUniqueId())!=token)return;
            boolean transaction=Set.of("confirm","clear-confirm-yes").contains(entry.id());
            try {gate.invoke(entry.id(),entry.action(),transaction,()->bedrock?plugin.sessionViews.remove(player.getUniqueId(),token):plugin.sessionViews.get(player.getUniqueId())==token,
                ()->clickSound(plugin,player,gui,path,entry.id()));
                if(transaction&&!bedrock&&plugin.sessionViews.get(player.getUniqueId())==token)
                    show(plugin,player,menu,fallback,content,pageEntries,page,back,pagination);
            } catch(RuntimeException failure) {
                plugin.getLogger().warning("Menu action failed: "+failure.getClass().getSimpleName());
                player.sendMessage(plugin.languages().get(player,"gui-session-load-failed"));
                show(plugin,player,menu,fallback,content,pageEntries,page,back,pagination);
            }
        };
        if(bedrock) {
            var form=SimpleForm.builder().title(title).content(content);
            for(var entry:current) {
                var style=MenuStyle.resolve(gui,menu,entry.id());var values=values(plugin,player,menu,entry,displayPage,displayPages);
                String label=MenuStyle.substitute(render(plugin,player,style.getString("text",entry.label())),values);
                String image=style.getString("image.value","");
                String type=style.getString("image.type","none");
                if(!image.isBlank()&&("path".equals(type)||"url".equals(type)))form.button(label,"path".equals(type)?org.geysermc.cumulus.util.FormImage.Type.PATH:org.geysermc.cumulus.util.FormImage.Type.URL,image);
                else form.button(label);
            }
            form.validResultHandler(result->plugin.schedulerAdapter.runTask(player,()->{int index=result.clickedButtonId();if(index>=0&&index<current.size())invoke.accept(current.get(index));}));
            form.closedOrInvalidResultHandler(()->plugin.sessionViews.remove(player.getUniqueId(),token));plugin.getFloodgateApi().sendForm(player.getUniqueId(),form.build());
        } else {
            var layout=MenuLayout.layout(Math.max(1,entries.size()),page,minRows,maxRows,size);int rows=layout.rows();
            var holder=new Holder();holder.token=token;holder.inventory=Bukkit.createInventory(holder,rows*9,title);
            int contentCount=Math.min(size,entries.size()-first);
            if(entries.isEmpty())contentCount=1;
            for(int i=0;i<current.size();i++) {
                var entry=current.get(i);int slot;
                if(i<contentCount)slot=layout.contentSlots().get(i);
                else {
                    int count=current.size()-contentCount;
                    var navigation=MenuLayout.navigation(rows,count);
                    slot=navigation.get(i-contentCount);
                }
                var style=MenuStyle.resolve(gui,menu,entry.id());var values=values(plugin,player,menu,entry,displayPage,displayPages);
                Material material=Material.matchMaterial(style.getString("material",entry.material().name()));if(material==null)material=Material.PAPER;
                var item=new ItemStack(material,Math.clamp(style.getInt("amount",1),1,64));var meta=item.getItemMeta();
                meta.setDisplayName(MenuStyle.substitute(render(plugin,player,style.getString("name",entry.label())),values));
                var lore=style.contains("lore")?style.getStringList("lore"):entry.lore();
                meta.setLore(MenuStyle.lines(lore.stream().map(line->render(plugin,player,line)).toList(),values));
                if(style.contains("custom-model-data"))meta.setCustomModelData(style.getInt("custom-model-data"));
                meta.setEnchantmentGlintOverride(style.getBoolean("glow",false));item.setItemMeta(meta);
                holder.inventory.setItem(slot,item);if(entry.action()!=null)holder.actions.put(slot,()->invoke.accept(entry));
            }
            if(menuStyle.getBoolean("decoration.enabled",false)) {
                var material=Material.matchMaterial(menuStyle.getString("decoration.material","GRAY_STAINED_GLASS_PANE"));
                var decoration=new ItemStack(material);var meta=decoration.getItemMeta();meta.setDisplayName(render(plugin,player,menuStyle.getString("decoration.name","text: ")));decoration.setItemMeta(meta);
                for(int slot=0;slot<rows*9;slot++)if(holder.inventory.getItem(slot)==null&&(slot<9||slot>=rows*9-9||slot%9==0||slot%9==8))holder.inventory.setItem(slot,decoration);
            }
            player.openInventory(holder.inventory);
        }
    }
}
