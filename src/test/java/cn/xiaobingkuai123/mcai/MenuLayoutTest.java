package cn.xiaobingkuai123.mcai;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class MenuLayoutTest {
 @Test void everyCountAndPageHasDisjointLegalSlots() {
  for(int count:new int[]{0,1,2,3,7,8,27,28,29,55,56,57,1000})for(int requested:new int[]{-1,0,1,2,100}) {
   var p=MenuLayout.layout(count,requested,3,6,28);
   var slots=new HashSet<>(p.contentSlots());assertEquals(p.contentSlots().size(),slots.size());
   assertTrue(p.rows()>=3&&p.rows()<=6);
   for(int slot:slots)assertTrue(slot>=9&&slot<(p.rows()-1)*9&&slot%9!=0&&slot%9!=8);
   for(int n=0;n<=9;n++) {
    var nav=MenuLayout.navigation(p.rows(),n);
    assertEquals(n,new HashSet<>(nav).size());
    for(int slot:nav) {
     assertFalse(slots.contains(slot));
     assertEquals(p.rows()-1,slot/9);
    }
   }
  }
 }
 @Test void eachRowIsSymmetricIncludingLastRow() {
  for(int count=1;count<=28;count++) {
   var layout=MenuLayout.layout(count,0,3,6,28);
   var slots=new HashSet<>(layout.contentSlots());
   for(int slot:slots)assertTrue(slots.contains(slot/9*9+8-slot%9), "missing mirror for "+slot+" count="+count);
  }
 }
 @Test void filteredCountsRecomputeCapacityAndClampPages() {
  assertEquals(1,MenuLayout.layout(29,99,3,6,28).contentSlots().size());
  assertEquals(28,MenuLayout.layout(29,-1,3,6,28).contentSlots().size());
  assertThrows(IllegalArgumentException.class,()->MenuLayout.layout(1,0,6,3,28));
 }
}
