package com.local.colorpip.xposed;

import java.util.Arrays;

public final class PipLensGeometryCheck {
    private static int checks;
    private static void check(boolean pass) {
        if (!pass) throw new AssertionError("case " + checks);
        checks++;
    }
    public static void main(String[] args) {
        int[] six = {25, 10, 50, 50, 120, 90, 60, 60, 205, 78, 90, 90,
                     320, 90, 60, 60, 425, 10, 50, 50, 30, 235, 440, 8};
        for (int fps : new int[]{24, 30, 60}) {
            long start = 1_000_000_000L, last = start - 1;
            for (int frame = 0; frame < 2 * fps; frame++) {
                long now = start + frame * (1_000_000_000L / fps);
                check(PipLensGeometry.accepts(start, last, now));
                last = now;
                check(!PipLensGeometry.accepts(start, last, now));
                check(!PipLensGeometry.accepts(start, last, now - 1));
                for (int width : new int[]{738, 920, 1022, 1170}) {
                    int height = Math.round(width * 9f / 16);
                    int[] rects = PipLensGeometry.map(six, 500, 282, width, height, null).rects;
                    check(rects.length == 24);
                    for(int i=0;i<rects.length;i+=4) {
                        int x=rects[i], y=rects[i+1], w=rects[i+2], h=rects[i+3];
                        check(x>=0 && y>=0 && x+w<=width && y+h<=height);
                        check(w>0 && h>0);
                    }
                    check(Arrays.equals(rects,PipLensGeometry.map(six,500,282,width,height,null).rects));
                }
            }
            long next=last+1;
            check(!PipLensGeometry.accepts(next,0,last));
        }
        check(PipLensGeometry.map(new int[]{1,1,Integer.MAX_VALUE,2},50,50,100,100,null).rects.length==0);
        check(PipLensGeometry.map(new int[0],50,50,100,100,null).rects.length==0);
        check(PipLensGeometry.map(new int[]{1},50,50,100,100,null).rects.length==0);
        for (float fraction : new float[]{0f,.125f,.25f,.5f}) {
            PipLensGeometry filtered=PipLensGeometry.map(new int[]{-1,0,2,3,10,5,40,20},80,40,160,80,new float[]{.3f,fraction});
            check(filtered.rects.length==4 && filtered.radii.length==1 && filtered.radii[0]==40*fraction);
        }
        // Reorder, move and remove controls without changing their material identity.
        PipLensGeometry moved=PipLensGeometry.map(new int[]{175,8,70,14, 40,70,28,28},
                300,150,900,450,new float[]{.25f,.5f});
        check(Arrays.equals(moved.rects,new int[]{525,24,210,42,120,210,84,84}));
        check(Arrays.equals(moved.radii,new float[]{10.5f,42f}));
        PipLensGeometry single=PipLensGeometry.map(new int[]{65,40,28,28},300,150,900,450,new float[]{.5f});
        check(Arrays.equals(single.rects,new int[]{195,120,84,84}) && single.radii[0]==42f);
        check(PipLensGeometry.map(new int[0],300,150,900,450,new float[0]).radii.length==0);
        System.out.println("Geometry and menu sequence checks passed: "+checks);
    }
}
