package cn.xiaobingkuai123.mcai;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MenuStyleTest {
    @Test void navigationDoesNotInheritModelLore() {
        var gui = new YamlConfiguration();
        gui.set("menus.options.lore", List.of("Cost: {cost}", "Thinking: {thinking}"));
        gui.set("menus.options-test.lore", List.of("Model: {model}"));
        for (String action : List.of("previous", "next", "back", "close")) {
            assertTrue(MenuStyle.resolve(gui, "options-test", action).getStringList("lore").isEmpty());
        }
        assertEquals(List.of("Model: {model}"), MenuStyle.resolve(gui, "options-test", "model-a").getStringList("lore"));
        gui.set("navigation.back.lore", List.of("Return"));
        assertEquals(List.of("Return"), MenuStyle.resolve(gui, "options-test", "back").getStringList("lore"));
        gui.set("menus.options-test.buttons.back.lore", List.of("Custom return"));
        assertEquals(List.of("Custom return"), MenuStyle.resolve(gui, "options-test", "back").getStringList("lore"));
    }
    @Test void navigationOverridesReachEveryMenuCategory() {
        var gui=new YamlConfiguration();gui.set("defaults.material","PAPER");gui.set("menus.groups.material","BOOK");gui.set("menus.options.material","ENCHANTED_BOOK");
        for(String action:List.of("previous","next","back")) {
            gui.set("navigation."+action+".material","DIAMOND");gui.set("navigation."+action+".image.type","path");gui.set("navigation."+action+".image.value","textures/items/diamond");gui.set("navigation."+action+".click-sound.enabled",false);
            for(String menu:List.of("groups","options-test","sessions-list","sessions-detail","sessions-messages","sessions-message-part","sessions-book-volumes")) {
                var style=MenuStyle.resolve(gui,menu,action);assertEquals("DIAMOND",style.getString("material"));
                assertEquals("textures/items/diamond",style.getString("image.value"));assertFalse(style.getBoolean("click-sound.enabled"));
            }
        }
    }
    @Test void optionOverridesMergeAndDisabledSoundDoesNotFallThrough() {
        var gui=new YamlConfiguration();
        gui.set("defaults.material","PAPER");gui.set("defaults.click-sound.enabled",true);
        gui.set("defaults.click-sound.volume",.4);
        gui.set("menus.options.material","BOOK");
        gui.set("groups.high.material","DIAMOND");
        gui.set("groups.high.options.chatgpt.name","text:{name} - {cost}");
        gui.set("groups.high.options.chatgpt.click-sound.enabled",false);
        var style=MenuStyle.resolve(gui,"options-high","chatgpt");
        assertEquals("DIAMOND",style.getString("material"));
        assertFalse(style.getBoolean("click-sound.enabled"));
        assertEquals(.4,style.getDouble("click-sound.volume"));
        assertEquals("PAPER",gui.getString("defaults.material"));
    }
    @Test void descriptionPlaceholderExpandsIntoLinesAndArraysReplace() {
        assertEquals(List.of("First","Second","Cost: 6"),MenuStyle.lines(List.of("{description}","Cost: {cost}"),Map.of("description","First\nSecond","cost","6")::get));
        var gui=new YamlConfiguration();gui.set("defaults.lore",List.of("one","two"));gui.set("groups.test.options.low.lore",List.of("{cost}"));
        assertEquals(List.of("{cost}"),MenuStyle.resolve(gui,"options-test","low").getStringList("lore"));
    }
}
