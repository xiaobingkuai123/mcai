package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class GuiSelectionTest {
    @Test void reloadAndDevices() {
        var gui=new YamlConfiguration();
        var old=GuiSelection.parse(gui);
        gui.set("gui-selection.enabled",true);
        var policy=GuiSelection.parse(gui);
        assertTrue(old.useBedrock(true,"KEYBOARD_MOUSE","UWP"));
        assertFalse(policy.useBedrock(false,null,null));
        for(String os:new String[]{"UWP","WIN32","IOS","GOOGLE","XBOX","NX","PS4",null}) {
            assertFalse(policy.useBedrock(true,"KEYBOARD_MOUSE",os));
            assertTrue(policy.useBedrock(true,"CONTROLLER",os));
            assertTrue(policy.useBedrock(true,"TOUCH",os));
        }
        assertFalse(policy.useBedrock(true,"UNKNOWN","UWP"));
        assertTrue(policy.useBedrock(true,null,null));
        gui.set("gui-selection.strategy","INVALID");
        assertThrows(IllegalArgumentException.class,()->GuiSelection.parse(gui));
    }
    @Test void rejectsScalarsAndMappingsOfTheWrongType() {
        var bad=java.util.Map.of("enabled","true","strategy",java.util.List.of("INPUT"),
            "fallback",false,"input-modes","TOUCH","device-os",java.util.List.of("typo"));
        bad.forEach((key,value)->{
            var yaml=new YamlConfiguration();yaml.set("gui-selection."+key,value);
            assertTrue(assertThrows(IllegalArgumentException.class,()->GuiSelection.parse(yaml)).getMessage()
                .contains("gui/bedrock.yml:gui-selection."+key+":"));
        });
    }
    @Test void optionalMetadataAdapterLoadsWithoutFloodgate() throws Exception {
        var location=FloodgateMetadata.class.getProtectionDomain().getCodeSource().getLocation();
        try(var loader=new java.net.URLClassLoader(new java.net.URL[]{location},ClassLoader.getPlatformClassLoader())) {
            assertThrows(ClassNotFoundException.class,()->loader.loadClass("org.geysermc.floodgate.api.player.FloodgatePlayer"));
            var adapter=Class.forName(FloodgateMetadata.class.getName(),true,loader);
            for(String getter:java.util.List.of("input","device")) {
                var method=adapter.getDeclaredMethod(getter,Object.class);method.setAccessible(true);
                assertNull(method.invoke(null,new Object()));
            }
        }
    }
    @Test void threeValuedStrategies() {
        var gui=new YamlConfiguration();
        gui.set("gui-selection.enabled",true);
        for(var strategy:GuiSelection.Strategy.values())for(boolean fallback:new boolean[]{false,true}) {
            gui.set("gui-selection.strategy",strategy.name());
            gui.set("gui-selection.fallback",fallback?"JAVA":"BEDROCK");
            var policy=GuiSelection.parse(gui);
            for(int i=-1;i<=1;i++)for(int d=-1;d<=1;d++) {
                int result=switch(strategy) {
                    case INPUT -> i;
                    case DEVICE -> d;
                    case PREFER_INPUT -> i==0?d:i;
                    case ANY -> Math.max(i,d);
                    case ALL -> Math.min(i,d);
                };
                assertEquals(result==0?!fallback:result<0,policy.useBedrock(true,
                    i==0?null:i==1?"KEYBOARD_MOUSE":"TOUCH",d==0?"UNKNOWN":d==1?"WIN32":"GOOGLE"));
            }
        }
    }
}
