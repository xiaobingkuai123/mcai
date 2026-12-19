package cn.xiaobingkuai123.mcai;

import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class MenuPresentationCacheTest {
    private YamlConfiguration gui(boolean enabled) {
        var gui=new YamlConfiguration();gui.set("cache.enabled",enabled);
        gui.set("defaults.material","PAPER");gui.set("menus.options.material","BOOK");
        gui.set("menus.options-high.buttons.low.name","lang:button");
        gui.set("groups.high.material","DIAMOND");gui.set("groups.high.options.low.lore",List.of("{description}","{points}"));
        gui.set("navigation.back.material","COMPASS");return gui;
    }
    @Test void switchesAreIndependentAndMergedStylesKeepExactPrecedence() {
        var yaml=gui(true);var cached=new MenuPresentationCache(yaml);var live=new MenuPresentationCache(gui(false));
        for(String entry:List.of("low","back","")) {
            assertEquals(RuntimeConfiguration.json(MenuStyle.resolve(yaml,"options-high",entry)),RuntimeConfiguration.json(cached.style("options-high",entry)));
            assertSame(cached.style("options-high",entry),cached.style("options-high",entry));
            assertNotSame(live.style("options-high",entry),live.style("options-high",entry));
        }
        assertTrue(cached.enabled);assertFalse(live.enabled);
    }
    @Test void generationsAndRetirementKeepIndependentTemplates() {
        var yaml=gui(true);var old=new MenuPresentationCache(yaml);
        var first=old.style("options-high","low");
        var nextYaml=gui(true);nextYaml.set("groups.high.material","EMERALD");var next=new MenuPresentationCache(nextYaml);
        assertEquals("DIAMOND",first.getString("material"));assertEquals("EMERALD",next.style("options-high","low").getString("material"));
        old.retire();assertNotSame(first,old.style("options-high","low"));
        assertNotSame(old.style("options-high","low"),old.style("options-high","low"));
    }
    @Test void localizedTemplatesAreIsolatedAndDynamicValuesAreEvaluatedOnlyWhenUsed() {
        var cache=new MenuPresentationCache(gui(true));var style=cache.style("options-high","low");var calls=new AtomicInteger();
        var en=cache.display("options-high","low","en_us",style,raw->{calls.incrementAndGet();return raw.equals("lang:button")?"Button":raw;});
        assertSame(en,cache.display("options-high","low","en_us",style,raw->{throw new AssertionError();}));
        var zh=cache.display("options-high","low","zh_cn",style,raw->raw.equals("lang:button")?"按钮":raw);
        assertEquals("Button",en.name());assertEquals("按钮",zh.name());assertThrows(UnsupportedOperationException.class,()->en.lore().add("bad"));
        assertEquals("static",MenuPresentationCache.substitute("static",key->{throw new AssertionError("unneeded lookup");}));
        assertEquals("first",MenuPresentationCache.substitute("{name}",key->"first"));
        assertEquals("second",MenuPresentationCache.substitute("{name}",key->"second"));
        assertEquals(List.of("{description}","{points}"),en.lore());
    }
    @Test void dynamicRowIdsDoNotGrowStyleCacheAndFallbackTextIsNeverStored() {
        var yaml=gui(true);yaml.set("menus.sessions-list.material","BOOK");var cache=new MenuPresentationCache(yaml);
        var first=cache.style("sessions-list","session-0");
        for(int i=1;i<1000;i++)assertSame(first,cache.style("sessions-list","session-"+i));
        assertNull(cache.display("sessions-list","session-1","en_us",first,raw->raw).name());
        assertEquals("first",cache.text("current title","en_us",raw->"first"));
        assertEquals("second",cache.text("current title","en_us",raw->"second"));
    }
    @Test void currentEntryAndPaginationValuesDoNotRequireEconomyOrPlayerLookups() {
        var first=new GroupMenus.Entry("row","First title",List.of("First message"),null);
        var second=new GroupMenus.Entry("row","Updated title",List.of("Updated message"),null);
        var old=GroupMenus.values(null,null,null,"sessions-list",first,0,2,raw->raw,new HashMap<>());
        var current=GroupMenus.values(null,null,null,"sessions-list",second,1,3,raw->raw,new HashMap<>());
        String template="{name} / {description} / {page}/{pages}";
        assertEquals("First title / First message / 1/2",MenuPresentationCache.substitute(template,old));
        assertEquals("Updated title / Updated message / 2/3",MenuPresentationCache.substitute(template,current));
    }
    @Test void modifyingReturnedTemplateDoesNotPolluteLaterDisplays() {
        var templates=new HashMap<String,ArrayList<String>>();var builds=new AtomicInteger();
        java.util.function.Supplier<ArrayList<String>> build=()->{builds.incrementAndGet();return new ArrayList<>(List.of("name","lore"));};
        var first=MenuPresentationCache.copyTemplate(templates,"button/en_us",true,build,ArrayList::new);
        first.set(0,"changed");first.clear();
        assertEquals(List.of("name","lore"),MenuPresentationCache.copyTemplate(templates,"button/en_us",true,build,ArrayList::new));
        assertEquals(1,builds.get());
        MenuPresentationCache.copyTemplate(templates,"button/en_us",false,build,ArrayList::new);
        MenuPresentationCache.copyTemplate(templates,"button/en_us",false,build,ArrayList::new);
        assertEquals(3,builds.get());
    }
}
