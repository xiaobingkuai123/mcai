package cn.xiaobingkuai123.mcai;

import java.util.*;

/** Immutable geometry. Compile the at most six candidate grids once per configuration. */
record ChestLayout(int capacity, boolean stable, Map<String,Integer> fixed, List<Grid> grids) {
    enum Order { ROW, COLUMN, CENTER_OUT }
    enum Horizontal { LEFT, CENTER, RIGHT }
    enum Vertical { TOP, CENTER, BOTTOM }
    record Grid(int rows,List<Integer> navigation,List<List<Integer>> placements) {}
    record Page(int rows,List<Integer> slots) {}
    record Settings(int min,int max,int limit,int left,int right,int top,int bottom,int horizontal,int vertical,
                    Order order,Horizontal x,Vertical y,boolean incomplete,boolean stable,boolean legacy) {
        ChestLayout compile(Map<String,Integer> fixed,int controls) {
            var reserved=new HashSet<>(fixed.values());
            if(reserved.size()!=fixed.size()||reserved.stream().anyMatch(s->s<0||s>=max*9))
                throw new IllegalArgumentException("fixed-slots: duplicate or outside chest");
            var grids=new ArrayList<Grid>();
            int capacity=0;
            for(int rows=min;rows<=max;rows++) {
                if(reserved.stream().mapToInt(Integer::intValue).max().orElse(-1)>=rows*9)continue;
                var nav=new ArrayList<Integer>();
                for(int slot:MenuLayout.navigation(rows,9))if(!reserved.contains(slot))nav.add(slot);
                if(nav.size()<controls)continue;
                var blocked=new HashSet<>(reserved);
                // With bottom padding the whole free footer can center the visible controls.
                if(bottom==0) {
                    nav=new ArrayList<>(centered(nav,controls));
                    blocked.addAll(nav);
                }
                var placements=new ArrayList<List<Integer>>();
                placements.add(List.of());
                int footer=rows-1;
                boolean classic=legacy&&rows>=3&&blocked.stream().allMatch(s->s/9==footer);
                var geometry=classic?null:geometry(rows,blocked);
                for(int n=1;n<=Math.min(54,limit);n++) {
                    var slots=classic?(n>(rows-2)*7?List.<Integer>of():MenuLayout.layout(n,0,rows,rows,limit).contentSlots())
                        :geometry==null?List.<Integer>of():geometry.place(n);
                    if(slots.size()!=n)break;
                    placements.add(slots);
                }
                grids.add(new Grid(rows,List.copyOf(nav),List.copyOf(placements)));
                capacity=Math.max(capacity,placements.size()-1);
            }
            if(grids.isEmpty())throw new IllegalArgumentException("rows/padding/fixed-slots: no room for fixed buttons and navigation");
            return new ChestLayout(capacity,stable,Map.copyOf(fixed),List.copyOf(grids));
        }

        private Geometry geometry(int rows,Set<Integer> blocked) {
            boolean column=order==Order.COLUMN;
            int w=9-left-right,h=rows-top-bottom;
            if(h<=0||w<=0)return null;
            int across=column?h:w,down=column?w:h;
            int dx=column?vertical:horizontal,dy=column?horizontal:vertical;
            int ax=column?alignment(y):alignment(x),ay=column?alignment(x):alignment(y);
            int width=1+(across-1)/dx;
            var lines=new ArrayList<List<List<Integer>>>(down);
            for(int v=0;v<down;v++) {
                var choices=new ArrayList<List<Integer>>();
                choices.add(List.of());
                for(int desired=1;desired<=width;desired++) {
                    List<Integer> best=List.of();
                    for(int length=incomplete?desired:width;length<=width&&best.size()<desired;length++) {
                        for(int offset:offsets(across-1-(length-1)*dx,ax)) {
                            var free=new ArrayList<Integer>();
                            for(int j=0;j<length;j++) {
                                int u=offset+j*dx;
                                int slot=(top+(column?u:v))*9+left+(column?v:u);
                                if(!blocked.contains(slot))free.add(slot);
                            }
                            if(free.size()>best.size()) {
                                if(order==Order.CENTER_OUT) {
                                    // Use the physical aligned span, not the median of surviving cells.
                                    int center=2*offset+(length-1)*dx;
                                    boolean even=length%2==0;
                                    free.sort(Comparator.comparingInt((Integer s)->Math.abs(2*(s%9-left)-center))
                                        .thenComparingInt(s->even?s:-s));
                                }
                                best=free;
                            }
                            if(best.size()>=desired)break;
                        }
                    }
                    var shorter=choices.getLast();
                    if(shorter.size()>best.size())best=shorter;
                    choices.add(best.subList(0,Math.min(desired,best.size())));
                }
                lines.add(choices);
            }
            // Keep the configured step within each line. Between lines prefer the regular grid,
            // but permit additional gaps to route around obstacles without reducing capacity.
            int[][] suffix=new int[down+dy][1+(down-1)/dy+1];
            for(int v=down-1;v>=0;v--)for(int n=1;n<suffix[v].length;n++)
                suffix[v][n]=Math.max(suffix[v+1][n],lines.get(v).get(width).size()+suffix[v+dy][n-1]);
            return new Geometry(down,dy,ay,width,lines,suffix);
        }
        private record Geometry(int down,int dy,int alignment,int width,List<List<List<Integer>>> lines,int[][] suffix) {
            List<Integer> place(int count) {
                int budget=1;
                while(budget<suffix[0].length&&suffix[0][budget]<count)budget++;
                if(budget==suffix[0].length)return List.of();
                int preferred=slackOffset(down-1-(budget-1)*dy,alignment);
                var result=new ArrayList<Integer>();
                for(int start=0;result.size()<count;budget--) {
                    int remaining=count-result.size(),desired=Math.min(width,remaining);
                    int selected=-1;
                    for(int v=start;v<down;v++) {
                        int n=lines.get(v).get(desired).size();
                        if(n==0||n+suffix[v+dy][budget-1]<remaining)continue;
                        if(selected<0||Math.abs(v-preferred)<Math.abs(selected-preferred))selected=v;
                    }
                    result.addAll(lines.get(selected).get(desired));
                    start=selected+dy;
                    // Subsequent lines follow the original stride unless it cannot fit.
                    preferred=start;
                }
                return List.copyOf(result);
            }
        }
        private static int slackOffset(int slack,int alignment) {return Math.max(0,slack)*alignment/2;}
        private static int alignment(Horizontal value) {
            return switch(value){case LEFT->0;case CENTER->1;case RIGHT->2;};
        }
        private static int alignment(Vertical value) {
            return switch(value){case TOP->0;case CENTER->1;case BOTTOM->2;};
        }
        private static List<Integer> offsets(int slack,int alignment) {
            var offsets=new ArrayList<Integer>();
            for(int i=0;i<=slack;i++)offsets.add(i);
            offsets.sort(Comparator.comparingInt(i->Math.abs(2*i-slack*alignment)));
            return offsets;
        }
    }

    private static List<Integer> centered(List<Integer> pool,int count) {
        if(pool.size()==9)return MenuLayout.navigation(1,count).stream().map(pool::get).toList();
        int first=(pool.size()-count)/2;
        return pool.subList(first,first+count);
    }

    Page page(int visible,boolean multiple,List<String> navigation) {
        if(visible<0||visible>capacity)throw new IllegalArgumentException("Automatic content exceeds chest capacity: "+visible+" / "+capacity);
        // Keep the existing minimum content grid for menus that can display automatic entries.
        int needed=stable&&multiple?capacity:Math.min(capacity,Math.max(1,visible));
        var grid=grids.stream().filter(g->g.placements.size()>needed).findFirst().orElseThrow();
        var slots=new ArrayList<>(grid.placements.get(visible));
        int auto=(int)navigation.stream().filter(id->!fixed.containsKey(id)).count();
        var pool=centered(grid.navigation,auto).iterator();
        for(String id:navigation) {
            Integer slot=fixed.get(id);
            if(slot==null)slot=pool.next();
            slots.add(slot);
        }
        return new Page(grid.rows,List.copyOf(slots));
    }
}
