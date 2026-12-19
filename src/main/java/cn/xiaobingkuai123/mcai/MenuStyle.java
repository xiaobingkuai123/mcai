package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import java.util.*;

/** Resolves presentation only; prices and access always come from business snapshots. */
final class MenuStyle {
    private MenuStyle() {}
    static ConfigurationSection resolve(ConfigurationSection gui,String menu,String entry) {
        var result=new YamlConfiguration();
        merge(gui,"defaults",result);
        String category=menu.startsWith("options-")?"options":menu;
        merge(gui,"menus."+category,result);
        if(!menu.equals(category))merge(gui,"menus."+menu,result);
        merge(gui,"buttons."+entry,result);
        boolean navigation=Set.of("previous","next","back","close").contains(entry);
        if(navigation) {
            // Menu content descriptions do not apply to navigation controls.
            result.set("lore", gui.get("defaults.lore"));
            merge(gui,"buttons."+entry,result);
            merge(gui,"navigation."+entry,result);
        }
        else if(menu.startsWith("options-")) {
            String group=menu.substring("options-".length());
            merge(gui,"groups."+group,result);
            merge(gui,"groups."+group+".options."+entry,result);
        } else if(menu.equals("groups")||menu.equals("main")&&gui.getBoolean("menus.main.direct-groups",false))merge(gui,"groups."+entry,result);
        merge(gui,"menus."+category+".buttons."+entry,result);
        if(!menu.equals(category))merge(gui,"menus."+menu+".buttons."+entry,result);
        return result;
    }
    private static void merge(ConfigurationSection source,String path,ConfigurationSection target) {
        var section=source.getConfigurationSection(path);if(section!=null)RuntimeConfiguration.copy(section,target);
    }
    static String substitute(String text,Map<String,String> values) {
        String result=text;
        for(var value:values.entrySet())result=result.replace("{"+value.getKey()+"}",value.getValue());
        return result;
    }
    static List<String> lines(List<String> template,Map<String,String> values) {
        var result=new ArrayList<String>();
        for(String line:template)result.addAll(Arrays.asList(substitute(line,values).split("\\R",-1)));
        return List.copyOf(result);
    }
}
