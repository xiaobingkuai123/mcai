package cn.xiaobingkuai123.mcai;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.inventory.ItemStack;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/** Presentation data owned by one configuration generation. Never stores recipients or actions. */
final class MenuPresentationCache {
    private record Key(String menu, String entry) {}
    private record Localized(Key key, String language, Material material) {}
    record Text(String name, List<String> lore, String label, String imageType, String image) {}
    private final ConfigurationSection gui;
    final boolean enabled;
    private volatile boolean retired;
    private final Set<String> menus = new HashSet<>(), entries = new HashSet<>(), texts = new HashSet<>();
    private final Map<Key, Text> fallbacks = new HashMap<>();
    private final Map<Key, ConfigurationSection> styles = new ConcurrentHashMap<>();
    private final Map<String, Map<String,String>> translations = new ConcurrentHashMap<>();
    private final Map<Localized, ItemStack> items = new ConcurrentHashMap<>();
    private final Map<Localized, Text> displays = new ConcurrentHashMap<>();
    private final Map<String, ItemStack> decorations = new ConcurrentHashMap<>();

    MenuPresentationCache(ConfigurationSection gui) {
        this.gui=gui; enabled=gui.getBoolean("cache.enabled",true);
        var configuredMenus=gui.getConfigurationSection("menus");
        if(configuredMenus!=null)menus.addAll(configuredMenus.getKeys(false));
        entries.addAll(Set.of("", "empty", "previous", "next", "back", "close"));
        collect(gui);
        for(var button:Map.of("chat","gui-normal-btn","sessions","gui-sessions-btn","new-session","gui-new-session-btn","buy","gui-buy-btn","server","gui-session-server-management").entrySet()) {
            String label="lang:"+button.getValue();entries.add(button.getKey());texts.add(label);
            fallbacks.put(new Key("main",button.getKey()),new Text(label,List.of(),label,"none",""));
        }
        var groups=gui.getConfigurationSection("groups");
        if(groups!=null)for(String group:groups.getKeys(false))menus.add("options-"+group);
    }
    void registerGroups(Map<String,RuntimeConfiguration.Group> groups) {
        for(var group:groups.values()) {
            fallbacks.put(new Key("groups",group.id()),new Text(group.name(),group.description(),group.name(),"none",""));
            if(gui.getBoolean("menus.main.direct-groups",false))fallbacks.put(new Key("main",group.id()),new Text(group.name(),group.description(),group.name(),"none",""));
            menus.add("options-"+group.id());entries.add(group.id());texts.add(group.name());texts.addAll(group.description());
            for(var option:group.options().values()){
                entries.add(option.id());texts.add(option.name());texts.addAll(option.description());
                fallbacks.put(new Key("options-"+group.id(),option.id()),new Text(option.name(),option.description(),option.name(),"none",""));
            }
        }
    }
    synchronized void retire() {
        retired=true;styles.clear();translations.clear();items.clear();displays.clear();decorations.clear();
    }
    private void collect(ConfigurationSection section) {
        for(String key:section.getKeys(false)) {
            Object value=section.get(key);
            if(value instanceof ConfigurationSection child){entries.add(key);collect(child);}
            else if(value instanceof String text)texts.add(text);
            else if(value instanceof List<?> list)for(Object line:list)if(line instanceof String text)texts.add(text);
        }
    }
    private boolean cacheable(String menu,String entry) { return enabled&&!retired&&menus.contains(menu); }
    synchronized ConfigurationSection style(String menu,String entry) {
        if(!cacheable(menu,entry))return MenuStyle.resolve(gui,menu,entry);
        return styles.computeIfAbsent(new Key(menu,entries.contains(entry)?entry:""),key->MenuStyle.resolve(gui,key.menu(),key.entry()));
    }
    synchronized String text(String raw,String language,Function<String,String> render) {
        if(!enabled||retired||!texts.contains(raw))return render.apply(raw);
        return translations.computeIfAbsent(language,ignored->new ConcurrentHashMap<>()).computeIfAbsent(raw,render);
    }
    synchronized Text display(String menu,String entry,String language,ConfigurationSection style,Function<String,String> render) {
        Text fallback=fallbacks.get(new Key(menu,entry));
        Supplier<Text> build=()->new Text(style.contains("name")?render.apply(style.getString("name")):fallback==null?null:render.apply(fallback.name()),
            style.contains("lore")?style.getStringList("lore").stream().map(render).toList():fallback==null?null:fallback.lore().stream().map(render).toList(),
            style.contains("text")?render.apply(style.getString("text")):fallback==null?null:render.apply(fallback.label()),
            style.getString("image.type","none"),style.getString("image.value",""));
        if(!cacheable(menu,entry))return build.get();
        return displays.computeIfAbsent(new Localized(new Key(menu,entries.contains(entry)?entry:""),language,Material.AIR),ignored->build.get());
    }
    synchronized ItemStack item(String menu,String entry,String language,Material fallback,ConfigurationSection style,Text text) {
        Supplier<ItemStack> build=()->{
            Material material=Material.matchMaterial(style.getString("material",fallback.name()));
            var item=new ItemStack(material==null?Material.PAPER:material,Math.clamp(style.getInt("amount",1),1,64));
            var meta=item.getItemMeta();
            if(text.name()!=null)meta.setDisplayName(text.name());
            if(text.lore()!=null)meta.setLore(text.lore());
            if(style.contains("custom-model-data"))meta.setCustomModelData(style.getInt("custom-model-data"));
            meta.setEnchantmentGlintOverride(style.getBoolean("glow",false));item.setItemMeta(meta);return item;
        };
        return copyTemplate(items,new Localized(new Key(menu,entries.contains(entry)?entry:""),language,fallback),cacheable(menu,entry),build,ItemStack::clone);
    }
    synchronized ItemStack decoration(String menu,String language,ConfigurationSection style,Function<String,String> render) {
        Supplier<ItemStack> build=()->{
            var material=Material.matchMaterial(style.getString("decoration.material","GRAY_STAINED_GLASS_PANE"));
            var item=new ItemStack(material);var meta=item.getItemMeta();
            meta.setDisplayName(render.apply(style.getString("decoration.name","text: ")));item.setItemMeta(meta);return item;
        };
        return copyTemplate(decorations,menu+"/"+language,enabled&&!retired&&menus.contains(menu),build,ItemStack::clone);
    }
    // The factory's value stays private; callers always receive an independent copy.
    static <K,V> V copyTemplate(Map<K,V> cache,K key,boolean enabled,Supplier<V> build,Function<V,V> copy) {
        return enabled?copy.apply(cache.computeIfAbsent(key,ignored->build.get())):build.get();
    }
    static boolean needs(String text,String placeholder) { return text!=null&&text.contains("{"+placeholder+"}"); }
    static String substitute(String text,Function<String,String> value) {
        String result=text;
        for(String key:List.of("name","description","page","pages","points","session","cost","thinking","display","model"))
            if(needs(result,key))result=result.replace("{"+key+"}",value.apply(key));
        return result;
    }
}
