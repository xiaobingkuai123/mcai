package cn.xiaobingkuai123.mcai;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static cn.xiaobingkuai123.mcai.GroupMenus.*;
import static org.junit.jupiter.api.Assertions.*;

class MenuPageTest {
    private static Entry entry(String id) {return new Entry(id,id,List.of(),null);}

    @Test void allFixedContentCanFillTheEntireGrid() {
        String menu="groups",prefix="menus.groups.layout.";
        var gui=new YamlConfiguration();
        var groups=new YamlConfiguration();
        gui.set(prefix+"rows.mode","FIXED");
        gui.set(prefix+"rows.fixed",3);
        var entries=new ArrayList<Entry>();
        for(int slot=10;slot<=16;slot++) {
            String id="group-"+slot;
            groups.createSection(id);
            gui.set(prefix+"fixed-slots."+id,slot);
            entries.add(entry(id));
        }
        var chest=ChestConfig.load(gui,groups).get(menu);
        assertEquals(0,chest.capacity());
        var page=preparePage(menu,entries,List.of(),5,null,chest,0,entry("empty"));
        assertEquals(new Pagination(0,1),page.display());
        assertTrue(page.content().isEmpty());
        assertEquals(entries,page.fixed());
        var slots=chest.page(0,false,List.of("group-10","group-11","group-12","group-13","group-14","group-15","group-16","back","close")).slots();
        assertEquals(List.of(10,11,12,13,14,15,16),slots.subList(0,7));
        assertEquals(9,new HashSet<>(slots).size());
        assertTrue(preparePage(menu,List.of(),List.of(),0,null,chest,0,entry("empty")).content().isEmpty());
        assertThrows(IllegalArgumentException.class,()->preparePage(menu,List.of(entry("unexpected")),List.of(),0,null,chest,0,entry("empty")));
        groups.createSection("unfixed");
        assertTrue(assertThrows(IllegalArgumentException.class,()->ChestConfig.load(gui,groups)).getMessage().contains("no room for automatic content"));
    }

    @Test void preparedListsAreImmutableSnapshots() {
        var original=new ArrayList<>(List.of(entry("chat")));
        var page=new MenuPage(original,original,original,new Pagination(0,1),new Pagination(0,1));
        original.clear();
        for(var list:List.of(page.content(),page.fixed(),page.pinned())) {
            assertEquals(List.of(entry("chat")),list);
            assertThrows(UnsupportedOperationException.class,list::clear);
        }
        var rendered=new ArrayList<>(page.content());
        rendered.addAll(page.fixed());
        assertEquals(1,page.content().size());
    }

    @Test void parentNavigationIsIndependentOfPageNumber() {
        var entries=List.of(entry("chat"),entry("sessions"));
        for(int requested=0;requested<2;requested++) {
            var root=preparePage("main",entries,List.of(),requested,null,null,1,entry("empty"));
            assertEquals(new Pagination(requested,2),root.internal());
            assertFalse(showBack(null,root.pinned()));
        }
        assertTrue(showBack(()->{},List.of()));
        assertFalse(showBack(()->{},List.of(entry("back"))));
    }

    @Test void bookEntryUsesConfiguredSlotOnEveryExternalPage() {
        String menu="sessions-book-volumes";
        var gui=new YamlConfiguration();
        gui.set("menus."+menu+".layout.fixed-slots.back",22);
        for(Integer slot:Arrays.asList(13,15,null)) {
            gui.set("menus."+menu+".layout.fixed-slots.session-entry",slot);
            var chest=ChestConfig.load(gui).get(menu);
            assertEquals(slot,chest.fixed().get("session-entry"));
            var opened=new AtomicInteger(-1);
            for(int volume=0;volume<3;volume++) {
                int current=volume;
                var book=new Entry("session-entry","Volume "+volume,List.of(),()->opened.set(current));
                var entries=new ArrayList<>(List.of(book,entry("back")));
                if(volume>0)entries.add(entry("previous"));
                if(volume<2)entries.add(entry("next"));
                var external=new Pagination(volume,3);
                var page=preparePage(menu,entries,List.of(),0,external,chest,chest.capacity(),entry("empty"));
                assertEquals(external,page.display());
                assertEquals(new Pagination(0,1),page.internal());
                assertEquals(slot==null?List.of(book):List.of(),page.content());
                assertEquals(slot==null?List.of():List.of(book),page.fixed());
                assertEquals(entries.subList(1,entries.size()),page.pinned());
                var controls=new ArrayList<>(page.fixed());
                controls.addAll(page.pinned());
                controls.add(entry("close"));
                var slots=chest.page(page.content().size(),true,controls.stream().map(Entry::id).toList()).slots();
                assertEquals(entries.size()+1,new HashSet<>(slots).size());
                assertEquals(22,slots.get(1));
                if(slot!=null)assertEquals(slot,slots.getFirst());
                var rendered=new ArrayList<>(page.content());
                rendered.addAll(controls);
                rendered.get(slots.indexOf(slots.getFirst())).actionAt(page.display().page()).run();
                assertEquals(volume,opened.get());
            }
        }
    }

