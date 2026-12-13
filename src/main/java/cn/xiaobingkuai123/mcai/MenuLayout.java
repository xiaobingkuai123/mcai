package cn.xiaobingkuai123.mcai;

import java.util.*;

/** Pure chest layout. Content and navigation are disjoint by construction. */
final class MenuLayout {
    record Page(int rows,int page,int pages,List<Integer> contentSlots,int previous,int next,int back) {}
    static List<Integer> navigation(int rows,int count) {
        if(count<0||count>9)throw new IllegalArgumentException("gui/java.yml: navigation requires at most nine actions");
        var slots=new ArrayList<Integer>();
        for(int i=0;i<count;i++) {
            int column=(9-count)/2+i;
            if(count%2==0&&i>=count/2)column++;
            slots.add((rows-1)*9+column);
        }
        return List.copyOf(slots);
    }
    static Page layout(int count,int requested,int minRows,int maxRows,int pageLimit) {
        if(count<0||minRows<2||maxRows>6||minRows>maxRows||pageLimit<1)throw new IllegalArgumentException("gui/java.yml: invalid layout bounds");
        int capacity=Math.min((maxRows-2)*7,pageLimit);
        if(capacity<1)throw new IllegalArgumentException("gui/java.yml: max-rows must leave a content row");
        int pages=Math.max(1,Math.ceilDiv(count,capacity)),page=Math.clamp(requested,0,pages-1),visible=Math.min(capacity,Math.max(0,count-page*capacity));
        int rows=Math.max(minRows,Math.ceilDiv(visible,7)+2);
        var slots=new ArrayList<Integer>();
        for(int index=0;index<visible;index++) {
            int row=index/7,width=Math.min(7,visible-row*7);
            int offset=index%7;
            int column=(9-width)/2+offset;
            if(width%2==0 && offset>=width/2)column++;
            slots.add((row+1)*9+column);
        }
        return new Page(rows,page,pages,List.copyOf(slots),page>0?(rows-1)*9+2:-1,page+1<pages?(rows-1)*9+6:-1,(rows-1)*9+4);
    }
}
