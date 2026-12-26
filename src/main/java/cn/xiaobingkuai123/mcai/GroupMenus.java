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
    record Entry(String id,String label,List<String> lore,Runnable action,Material material,java.util.function.IntConsumer fromPage) {
        Entry(String id,String label,List<String> lore,Runnable action,Material material){this(id,label,lore,action,material,null);}
        Entry(String id,String label,List<String> lore,Runnable action){this(id,label,lore,action,Material.PAPER);}
        static Entry fromPage(String id,String label,List<String> lore,java.util.function.IntConsumer action) {
            return new Entry(id,label,lore,null,Material.PAPER,action);
        }
        Runnable actionAt(int page) {return fromPage==null?action:()->fromPage.accept(page);}
    }
    static final class Holder implements InventoryHolder {
        Object token;
        Inventory inventory;
        final Map<Integer,Runnable> actions=new HashMap<>();
        @Override public Inventory getInventory(){return inventory;}
    }
    static void main(McAI plugin,Player player) {
        boolean bedrock=plugin.shouldUseBedrockGui(player);
        if(!bedrock)plugin.sounds().playMenuOpen(player);
        main(plugin,player,0,bedrock);
    }
    static void main(McAI plugin,Player player,int page,boolean bedrock) {
        if (!player.hasPermission("mcai.use")) { mainWithNumber(plugin, player, "—",page,bedrock); return; }
        long version = plugin.runtime.version;
        Object token = new Object();
        plugin.sessionViews.put(player.getUniqueId(), token);
        plugin.sessions.getActiveConversation(ConversationOwner.player(player.getUniqueId())).whenComplete((ref, error) -> {
            if (!plugin.isEnabled()) return;
            plugin.schedulerAdapter.runTask(player, () -> {
                if (!player.isOnline() || plugin.runtime.version != version || plugin.sessionViews.get(player.getUniqueId()) != token) return;
                mainWithNumber(plugin, player, error == null ? "#" + ref.sessionNo() : "—",page,bedrock);
            });
        });
    }
    private static void mainWithNumber(McAI plugin,Player player,String sessionNumber,int requested,boolean bedrock) {
        var entries=new ArrayList<Entry>();
        if(player.hasPermission("mcai.use")) {
            var gui=bedrock?plugin.runtime.bedrockGui:plugin.runtime.javaGui;
            if(gui.getBoolean("menus.main.direct-groups",false)) {
                var generation=plugin.runtime;var plan=generation.plan(player::hasPermission);
                for(var group:generation.groups.values())if(group.options().values().stream().anyMatch(o->generation.accessible(plan,o)))
                    entries.add(Entry.fromPage(group.id(),group.name(),group.description(),page->options(plugin,player,group.id(),0,bedrock,()->main(plugin,player,page,bedrock))));
            } else entries.add(Entry.fromPage("chat","lang:gui-normal-btn",List.of(),page->groups(plugin,player,0,bedrock,()->main(plugin,player,page,bedrock))));
            entries.add(Entry.fromPage("sessions","lang:gui-sessions-btn",List.of(),page->new SessionMenus(plugin,player,ConversationOwner.player(player.getUniqueId()),bedrock,()->main(plugin,player,page,bedrock)).list(0)));
            if(plugin.economyManager.sessionAllowed(player,"new"))entries.add(Entry.fromPage("new-session","lang:gui-new-session-btn",List.of(),page->new SessionMenus(plugin,player,ConversationOwner.player(player.getUniqueId()),bedrock,()->main(plugin,player,page,bedrock)).create()));
            if(plugin.economyManager.isPointPurchaseAvailable()&&plugin.economyManager.plan(player).values().getBoolean("purchase.enabled",true)) entries.add(Entry.fromPage("buy","lang:gui-buy-btn",List.of(),page->PurchaseMenus.open(plugin,player,0,bedrock,()->main(plugin,player,page,bedrock))));
        }
        if(player.hasPermission("mcai.admin"))entries.add(Entry.fromPage("server","lang:gui-session-server-management",List.of(),page->new SessionMenus(plugin,player,ConversationOwner.publicAi(),bedrock,()->main(plugin,player,page,bedrock)).server()));
        show(plugin,player,"main","lang:gui-main-title","",entries,requested,null,null,sessionNumber,bedrock);
    }
    static void groups(McAI plugin,Player player,int page) {
        boolean bedrock=plugin.shouldUseBedrockGui(player);
        groups(plugin,player,page,bedrock,()->main(plugin,player,0,bedrock));
    }
    private static void groups(McAI plugin,Player player,int page,boolean bedrock,Runnable back) {
        var config=plugin.runtime;var plan=config.plan(player::hasPermission);var entries=new ArrayList<Entry>();
        for(var group:config.groups.values())if(group.options().values().stream().anyMatch(o->config.accessible(plan,o)))entries.add(Entry.fromPage(group.id(),group.name(),group.description(),source->options(plugin,player,group.id(),0,bedrock,()->groups(plugin,player,source,bedrock,back))));
        show(plugin,player,"groups","lang:gui-normal-btn","",entries,page,back,bedrock);
    }
    static void options(McAI plugin,Player player,String id,int page) {
        boolean bedrock=plugin.shouldUseBedrockGui(player);
        options(plugin,player,id,page,bedrock,()->groups(plugin,player,0,bedrock,()->main(plugin,player,0,bedrock)));
    }
    private static void options(McAI plugin,Player player,String id,int page,boolean bedrock,Runnable back) {
        var config=plugin.runtime;var group=config.groups.get(id);if(group==null)return;
        var plan=config.plan(player::hasPermission);var entries=new ArrayList<Entry>();
        for(var option:group.options().values())if(config.accessible(plan,option)) {
            var lore=new ArrayList<>(option.description());
            entries.add(Entry.fromPage(option.id(),option.name(),lore,source->input(plugin,player,option.key(),config.version,()->options(plugin,player,id,source,bedrock,back))));
        }
        show(plugin,player,"options-"+id,group.name(),"",entries,page,back,bedrock);
    }
    static void input(McAI plugin,Player player,String key,long version) {
        input(plugin,player,key,version,()->groups(plugin,player,0));
    }
    private static void input(McAI plugin,Player player,String key,long version,Runnable back) {
        var config=plugin.runtime;
        if(!player.hasPermission("mcai.use")||config.version!=version||!config.accessible(config.plan(player::hasPermission),config.options.get(key))) {back.run();return;}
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
    static void clickSound(McAI plugin,Player player,MenuPresentationCache cache,String menu,String id) {
        var selected=cache.style(menu,id).getConfigurationSection("click-sound");
        if(selected==null){plugin.sounds().playButtonClick(player);return;}
        plugin.sounds().playConfigured(player,selected);
    }
    static java.util.function.Function<String,String> values(McAI plugin,Player player,RuntimeConfiguration config,String menu,Entry entry,int page,int pages,java.util.function.Function<String,String> render,Map<String,String> opening) {
        return key->switch(key) {
            case "name" -> render.apply(entry.label());
            case "description" -> String.join("\n",entry.lore());
            case "page" -> Integer.toString(page+1);
            case "pages" -> Integer.toString(pages);
            case "points" -> opening.computeIfAbsent(key,ignored->Integer.toString(plugin.economyManager.getRemainingPoints(player)));
            case "session" -> opening.getOrDefault(key,"—");
            default -> {
                var option=menu.startsWith("options-")?config.options.get(menu.substring(8)+"/"+entry.id()):null;
                yield option==null?"{"+key+"}":switch(key) {
                    case "cost" -> Integer.toString(option.cost());case "thinking" -> option.state();
                    case "display" -> option.display();case "model" -> option.model();default -> "{"+key+"}";
                };
            }
        };
    }
    static void show(McAI plugin,Player player,String menu,String fallback,List<Entry> entries,int requested,Runnable back) {
        show(plugin,player,menu,fallback,"",entries,requested,back);
    }
    record Pagination(int page,int pages) {}
    static void show(McAI plugin,Player player,String menu,String fallback,String content,List<Entry> entries,int requested,Runnable back) {
        show(plugin,player,menu,fallback,content,entries,requested,back,plugin.shouldUseBedrockGui(player));
    }
    static void show(McAI plugin,Player player,String menu,String fallback,String content,List<Entry> entries,int requested,Runnable back,boolean bedrock) {
        show(plugin,player,menu,fallback,content,entries,requested,back,null,bedrock);
    }
    static void show(McAI plugin,Player player,String menu,String fallback,String content,List<Entry> entries,int requested,Runnable back,Pagination pagination,boolean bedrock) {
        show(plugin,player,menu,fallback,content,entries,requested,back,pagination,null,bedrock);
    }
    record MenuPage(List<Entry> content,List<Entry> fixed,List<Entry> pinned,Pagination display,Pagination internal) {
        MenuPage {
            content=List.copyOf(content);
            fixed=List.copyOf(fixed);
            pinned=List.copyOf(pinned);
        }
    }
    static boolean showBack(Runnable back,List<Entry> pinned) {
        return back!=null&&pinned.stream().noneMatch(e->e.id().equals("back"));
    }

    static MenuPage preparePage(String menu,List<Entry> entries,List<String> order,int requested,
                                Pagination pagination,ChestLayout chest,int size,Entry empty) {
        var pinned=new ArrayList<Entry>();
        var contentEntries=new ArrayList<Entry>();
        for(var entry:entries) {
            if(menu.startsWith("sessions-")&&Set.of("previous","next","back","gui-new-session-btn","gui-session-clear-all").contains(entry.id()))pinned.add(entry);
            else contentEntries.add(entry);
        }
        if(!order.isEmpty())contentEntries.sort(java.util.Comparator.comparingInt(e->{int index=order.indexOf(e.id());return index<0?Integer.MAX_VALUE:index;}));
        boolean external=pagination!=null&&(pagination.pages()>1||menu.equals("sessions-list")||menu.equals("sessions-messages"));
        var fixed=new ArrayList<Entry>();
        // Dynamic rows stay in the supplied page; a volume's book is a fixed-capable action.
        if(chest!=null&&(!external||menu.equals("sessions-book-volumes"))) {
            var remaining=new HashSet<>(chest.fixed().keySet());
            remaining.removeAll(Set.of("previous","next","back","close"));
            contentEntries.removeIf(entry->{
                if(!remaining.remove(entry.id()))return false;
                fixed.add(entry);return true;
            });
        }
        var internal=new Pagination(0,1);
        boolean fixedOnly=chest!=null&&chest.capacity()==0;
        if(fixedOnly&&!contentEntries.isEmpty())
            throw new IllegalArgumentException(menu+": no automatic slots for button "+contentEntries.getFirst().id());
        if(!external&&!fixedOnly) {
            if(size<=0||chest==null&&pagination!=null)size=Math.max(1,contentEntries.size());
            int pages=Math.max(1,Math.ceilDiv(contentEntries.size(),size)),page=Math.clamp(requested,0,pages-1),first=page*size;
            internal=new Pagination(page,pages);
            contentEntries=new ArrayList<>(contentEntries.subList(first,(int)Math.min(contentEntries.size(),(long)first+size)));
        }
        if(!fixedOnly&&contentEntries.isEmpty()&&fixed.isEmpty())contentEntries.add(empty);
        return new MenuPage(contentEntries,fixed,pinned,external?pagination:internal,internal);
    }

    private static void show(McAI plugin,Player player,String menu,String fallback,String content,List<Entry> entries,int requested,Runnable back,Pagination pagination,String sessionNumber,boolean bedrock) {
        var config=plugin.runtime;long version=config.version;Object token=new Object();plugin.sessionViews.put(player.getUniqueId(),token);

        var gui=bedrock?config.bedrockGui:config.javaGui;
        var chest=bedrock?null:config.layout(menu);
        var cache=bedrock?config.bedrockMenus:config.javaMenus;
        String language=config.languages.templateLanguage(player);
        var messages=config.languages.forRecipient(player);
        java.util.function.Function<String,String> render=value->cache.text(value,language,
            raw->raw.startsWith("lang:")?messages.get(raw.substring(5)):raw.startsWith("text:")?raw.substring(5):raw);
        var opening=new HashMap<String,String>();
        if(sessionNumber!=null)opening.put("session",sessionNumber);
        final List<Entry> pageEntries=List.copyOf(entries);
        var menuStyle=cache.style(menu,"");
        var prepared=preparePage(menu,pageEntries,gui.getStringList("menus."+menu+".button-order"),requested,pagination,chest,
            bedrock?menuStyle.getInt("page-size",8):chest.capacity(),
            new Entry("empty",menuStyle.getString("empty-text","lang:gui-session-empty"),List.of(),null,Material.GRAY_STAINED_GLASS_PANE));
        int page=prepared.internal().page(),pages=prepared.internal().pages();
        var pinned=prepared.pinned();
        var current=new ArrayList<>(prepared.content());
        int contentCount=current.size();
        current.addAll(prepared.fixed());
        if(page>0)current.add(new Entry("previous",gui.getString("navigation.previous.text","lang:gui-session-prev"),List.of(),()->show(plugin,player,menu,fallback,content,pageEntries,page-1,back,pagination,sessionNumber,bedrock)));
        if(page+1<pages)current.add(new Entry("next",gui.getString("navigation.next.text","lang:gui-session-next"),List.of(),()->show(plugin,player,menu,fallback,content,pageEntries,page+1,back,pagination,sessionNumber,bedrock)));
        current.addAll(pinned);
        if(showBack(back,pinned))current.add(new Entry("back",gui.getString("navigation.back.text","lang:gui-session-back"),List.of(),back));
        if(menuStyle.getBoolean("show-close",true))current.add(new Entry("close",gui.getString("navigation.close.text","text:Close"),List.of(),player::closeInventory));
        final int displayPage=prepared.display().page(),displayPages=prepared.display().pages();
        String title=render.apply(menuStyle.getString("title",fallback)).replace("{page}",""+(displayPage+1)).replace("{pages}",""+displayPages);
        var gate=new MenuActionGate();
        java.util.function.Consumer<Entry> invoke=entry->{
            Runnable action=entry.actionAt(displayPage);
            if(action==null) {
                if(bedrock&&plugin.sessionViews.remove(player.getUniqueId(),token)&&plugin.runtime.version==version)
                    show(plugin,player,menu,fallback,content,pageEntries,page,back,pagination,sessionNumber,bedrock);
                return;
            }
            if(!plugin.isEnabled()||!player.isOnline()||!player.hasPermission("mcai.use")&&!player.hasPermission("mcai.admin"))return;
            if(plugin.runtime.version!=version){player.sendMessage(plugin.languages().get(player,"configuration-changed"));return;}
            if(plugin.sessionViews.get(player.getUniqueId())!=token)return;
            boolean transaction=Set.of("confirm","clear-confirm-yes").contains(entry.id());
            try {gate.invoke(entry.id(),action,transaction,()->bedrock?plugin.sessionViews.remove(player.getUniqueId(),token):plugin.sessionViews.get(player.getUniqueId())==token,
                ()->clickSound(plugin,player,cache,menu,entry.id()));
                if(transaction&&!bedrock&&plugin.sessionViews.get(player.getUniqueId())==token)
                    show(plugin,player,menu,fallback,content,pageEntries,page,back,pagination,sessionNumber,bedrock);
            } catch(RuntimeException failure) {
                plugin.getLogger().warning("Menu action failed: "+failure.getClass().getSimpleName());
                player.sendMessage(plugin.languages().get(player,"gui-session-load-failed"));
                show(plugin,player,menu,fallback,content,pageEntries,page,back,pagination,sessionNumber,bedrock);
            }
        };
        if(bedrock) {
            var form=SimpleForm.builder().title(title).content(content);
            for(var entry:current) {
                var style=cache.style(menu,entry.id());var values=values(plugin,player,config,menu,entry,displayPage,displayPages,render,opening);
                var display=cache.display(menu,entry.id(),language,style,render);
                String label=MenuPresentationCache.substitute(display.label()==null?render.apply(entry.label()):display.label(),values);
                String image=display.image();
                String type=display.imageType();
                if(!image.isBlank()&&("path".equals(type)||"url".equals(type)))form.button(label,"path".equals(type)?org.geysermc.cumulus.util.FormImage.Type.PATH:org.geysermc.cumulus.util.FormImage.Type.URL,image);
                else form.button(label);
            }
            form.validResultHandler(result->plugin.schedulerAdapter.runTask(player,()->{int index=result.clickedButtonId();if(index>=0&&index<current.size())invoke.accept(current.get(index));}));
            form.closedOrInvalidResultHandler(()->plugin.sessionViews.remove(player.getUniqueId(),token));plugin.getFloodgateApi().sendForm(player.getUniqueId(),form.build());
        } else {
            var layout=chest.page(contentCount,displayPages>1,current.subList(contentCount,current.size()).stream().map(Entry::id).toList());
            int rows=layout.rows();
            var holder=new Holder();holder.token=token;holder.inventory=Bukkit.createInventory(holder,rows*9,title);
            for(int i=0;i<current.size();i++) {
                var entry=current.get(i);int slot=layout.slots().get(i);
                var style=cache.style(menu,entry.id());var values=values(plugin,player,config,menu,entry,displayPage,displayPages,render,opening);
                var display=cache.display(menu,entry.id(),language,style,render);
                var item=cache.item(menu,entry.id(),language,entry.material(),style,display);
                // Entry fallback text is always current, even when it contains no placeholders.
                String name=display.name()==null?render.apply(entry.label()):display.name();
                var lore=display.lore()==null?entry.lore().stream().map(render).toList():display.lore();
                String finalName=MenuPresentationCache.substitute(name,values);
                var finalLore=MenuStyle.lines(lore,values);
                if(display.name()==null||display.lore()==null||!name.equals(finalName)||!lore.equals(finalLore)) {
                    var meta=item.getItemMeta();meta.setDisplayName(finalName);meta.setLore(finalLore);item.setItemMeta(meta);
                }
                holder.inventory.setItem(slot,item);if(entry.action()!=null||entry.fromPage()!=null)holder.actions.put(slot,()->invoke.accept(entry));
            }
            if(menuStyle.getBoolean("decoration.enabled",false)) {
                var decoration=cache.decoration(menu,language,menuStyle,render);
                for(int slot=0;slot<rows*9;slot++)if(holder.inventory.getItem(slot)==null&&(slot<9||slot>=rows*9-9||slot%9==0||slot%9==8))holder.inventory.setItem(slot,decoration.clone());
            }
            player.openInventory(holder.inventory);
        }
    }
}
