package com.local.colorpip.xposed;

import com.sun.jna.*;
import java.nio.*;
import java.nio.file.*;
import java.io.*;
import java.util.*;
import static android.opengl.GLES20.*;
import com.local.colorpip.core.PipGlassProfile;

public class LensBench {
    interface EGL extends Library {
        Pointer eglGetDisplay(Pointer id);
        int eglInitialize(Pointer d, int[] a, int[] b);
        int eglChooseConfig(Pointer d, int[] attrs, Pointer[] cfg, int n, int[] count);
        Pointer eglCreateContext(Pointer d, Pointer cfg, Pointer share, int[] attrs);
        Pointer eglCreatePbufferSurface(Pointer d, Pointer cfg, int[] attrs);
        int eglMakeCurrent(Pointer d, Pointer read, Pointer draw, Pointer ctx);
        Pointer eglGetProcAddress(String name);
        int eglDestroySurface(Pointer d, Pointer surf);
        int eglDestroyContext(Pointer d, Pointer ctx);
        int eglTerminate(Pointer d);
    }
    static final int EXT=0x8d65, END=0x3038;
    static final EGL e=Native.load("libEGL", EGL.class);
    static final Pointer d=e.eglGetDisplay(null);
    static Function fn(String name){return Function.getFunction(e.eglGetProcAddress(name));}
    static void check(){
        int error=glGetError();
        if(error!=0)throw new AssertionError("GL "+Integer.toHexString(error));
    }
    static void texture(int target,int id) {
        glBindTexture(target,id);
        glTexParameteri(target,GL_TEXTURE_MIN_FILTER,GL_LINEAR);
        glTexParameteri(target,GL_TEXTURE_MAG_FILTER,GL_LINEAR);
        glTexParameteri(target,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE);
        glTexParameteri(target,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE);
    }
    static ByteBuffer chart(int w,int h){
        ByteBuffer b=ByteBuffer.allocateDirect(w*h*4);
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int k=x*6/w;
            int v=(x*3+y*5)%70<6?255:17;
            // High-contrast subtitle strokes. Mode 1 pans these under the controls.
            if (y>h*3/4 && y<h*7/8 && (y%9==0 || x%11<2)) {
                b.putInt(0xffffffff);
                continue;
            }
            b.put((byte)(k==0?0:k==1?255:k==2?x*255/w:k==3?255:v))
             .put((byte)(k==0?0:k==1?255:k==3?0:y*255/h))
             .put((byte)(k==0?0:k==1?255:k==3?64:255-v)).put((byte)255);
        }
        b.flip();return b;
    }
    static int[] boxes(int w,int h,int mode){
        int a=(int)(Math.min(Math.min(w*.15,h*.22),140)*(mode==1?.86:mode==2?1.08:1));
        int m=mode==3?0:Math.max(2,a/4), t=Math.max(9,a/4), c=w/2-a/2, y=(h-a)/2, gap=(int)(a*1.35);
        return new int[]{m,m,a,a,w-m-a,m,a,a,c-gap,y,a,a,c,y,a,a,c+gap,y,a,a,m,h-m-t,w-2*m,t};
    }
    static byte[] pixels(int w,int h){
        ByteBuffer f=ByteBuffer.allocateDirect(w*h*4);
        glReadPixels(0,0,w,h,GL_RGBA,GL_UNSIGNED_BYTE,f);check();
        byte[] a=new byte[f.capacity()];f.get(a);return a;
    }
    static double[] diff(byte[] a,byte[] b,int w,int h,int[] boxes){
        long sum=0,inside=0,edge=0,n=0,ne=0; int peak=0,exterior=0;
        for(int y=0;y<h;y++)for(int x=0;x<w;x++){
            int i=((h-y-1)*w+x)*4;
            int r=Math.abs((a[i]&255)-(b[i]&255)),g=Math.abs((a[i+1]&255)-(b[i+1]&255)),z=Math.abs((a[i+2]&255)-(b[i+2]&255));
            sum+=r+g+z;peak=Math.max(peak,Math.max(r,Math.max(z,g)));
            boolean hit=false;
            for(int j=0;j<boxes.length;j+=4){
                int px=x-boxes[j],py=y-boxes[j+1],bw=boxes[j+2],bh=boxes[j+3];
                if(px<0||py<0||px>=bw||py>=bh)continue;
                double radius=bh*.5,dx=px+.5-Math.max(radius,Math.min(bw-radius,px+.5));
                double dist=Math.hypot(dx,py+.5-radius);
                if(dist>radius)continue;
                hit=true;inside+=r+g+z;n+=3;
                if(dist>radius*.75){edge+=r+g+z;ne+=3;}break;
            }
            if(!hit && r+g+z>0)exterior++;
        }
        return new double[]{sum/(3.0*w*h),peak,inside/(double)n,edge/(double)ne,exterior};
    }
    static void run(int w,int h,Pointer cfg,Path out,PrintWriter log) throws Exception{
        Pointer ctx=e.eglCreateContext(d,cfg,null,new int[]{0x3098,2,END});
        Pointer surf=e.eglCreatePbufferSurface(d,cfg,new int[]{0x3057,w,0x3056,h,END});
        if(e.eglMakeCurrent(d,surf,surf,ctx)==0)throw new AssertionError("eglMakeCurrent");
        System.out.println(w+"x"+h+" "+glGetString(0x1F01));
        int[] source=new int[1],tex=new int[1];
        glGenTextures(1,source);texture(GL_TEXTURE_2D,source[0]);
        glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA,w,h,0,GL_RGBA,GL_UNSIGNED_BYTE,chart(w,h));check();
        Pointer image=fn("eglCreateImageKHR").invokePointer(new Object[]{d,ctx,0x30b1,new Pointer(source[0]),new int[]{0x30d2,1,END}});
        if(image==null)throw new AssertionError("EGLImage");
        glGenTextures(1,tex);texture(EXT,tex[0]);
        fn("glEGLImageTargetTexture2DOES").invokeVoid(new Object[]{EXT,image});check();
        float[] t={1,0,0,0,0,1,0,0,0,0,1,0,0,0,0,1};
        R3Pass old=new R3Pass(tex,t); SdrLensPass now=new SdrLensPass(tex,t);check();
        for(int mode=0;mode<4;mode++)for(int blur:new int[]{0,2,96,160,288,480}){
            t[12]=mode==1? .035f : 0f;
            int[] boxes=boxes(w,h,mode);
            PipLensGeometry geo=PipLensGeometry.map(boxes,w,h,w,h,null);
            int[] values=PipGlassProfile.DEFAULT.toValues();
            values[PipGlassProfile.Control.BACKDROP_BLUR.ordinal()]=blur;
            PipGlassProfile profile=PipGlassProfile.fromValues(values,PipGlassProfile.DEFAULT);
            float alpha=mode==2?.62f:1f;
            Runnable before=()->old.draw(w,h,w,h,geo.rects,geo.radii,profile,alpha);
            Runnable after=()->now.draw(w,h,w,h,geo.rects,geo.radii,profile,alpha);
            before.run();byte[] a=pixels(w,h);after.run();byte[] b=pixels(w,h);
            double[] stats=diff(a,b,w,h,boxes);
            log.printf("diff,%d,%d,%d,%d,%.9f,%.0f,%.9f,%.9f,%.0f%n",w,h,mode,blur,stats[0],stats[1],stats[2],stats[3],stats[4]);
            if(stats[0]>.5||stats[1]>3||stats[2]>.5||stats[3]>.5||stats[4]>0)throw new AssertionError("OUT "+mode+" "+blur+" "+Arrays.toString(stats));
            if(mode==0 && blur==96){
                long extent=PipBlurArea.extent(w,h,geo.rects,profile.backdropBlurGain());
                if (h==2137 && (extent>>>32)*(extent&0xffffffffL)>.40*w*h) throw new AssertionError("texture budget");
                now.draw(w,h,w,h,geo.rects,geo.radii,profile,0f);
                double[] negative=diff(b,pixels(w,h),w,h,boxes);
                if (!(negative[1]>3 && negative[2]>.5)) throw new AssertionError("lens not visible");
                log.printf("negative,%d,%d,%.6f,%.6f%n",w,h,negative[1],negative[2]);
                log.printf("area,%d,%d,%d,%d%n",w,h,extent>>>32,extent&0xffffffffL);
                Files.write(out.resolve("old-"+w+".rgba"),a);Files.write(out.resolve("new-"+w+".rgba"),b);
                for(int round=-8;round<60;round++)for(int k=0;k<2;k++){
                    int key=(round+k)&1;Runnable draw=key==0?before:after;
                    long start=System.nanoTime();
                    for(int i=0;i<8;i++)draw.run();
                    long sent=System.nanoTime();glFinish();long end=System.nanoTime();check();
                    if(round>=0)log.printf("time,%d,%d,%d,%d,%.6f,%.6f%n",w,h,key,round,(sent-start)/8e6,(end-start)/8e6);
                }
            }
            log.flush();
        }
        now.close();
        check();
        fn("eglDestroyImageKHR").invokeInt(new Object[]{d,image});
        e.eglMakeCurrent(d,null,null,null);e.eglDestroySurface(d,surf);e.eglDestroyContext(d,ctx);
    }
    public static void main(String[] args)throws Exception{
        Locale.setDefault(Locale.ROOT);
        if(e.eglInitialize(d,null,null)==0)throw new AssertionError("eglInitialize");
        Pointer[] cfg={null}; int[] count={0};
        if(e.eglChooseConfig(d,new int[]{0x3033,1,0x3040,4,0x3024,8,0x3023,8,0x3022,8,0x3021,8,END},cfg,1,count)==0||count[0]==0)throw new AssertionError("config");
        Path out=Path.of(args[0]);
        try(PrintWriter log=new PrintWriter(Files.newBufferedWriter(out.resolve("lens.csv")))){
            for(int[] s:new int[][]{{827,465},{1158,651},{1202,2137},{224,398},{1232,528},{660,660}})
                run(s[0],s[1],cfg[0],out,log);
        }finally{e.eglTerminate(d);}
    }
}
