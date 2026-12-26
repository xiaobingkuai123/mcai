package cn.xiaobingkuai123.mcai;

import java.util.*;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import static cn.xiaobingkuai123.mcai.ChestLayout.*;

/** Validated at snapshot construction, including inherited and legacy fields. */
final class ChestConfig {
    private static final String FILE="gui/java.yml:";
    private static final Set<String> NAV=Set.of("previous","next","back","close");
    private static final Map<String,Set<String>> BUTTONS=Map.ofEntries(
        Map.entry("main",Set.of("chat","sessions","new-session","buy","server")),
        Map.entry("sessions-list",Set.of("gui-new-session-btn","gui-session-clear-all")),
        Map.entry("sessions-detail",Set.of("information","gui-session-continue","gui-session-view","gui-session-rename","gui-session-delete")),
        Map.entry("sessions-server",Set.of("gui-session-public-ai","gui-session-console")),
        Map.entry("sessions-delete-confirm",Set.of("clear-confirm-yes","clear-confirm-no")),
        Map.entry("sessions-clear-confirm",Set.of("clear-confirm-yes","clear-confirm-no")),
        Map.entry("sessions-book-volumes",Set.of("session-entry")),
        Map.entry("public-decision",Set.of("confirm","cancel")),
        Map.entry("clear-confirm",Set.of("confirm","cancel")),
        Map.entry("round-limit",Set.of("new","cancel")),
        Map.entry("purchase",Set.of("balance","custom")),
        Map.entry("purchase-confirm",Set.of("confirm","cancel")));
    private final ConfigurationSection style;
    private final String path;
    private ChestConfig(ConfigurationSection style,String path){this.style=style;this.path=path;}

