package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.ConfigurationSection;
import java.util.*;

/** No Floodgate classes in the configuration or decision logic. */
record GuiSelection(boolean enabled, Strategy strategy, Set<String> inputs, Set<String> devices, boolean javaFallback) {
    enum Strategy { INPUT, DEVICE, ANY, ALL, PREFER_INPUT }
    private static final Set<String> INPUTS=Set.of("KEYBOARD_MOUSE","TOUCH","CONTROLLER","VR");
    private static final Set<String> DEVICES=Set.of("WINDOWS","ANDROID","IOS","OSX","AMAZON","GEARVR","HOLOLENS","DEDICATED","TVOS","PS4","NX","XBOX","WINDOWS_PHONE");
    private static final String ROOT="gui-selection.";

    static GuiSelection parse(ConfigurationSection gui) {
        if(gui.contains("gui-selection")&&!gui.isConfigurationSection("gui-selection"))
            throw RuntimeConfiguration.error("gui/bedrock.yml:gui-selection","expected mapping");
        Object enabled=gui.get(ROOT+"enabled",false);
        if(!(enabled instanceof Boolean flag))throw invalid("enabled","expected boolean");
        Object raw=gui.get(ROOT+"strategy","PREFER_INPUT");
        Strategy strategy;
        try { strategy=Strategy.valueOf(raw instanceof String value?value:""); }
        catch(IllegalArgumentException ex){throw invalid("strategy","expected "+Arrays.toString(Strategy.values()));}
        Object fallback=gui.get(ROOT+"fallback","BEDROCK");
        if(!Set.of("JAVA","BEDROCK").contains(fallback))throw invalid("fallback","expected JAVA or BEDROCK");
        return new GuiSelection(flag,strategy,
            list(gui,"input-modes",INPUTS,"KEYBOARD_MOUSE"),list(gui,"device-os",DEVICES,"WINDOWS"),fallback.equals("JAVA"));
    }
    private static Set<String> list(ConfigurationSection gui,String key,Set<String> valid,String fallback) {
        if(!gui.contains(ROOT+key))return Set.of(fallback);
        if(!(gui.get(ROOT+key) instanceof List<?> values)||values.stream().anyMatch(v->!(v instanceof String)||!valid.contains(v)))
            throw invalid(key,"expected list of "+valid);
        return Set.copyOf(gui.getStringList(ROOT+key));
    }
    private static IllegalArgumentException invalid(String key,String reason) {
        return new IllegalArgumentException("gui/bedrock.yml:"+ROOT+key+": "+reason);
    }
    private static Boolean match(String value,Set<String> known,Set<String> selected) {
        return value==null||!known.contains(value)?null:selected.contains(value);
    }
    boolean useBedrock(boolean bedrock,String input,String device) {
        if(!bedrock||!enabled)return bedrock;
        if("UWP".equals(device)||"WIN32".equals(device))device="WINDOWS";
        if("GOOGLE".equals(device))device="ANDROID";
        Boolean i=match(input,INPUTS,inputs),d=match(device,DEVICES,devices);
        Boolean javaGui=switch(strategy) {
            case INPUT -> i;
            case DEVICE -> d;
            case PREFER_INPUT -> i!=null?i:d;
            case ANY -> Boolean.TRUE.equals(i)||Boolean.TRUE.equals(d)?Boolean.TRUE:(i==null||d==null?null:Boolean.FALSE);
            case ALL -> Boolean.FALSE.equals(i)||Boolean.FALSE.equals(d)?Boolean.FALSE:(i==null||d==null?null:Boolean.TRUE);
        };
        return !(javaGui==null?javaFallback:javaGui);
    }
}