    @Test void sessionDataStaysExternallyPagedAndCannotBeFixed() {
        for(var menu:List.of("sessions-list","sessions-messages")) {
            var gui=new YamlConfiguration();
            gui.set("menus."+menu+".layout.fixed-slots.next",23);
            var data=entry(menu.equals("sessions-list")?"session-entry":"user-message");
            var chest=ChestConfig.load(gui).get(menu);
            var next=entry("next");
            var external=new Pagination(1,3);
            var page=preparePage(menu,List.of(data,data,next),List.of(),0,external,chest,1,entry("empty"));
            assertEquals(external,page.display());
            assertEquals(new Pagination(0,1),page.internal());
            assertEquals(List.of(data,data),page.content());
            assertEquals(List.of(next),page.pinned());
            assertTrue(page.fixed().isEmpty());
            gui.set("menus."+menu+".layout.fixed-slots."+data.id(),13);
            assertThrows(IllegalArgumentException.class,()->ChestConfig.load(gui));
        }
    }

    @Test void staticContentStillUsesFixedSlotsOnlyInJava() {
        var gui=new YamlConfiguration();
        gui.set("menus.main.layout.fixed-slots.chat",13);
        var chest=ChestConfig.load(gui).get("main");
        var chat=entry("chat");
        var javaPage=preparePage("main",List.of(chat),List.of(),0,null,chest,chest.capacity(),entry("empty"));
        assertEquals(List.of(chat),javaPage.fixed());
        assertTrue(javaPage.content().isEmpty());
        var bedrockPage=preparePage("main",List.of(chat),List.of(),0,null,null,8,entry("empty"));
        assertEquals(List.of(chat),bedrockPage.content());
        assertTrue(bedrockPage.fixed().isEmpty());
    }

    @Test void bothJavaTemplatesParseAndCenterOutMatchesDocumentedAlignment() throws Exception {
        for(var path:List.of("src/main/resources/gui/java.yml","src/main/config/en_US/gui/java.yml")) {
            var gui=new YamlConfiguration();
            gui.load(Path.of(path).toFile());
            assertFalse(ChestConfig.load(gui).isEmpty());
        }
        var gui=new YamlConfiguration();
        gui.createSection("menus.groups");
        gui.set("defaults.layout.order","ROW");
        assertEquals(List.of(10,11,12),ChestConfig.load(gui).get("groups").page(3,false,List.of()).slots());
        gui.set("defaults.layout.alignment.horizontal","CENTER");
        assertEquals(List.of(12,13,14),ChestConfig.load(gui).get("groups").page(3,false,List.of()).slots());
        gui.set("defaults.layout.order","CENTER_OUT");
        assertEquals(List.of(13,14,12),ChestConfig.load(gui).get("groups").page(3,false,List.of()).slots());
        gui.set("defaults.layout.alignment.horizontal","LEFT");
        assertEquals(List.of(11,12,10),ChestConfig.load(gui).get("groups").page(3,false,List.of()).slots());
        gui.set("defaults.layout.alignment.horizontal","RIGHT");
        assertEquals(List.of(15,16,14),ChestConfig.load(gui).get("groups").page(3,false,List.of()).slots());
    }
}
