"""Run from project root. Arguments: unpacked R3 source, output directory, ANGLE DLL directory, jna.jar."""
from pathlib import Path
import os,subprocess as sp,sys
base,out,angle,jna=map(Path,sys.argv[1:])
out=out.absolute()
out.mkdir(exist_ok=True,parents=True)
folder=Path('app/src/main/java/com/local/colorpip')
files=folder/'xposed'
src=(base/files/'SdrGlassRenderer.java').read_text(encoding='utf8')
def section(a,b):
 start=src.index(a)
 return src[start:src.index(b,start)]
# Compile the frozen R3 draw calls as-is. Replace Android's video source and presentation with an EGL pbuffer.
b="""package com.local.colorpip.xposed;
import com.local.colorpip.core.PipGlassProfile;
import java.nio.*;
import static android.opengl.GLES20.*;
import android.opengl.GLES11Ext;
final class R3Pass {
    private final float[] matrix;
    private final int[] textures;
    private int width,height;
"""+section("    private final FloatBuffer vertices=", "    private boolean latched;")+"""
    private float opacity;
"""+section("    private static final int EXT=", "    SdrGlassRenderer(")+"""
    R3Pass(int[] video,float[] transform){
        textures=video;matrix=transform;vertices.position(0);
"""+section("            base=program","            glGenTextures(1,textures")+"""
    }
    void draw(int width,int height,int outW,int outH,int[] lenses,float[] radii,PipGlassProfile profile,float opacity) {
        this.width=width;this.height=height;this.profile=profile;this.opacity=opacity;this.lenses=lenses;
        glDisable(GL_BLEND);
"""+section("        glBindFramebuffer(GL_FRAMEBUFFER,0);glViewport(0,0,outW","        if(!EGL14.eglSwapBuffers")+"""
    }
"""+section("    private void setLensProfile(", "    private void failed(")+"}"
old=out/'R3Pass.java'
old.write_text(b,encoding='utf8')
# Keep R3 shader helpers isolated from candidate changes.
oldhelpers=[]
for name in ['PipLensGeometry','PipBackdropBlur']:
 f=out/('Old'+name+'.java')
 f.write_text((base/files/(name+'.java')).read_text(encoding='utf8').replace(name,'Old'+name),encoding='utf8')
 b=b.replace(name,'Old'+name)
 oldhelpers.append(f)
old.write_text(b,encoding='utf8')
cp=os.pathsep.join(map(str,[out,jna,Path('build/app-classes.jar'),Path(os.environ['ANDROID_HOME'])/'platforms/android-36/android.jar']))
gpu=Path('tests/gpu')
sp.run(['javac','-encoding','UTF-8','-cp',cp,'-d',out,*gpu.glob('*.java'),old,*oldhelpers,*[files/(n+'.java') for n in ['SdrLensPass','PipBlurArea','PipLensGeometry','PipBackdropBlur']]],check=True)
os.environ['PATH']=str(angle)+os.pathsep+os.environ['PATH']
sp.run(['java','-ea','-Xmx1000m','-Djna.library.path='+str(angle),'-cp',cp,'com.local.colorpip.xposed.LensBench',out],check=True)
