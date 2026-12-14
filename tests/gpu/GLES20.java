package android.opengl;

import com.sun.jna.*;
import java.nio.*;

// Desktop test adapter only. Delegate every GL call to ANGLE, not a CPU shader replica.
public class GLES20 {
    static { Native.register("libGLESv2"); }
    public static final int GL_BLEND=3042,GL_SCISSOR_TEST=3089, GL_FRAMEBUFFER=36160,
        GL_COLOR_ATTACHMENT0=36064, GL_FRAMEBUFFER_COMPLETE=36053,
        GL_SRC_ALPHA=770, GL_ONE_MINUS_SRC_ALPHA=771, GL_FLOAT=5126, GL_TRIANGLE_STRIP=5,
        GL_TEXTURE0=33984,GL_TEXTURE1=33985,GL_TEXTURE_2D=3553,
        GL_TEXTURE_MIN_FILTER=10241,GL_TEXTURE_MAG_FILTER=10240,GL_LINEAR=9729,
        GL_TEXTURE_WRAP_S=10242,GL_TEXTURE_WRAP_T=10243, GL_CLAMP_TO_EDGE=33071,
        GL_VERTEX_SHADER=35633, GL_FRAGMENT_SHADER=35632, GL_COMPILE_STATUS=35713,GL_LINK_STATUS=35714,
        GL_RGBA=6408,GL_UNSIGNED_BYTE=5121;
    public static native int glCreateShader(int type);
    public static native void glDeleteShader(int s);
    public static native void glDeleteProgram(int id);
    public static native void glDeleteTextures(int n,int[] ids);
    public static void glDeleteTextures(int n,int[] ids,int offset){glDeleteTextures(n,ids);}
    public static native void glDeleteFramebuffers(int n,int[] ids);
    public static void glDeleteFramebuffers(int n,int[] ids,int offset){glDeleteFramebuffers(n,ids);}
    public static native int glCreateProgram();
    public static native void glShaderSource(int s,int count,Pointer src,Pointer len);
    public static void glShaderSource(int s,String src){
        byte[] str=Native.toByteArray(src);
        Memory m=new Memory(str.length), p=new Memory(Native.POINTER_SIZE);
        m.write(0,str,0,str.length);p.setPointer(0,m);glShaderSource(s,1,p,null);
        java.lang.ref.Reference.reachabilityFence(m);
    }
    public static native void glCompileShader(int s);
    public static native void glGetShaderiv(int s,int n,int[] v);
    public static void glGetShaderiv(int s,int n,int[] v,int o){glGetShaderiv(s,n,v);}
    public static native void glGetProgramiv(int s,int n,int[] v);
    public static void glGetProgramiv(int s,int n,int[] v,int o){glGetProgramiv(s,n,v);}
    public static native void glGetShaderInfoLog(int s,int n,int[] len,byte[] info);
    public static String glGetShaderInfoLog(int s){byte[] b=new byte[8192];glGetShaderInfoLog(s,b.length,new int[1],b);return Native.toString(b);}
    public static native void glGetProgramInfoLog(int s,int n,int[] len,byte[] info);
    public static String glGetProgramInfoLog(int s){byte[] b=new byte[8192];glGetProgramInfoLog(s,b.length,new int[1],b);return Native.toString(b);}
    public static native void glAttachShader(int p,int s);
    public static native void glBindAttribLocation(int p,int i,String v);
    public static native void glLinkProgram(int p);
    public static native int glGetUniformLocation(int p,String v);
    public static native void glUniform1f(int i,float v);
    public static native void glUniform2f(int i,float x,float y);
    public static native void glUniform4f(int i,float x,float y,float z,float w);
    public static native void glUniform1i(int i,int v);
    public static native void glUniform2fv(int i,int n,float[] v);
    public static void glUniform2fv(int i,int n,float[] v,int o){glUniform2fv(i,n,v);}
    public static native void glUniformMatrix4fv(int i,int n,byte transpose,float[] v);
    public static void glUniformMatrix4fv(int i,int n,boolean t,float[] v,int o){glUniformMatrix4fv(i,n,(byte)(t?1:0),v);}
    public static native void glUseProgram(int p);
    public static native void glBindTexture(int t,int id);
    public static native void glGenTextures(int n,int[] ids);
    public static void glGenTextures(int n,int[] ids,int o){glGenTextures(n,ids);}
    public static native void glActiveTexture(int t);
    public static native void glTexParameteri(int t,int k,int v);
    public static native void glTexImage2D(int t,int level,int internal,int w,int h,int border,int format,int type,Buffer src);
    public static native void glGenFramebuffers(int n,int[] ids);
    public static void glGenFramebuffers(int n,int[] ids,int o){glGenFramebuffers(n,ids);}
    public static native void glBindFramebuffer(int t,int id);
    public static native int glCheckFramebufferStatus(int t);
    public static native void glFramebufferTexture2D(int t,int at,int target,int id,int level);
    public static native void glEnable(int t);
    public static native void glDisable(int t);
    public static native void glScissor(int x,int y,int w,int h);
    public static native void glViewport(int x,int y,int w,int h);
    public static native void glBlendFunc(int a,int b);
    public static native void glVertexAttribPointer(int i,int n,int type,byte normalized,int stride,Buffer v);
    public static void glVertexAttribPointer(int i,int n,int t,boolean b,int s,Buffer v){glVertexAttribPointer(i,n,t,(byte)(b?1:0),s,v);}
    public static native void glEnableVertexAttribArray(int i);
    public static native void glDrawArrays(int t,int start,int n);
    public static native int glGetError();
    public static native void glReadPixels(int x,int y,int w,int h,int fmt,int type,Buffer data);
    public static native void glFinish();
    public static native String glGetString(int k);
}