    static Map<String,ChestLayout> load(ConfigurationSection gui) {return load(gui,new YamlConfiguration(),List.of());}
    static Map<String,ChestLayout> load(ConfigurationSection gui,ConfigurationSection groups) {return load(gui,groups,List.of());}
    static Map<String,ChestLayout> load(ConfigurationSection gui,ConfigurationSection groups,List<RuntimeConfiguration.Plan> plans) {
        var layouts=new HashMap<String,ChestLayout>();
        var names=new TreeSet<>(gui.getConfigurationSection("menus").getKeys(false));
        names.addAll(BUTTONS.keySet());
        names.addAll(List.of("", "groups", "options", "sessions-messages", "sessions-message-part"));
        var options=new HashSet<String>();
        for(String group:groups.getKeys(false)) {
            names.add("options-"+group);
            var section=groups.getConfigurationSection(group+".options");
            if(section!=null)options.addAll(section.getKeys(false));
        }
        var quantities=new HashSet<String>();
        for(var plan:plans) {
            int min=plan.values().getInt("purchase.min",1),max=plan.values().getInt("purchase.max",100);
            for(int amount:new int[]{min,5,10,max})if(amount>=min&&amount<=max)quantities.add("quantity-"+amount);
        }
        var global=new HashSet<>(options);
        global.addAll(groups.getKeys(false));
        BUTTONS.values().forEach(global::addAll);
        global.addAll(NAV);
        global.addAll(quantities);
        validateSource(gui,"defaults",global);
        for(String name:names)if(!name.isEmpty()) {
            var ids=ids(name,groups,options);
            if(name.equals("purchase"))ids.addAll(quantities);
            validateSource(gui,"menus."+name,ids);
            var merged=new YamlConfiguration();
            for(String source:name.startsWith("options-")?List.of("defaults","menus.options","menus."+name):List.of("defaults","menus."+name)) {
                var section=gui.getConfigurationSection(source);
                if(section==null)continue;
                for(String bound:List.of("min","max"))if(section.contains(bound+"-rows"))
                    merged.set("layout.rows."+bound,section.get(bound+"-rows"));
                RuntimeConfiguration.copy(section,merged);
            }
            var slots=merged.getConfigurationSection("layout.fixed-slots");
            if(slots!=null)for(String id:slots.getKeys(false))if(!ids.contains(id))slots.set(id,null);
            ids.removeAll(NAV);
            // These buttons are already pinned controls, not automatic content.
            if(name.equals("sessions-list"))ids.clear();
            layouts.put(name,new ChestConfig(merged,"menus."+name).parse(name,ids));
        }
        var fallback=new YamlConfiguration();
        var defaults=gui.getConfigurationSection("defaults");
        if(defaults!=null) {
            RuntimeConfiguration.copy(defaults,fallback);
            for(String bound:List.of("min","max"))if(defaults.contains(bound+"-rows")&&!fallback.contains("layout.rows."+bound))
                fallback.set("layout.rows."+bound,defaults.get(bound+"-rows"));
        }
        fallback.set("layout.fixed-slots",null);
        layouts.put("",new ChestConfig(fallback,"defaults").parse("",Set.of()));
        return Map.copyOf(layouts);
    }
    private static Set<String> ids(String name,ConfigurationSection groups,Set<String> options) {
        var ids=new HashSet<>(NAV);
        ids.addAll(BUTTONS.getOrDefault(name,Set.of()));
        if(name.equals("main")||name.equals("groups"))ids.addAll(groups.getKeys(false));
        if(name.equals("options"))ids.addAll(options);
        if(name.startsWith("options-")) {
            var section=groups.getConfigurationSection(name.substring(8)+".options");
            if(section!=null)ids.addAll(section.getKeys(false));
        }
        return ids;
    }
    private static void validateSource(ConfigurationSection gui,String path,Set<String> ids) {
        var style=gui.getConfigurationSection(path);
        if(style==null)return;
        var config=new ChestConfig(style,path);
        for(String key:List.of("layout","layout.rows","layout.alignment","layout.spacing","layout.padding","layout.fixed-slots"))
            if(style.contains(key)&&!style.isConfigurationSection(key))throw config.invalid(key,"expected mapping");
        config.settings();
        for(String key:List.of("min-rows","max-rows"))config.numberAt(key,3,1,6);
        var slots=style.getConfigurationSection("layout.fixed-slots");
        if(slots!=null)for(String id:slots.getKeys(false)) {
            String key="layout.fixed-slots."+id;
            if(!ids.contains(id))throw config.invalid(key,"unknown button ID; expected an existing button for this scope");
            config.numberAt(key,0,0,53);
        }
    }
    private ChestLayout parse(String name,Set<String> contentIds) {
        int min=number("rows.min",3,1,6),max=number("rows.max",6,1,6);
        if(min>max)throw invalid("layout.rows.min","expected value no greater than layout.rows.max");
        var slots=new HashMap<String,Integer>();
        var section=style.getConfigurationSection("layout.fixed-slots");
        if(section!=null)for(String id:section.getKeys(false))slots.put(id,number("fixed-slots."+id,0,0,53));
        var controls=new HashSet<>(List.of("previous","next","back"));
        if(name.equals("main"))controls.remove("back");
        if(style.getBoolean("show-close",true))controls.add("close");
        if(name.equals("sessions-list"))controls.addAll(BUTTONS.get(name));
        controls.removeAll(slots.keySet());
        try {
            var layout=settings().compile(slots,controls.size());
            // Unknown/dynamic content must retain automatic capacity.
            if(layout.capacity()==0&&(contentIds.isEmpty()||!slots.keySet().containsAll(contentIds)))
                throw new IllegalArgumentException("rows/padding/fixed-slots: no room for automatic content; all content buttons must be fixed");
            return layout;
        }
        catch(IllegalArgumentException ex){throw invalid("layout",ex.getMessage());}
    }
    private Settings settings() {
        boolean legacy=!style.contains("layout.order")&&!style.contains("layout.alignment")&&!style.contains("layout.spacing")
            &&!style.contains("layout.padding")&&!style.contains("layout.fixed-slots")&&!style.contains("layout.rows.mode");
        int min=number("rows.min",3,1,6),max=number("rows.max",6,1,6),fixed=number("rows.fixed",5,1,6);
        if(choice("rows.mode",Mode.AUTO)==Mode.FIXED)min=max=fixed;
        return new Settings(min,max,numberAt("page-size",28,1,Integer.MAX_VALUE),
            number("padding.left",1,0,8),number("padding.right",1,0,8),number("padding.top",1,0,5),number("padding.bottom",1,0,5),
            Math.min(number("spacing.horizontal",0,0,Integer.MAX_VALUE),9)+1,Math.min(number("spacing.vertical",0,0,Integer.MAX_VALUE),6)+1,
            choice("order",Order.ROW),choice("alignment.horizontal",legacy?Horizontal.CENTER:Horizontal.LEFT),
            choice("alignment.vertical",Vertical.TOP),flag("alignment.align-incomplete-lines",true),flag("stable-page-height",!legacy),legacy);
    }
    private enum Mode { AUTO, FIXED }
    private IllegalArgumentException invalid(String key,String reason){return RuntimeConfiguration.error(FILE+path+"."+key,reason);}
    private int number(String key,int fallback,int min,int max){return numberAt("layout."+key,fallback,min,max);}
    private int numberAt(String key,int fallback,int min,int max) {
        Object raw=style.get(key,fallback);
        if(!(raw instanceof Integer n)||n<min||n>max)throw invalid(key,"expected integer "+min+".."+max);
        return n;
    }
    private boolean flag(String key,boolean fallback) {
        if(style.get("layout."+key,fallback) instanceof Boolean b)return b;
        throw invalid("layout."+key,"expected boolean");
    }
    private <E extends Enum<E>> E choice(String key,E fallback) {
        Object raw=style.get("layout."+key,fallback.name());
        try{return Enum.valueOf(fallback.getDeclaringClass(),raw instanceof String value?value:"");}
        catch(IllegalArgumentException ex){throw invalid("layout."+key,"expected "+Arrays.toString(fallback.getDeclaringClass().getEnumConstants()));}
    }
}
