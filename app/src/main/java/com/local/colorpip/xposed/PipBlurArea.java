package com.local.colorpip.xposed;

/** Scratch dimensions only. A texel always represents one original menu pixel. */
final class PipBlurArea {
    private PipBlurArea() {}

    static long extent(int width, int height, int[] boxes, float gain) {
        int w = 0, h = 0;
        if ((long)width * height >= 1024 * 1024) {
            for (int i=0; i<boxes.length; i+=4) {
                int x=boxes[i+2], y=boxes[i+3];
                int pad=PipBackdropBlur.support(PipBackdropBlur.sigma(Math.min(x,y),gain))+2;
                w=Math.max(w,x+2*pad);
                h=Math.max(h,y+2*pad);
            }
        }
        if (w == 0 || h == 0) return pack(width,height);
        // Bucket growth to avoid a new allocation on every button animation frame.
        return pack(Math.min(width,(w+63)&~63), Math.min(height,(h+63)&~63));
    }

    private static long pack(int w,int h) { return ((long)w<<32) | (h & 0xffffffffL); }
}
