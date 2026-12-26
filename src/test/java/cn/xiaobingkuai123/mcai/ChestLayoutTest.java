package cn.xiaobingkuai123.mcai;

import java.util.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static cn.xiaobingkuai123.mcai.ChestLayout.*;

class ChestLayoutTest {
    @Test void pageInvariants() {
        for(var order:Order.values())for(var x:Horizontal.values())for(var y:Vertical.values())
        for(int dx=1;dx<=3;dx++)for(int dy=1;dy<=2;dy++)for(int pad=0;pad<=1;pad++) {
            var layout=new Settings(1,6,54,pad,pad,pad,pad,dx,dy,order,x,y,true,true,false)
                .compile(Map.of("back",12,"chat",10),3);
            int cap=layout.capacity();
            var controls=List.of("chat","previous","next","back","close");
            for(int count:new int[]{0,1,2,3,4,7,8,14,28,29,cap,cap+1,1000}) {
                int visited=0,height=0;
                do {
                    int n=Math.min(cap,count-visited);
                    var page=layout.page(n,count>cap,controls);
                    if(height!=0)assertEquals(height,page.rows());
                    height=page.rows();
                    assertTrue(height>=1&&height<=6);
                    assertEquals(n+5,new HashSet<>(page.slots()).size());
                    assertEquals(10,page.slots().get(n));
                    assertEquals(12,page.slots().get(n+3));
                    for(int slot:page.slots())assertTrue(slot>=0&&slot<height*9);
                    assertEquals(page,layout.page(n,count>cap,controls));
                    visited+=n;
                } while(visited<count);
                assertEquals(count,visited);
            }
        }
    }
    @Test void obstaclesDoNotForceAnUnnecessaryPage() {
        // Only rows 0 and 3 have a full stride. Neither {0,2} nor {1,3} fits six.
        var fixed=Map.of("a",9,"b",10,"c",11,"d",18,"e",19,"f",20);
        var settings=new Settings(4,4,54,0,4,0,0,2,2,Order.ROW,Horizontal.LEFT,Vertical.TOP,true,true,false);
        var layout=settings.compile(fixed,0);
        assertEquals(6,layout.capacity());
        assertEquals(List.of(0,2,4,27,29,31),layout.page(6,true,List.of()).slots());
    }
    @Test void centerOutUsesGeometricCenterEvenWhenTheRightSideIsBlocked() {
        var settings=new Settings(3,3,54,2,0,1,1,1,1,Order.CENTER_OUT,Horizontal.CENTER,Vertical.TOP,false,true,false);
        assertEquals(List.of(14,15,13,16,12,11),settings.compile(Map.of("fixed",17),0).page(6,false,List.of()).slots());
        assertEquals(List.of(15,13,16,12,17,11),settings.compile(Map.of("center",14),0).page(6,false,List.of()).slots());
        var even=new Settings(3,3,54,2,1,1,1,1,1,Order.CENTER_OUT,Horizontal.CENTER,Vertical.TOP,false,true,false);
        assertEquals(List.of(13,14,12,15,11,16),even.compile(Map.of(),0).page(6,false,List.of()).slots());
    }
    @Test void smallObstacleGridsAgreeWithAnExhaustiveReference() {
        for(var order:Order.values())for(int dx=1;dx<=2;dx++)for(int dy=1;dy<=2;dy++) {
            for(int mask=0;mask<64;mask++) {
                var fixed=new HashMap<String,Integer>();
                for(int bit=0;bit<6;bit++)if((mask&(1<<bit))!=0)fixed.put("fixed-"+bit,(bit/3)*9+2+bit%3);
                var settings=new Settings(4,4,54,2,4,0,1,dx,dy,order,Horizontal.RIGHT,Vertical.BOTTOM,true,false,false);
                int capacity=0;
                for(int selection=0;selection<512;selection++) {
                    boolean valid=true;
                    for(int i=0;i<9&&valid;i++)if((selection&(1<<i))!=0) {
                        if(fixed.containsValue(i/3*9+2+i%3)){valid=false;break;}
                        for(int j=i+1;j<9;j++)if((selection&(1<<j))!=0) {
                            int x=Math.abs(i%3-j%3),y=Math.abs(i/3-j/3);
                            if(order==Order.COLUMN?(x==0?y%dy!=0:x<dx):(y==0?x%dx!=0:y<dy))valid=false;
                        }
                    }
                    if(valid)capacity=Math.max(capacity,Integer.bitCount(selection));
                }
                assertEquals(capacity,settings.compile(fixed,4).capacity(),order+" "+dx+"/"+dy+" mask="+mask);
            }
        }
    }
    @Test void fixedIdsAreScopedButDisabledModelsRemainKnown() {
        var gui=new YamlConfiguration();gui.createSection("menus.main");
        var groups=new YamlConfiguration();groups.set("disabled.enabled",false);
        groups.set("disabled.options.model.enabled",false);
        gui.set("defaults.layout.fixed-slots.chat",20);
        gui.set("menus.options-disabled.layout.fixed-slots.model",21);
        gui.set("menus.main.layout.fixed-slots.disabled",22);
        var layouts=ChestConfig.load(gui,groups);
        assertEquals(Map.of("chat",20,"disabled",22),layouts.get("main").fixed());
        assertTrue(layouts.get("groups").fixed().isEmpty());
        assertEquals(Map.of("model",21),layouts.get("options-disabled").fixed());
        gui.set("menus.main.layout.fixed-slots.typo",13);
        assertTrue(assertThrows(IllegalArgumentException.class,()->ChestConfig.load(gui,groups)).getMessage()
            .contains("gui/java.yml:menus.main.layout.fixed-slots.typo"));
    }
    @Test void detectsWrongTypesBeforeInheritanceCanMaskThem() {
        for(var field:Map.of("layout.rows",3,"layout.rows.mode",true,"layout.stable-page-height","false",
                "layout.fixed-slots",List.of("back"),"page-size",8.0,"layout.spacing.horizontal","1").entrySet()) {
            var gui=new YamlConfiguration();gui.createSection("menus.main");
            gui.set("defaults."+field.getKey(),field.getValue());
            assertTrue(assertThrows(IllegalArgumentException.class,()->ChestConfig.load(gui)).getMessage()
                .contains("gui/java.yml:defaults."+field.getKey()+":"));
        }
    }
    @Test void cascadeAndValidation() {
        var gui=new YamlConfiguration();
        gui.createSection("menus.options");
        gui.set("defaults.max-rows",4);
        assertEquals(14,ChestConfig.load(gui).get("options").capacity());
        gui.set("menus.options.layout.order","CENTER_OUT");
        gui.set("menus.options.layout.alignment.horizontal","CENTER");
        gui.set("menus.options-x.layout.rows.max",5);
        var layout=ChestConfig.load(gui).get("options-x");
        assertEquals(21,layout.capacity());
        assertEquals(List.of(13,14,12,15,11,16,10),layout.page(7,false,List.of()).slots());
        assertEquals(22,layout.page(8,false,List.of()).slots().getLast());
        gui.set("menus.options-x.layout.rows.mode","FIXED");
        gui.set("menus.options-x.layout.rows.fixed",4);
        gui.set("defaults.decoration.enabled",false);
        var page=ChestConfig.load(gui).get("options-x").page(1,false,List.of());
        assertEquals(4,page.rows());
        gui.set("defaults.decoration.enabled",true);
        assertEquals(page,ChestConfig.load(gui).get("options-x").page(1,false,List.of()));
        for(String key:List.of("rows.fixed","spacing.horizontal","padding.left","fixed-slots.back")) {
            String path="menus.options-x.layout."+key;
            gui.set(path,-1);
            assertThrows(IllegalArgumentException.class,()->ChestConfig.load(gui));
            gui.set(path,null);
        }
        gui.set("menus.options-x.layout.padding.left",8);
        assertThrows(IllegalArgumentException.class,()->ChestConfig.load(gui));
    }
}
