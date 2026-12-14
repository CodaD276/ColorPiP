package com.local.colorpip.xposed;
import android.os.Build;
import android.view.SurfaceControl;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import java.lang.reflect.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class CapabilityAudit {
    @Test public void signaturesOnly() throws Exception {
        boolean shader=PipEdgeMaterial.tryCreate()!=null;
        String result="ok";
        String type="unknown";
        try {
            Class<?> cl=Class.forName("com.local.colorpip.xposed.PipMenuCapture$CaptureApi");
            var ctor=cl.getDeclaredConstructor();ctor.setAccessible(true);
            Object obj=ctor.newInstance();
            Field f=cl.getDeclaredField("builder"); f.setAccessible(true);
            Class<?> b=(Class<?>)f.get(obj);type=b.getName();
            Field pf=cl.getDeclaredField("hasPolicies");pf.setAccessible(true);
            b.getConstructor(SurfaceControl.class);
            b.getMethod("setSourceCrop",android.graphics.Rect.class);
            b.getMethod("setFrameScale",float.class);
            b.getMethod("setUid",long.class);
            if(pf.getBoolean(obj)){
                b.getMethod("setSecureContentPolicy",int.class);
                b.getMethod("setProtectedContentPolicy",int.class);
            } else {
                b.getMethod("setCaptureSecureLayers",boolean.class);
                b.getMethod("setAllowProtected",boolean.class);
            }
            b.getMethod("setExcludeLayers",SurfaceControl[].class);
            b.getMethod("build");
        } catch(ReflectiveOperationException|LinkageError e) {
            Throwable why=e.getCause()!=null?e.getCause():e;
            result=why.getClass().getSimpleName()+" "+why.getMessage();
        }
        if (Build.VERSION.SDK_INT >= 34) assertEquals("ok", result);
        else assertTrue(result.startsWith("ClassNotFoundException"));
        if (Build.VERSION.SDK_INT >= 35) assertTrue(shader);
        if (Build.VERSION.SDK_INT < 33) assertFalse(shader);
        System.out.println("API "+Build.VERSION.SDK_INT+" PipEdgeMaterial="+shader+" class="+type+" CaptureApi="+result);
    }
}