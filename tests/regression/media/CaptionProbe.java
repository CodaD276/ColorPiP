package com.local.colorpip.xposed;

import android.app.Activity;
import android.view.View;
import android.widget.FrameLayout;
import java.lang.reflect.*;
import java.lang.ref.WeakReference;
import com.local.colorpip.core.PipConfig;
import com.local.colorpip.core.PipConstants;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class CaptionProbe {
    // Mirrors the readable fields and setters only. No YouTube code or layout.
    public static class Fixture extends View {
        public int defaultTextSizeType=2, writes=0;
        public float defaultTextSize=40f, bottomPaddingFraction=.02f;
        public Fixture(Activity a) {super(a);}
        public void setTextSize(int type,float size){defaultTextSizeType=type;defaultTextSize=size;writes++;}
        public void setBottomPaddingFraction(float value){bottomPaddingFraction=value;}
    }
    static void set(String field,Object x)throws Exception{
        Field f=AppPipHook.class.getDeclaredField(field);f.setAccessible(true);f.set(null,x);
    }
    static void call(String name,Class<?>[] types,Object... args)throws Exception{
        Method m=AppPipHook.class.getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(null,args);
    }
    private ActivityController<Activity> ctl;
    private Activity a;
    private FrameLayout root;
    private static final String YT="com.google.android.youtube";
    private void scale(boolean enabled)throws Exception{
        call("applySubtitleScaling",new Class<?>[]{Activity.class,boolean.class},a,enabled);
    }
    private Fixture make(boolean attach)throws Exception{
        Fixture v=new Fixture(a);
        call("registerSubtitleView",new Class<?>[]{View.class},v);
        if(attach){root.addView(v); assertTrue(v.isAttachedToWindow());v.layout(0,0,960,540);}
        return v;
    }
    @Before public void open()throws Exception{
        ctl=Robolectric.buildActivity(Activity.class).setup();a=ctl.get();
        root=new FrameLayout(a);a.setContentView(root);
        PipConfig cfg=PipConfig.resolve(a.getSharedPreferences("trial",0),YT);
        assertEquals(140,cfg.subtitleScalePct);assertTrue(cfg.edgeGuard);
        set("targetPkg",YT);set("config",cfg);set("pipActivityRef",new WeakReference<>(a));set("inPip",true);
    }
    @After public void clean()throws Exception{
        scale(false);call("detachGenericNativeSubtitleEdgeGuard",new Class<?>[]{});
        set("inPip",false);set("pipActivityRef",new WeakReference<Activity>(null));ctl.close();
    }
    @Test public void fixedAbsoluteAndRestore()throws Exception{
        Fixture v=make(true);scale(true);scale(true);
        assertEquals(56f,v.defaultTextSize,.001); assertEquals(1,v.writes);assertEquals(.08f,v.bottomPaddingFraction,.0001);
        scale(false);assertEquals(40f,v.defaultTextSize,.001);assertEquals(.02f,v.bottomPaddingFraction,.0001);
    }
    @Test public void relativeTypesAreMultipliedOnce()throws Exception{
        for(int type:new int[]{0,1}){
            Fixture v=make(true);v.defaultTextSizeType=type;v.defaultTextSize=.05f;scale(true);scale(true);
            assertEquals(.07f,v.defaultTextSize,.0001);assertEquals(type,v.defaultTextSizeType);
            scale(false);assertEquals(.05f,v.defaultTextSize,.0001);
        }
    }
    @Test public void playerRewriteSurvivesExit()throws Exception{
        Fixture v=make(true);scale(true);v.setTextSize(2,30f);scale(true);assertEquals(42f,v.defaultTextSize,.001);
        scale(false);assertEquals(30f,v.defaultTextSize,.001);scale(true);
        v.setTextSize(2,27f);v.setBottomPaddingFraction(.23f);scale(false);
        assertEquals(27f,v.defaultTextSize,.001);assertEquals(.23f,v.bottomPaddingFraction,.0001);
    }

    @Test public void lateAttachAndResizeWithoutGuard()throws Exception{
        android.content.SharedPreferences p=a.getSharedPreferences("guard",0);
        p.edit().putBoolean(PipConstants.KEY_EDGE_GUARD,false).commit();
        set("config",PipConfig.resolve(p,YT));
        scale(true);Fixture v=make(false);root.addView(v);
        assertEquals(0,v.writes);
        v.layout(0,0,960,540);
        assertEquals(56f,v.defaultTextSize,.001);
        v.layout(0,0,224,126);
        assertEquals(40f,v.defaultTextSize,.001);
        assertEquals(.02f,v.bottomPaddingFraction,.0001);
        v.layout(0,0,960,540);
        root.removeView(v);
        assertEquals(40f,v.defaultTextSize,.001);
        v.layout(0,0,940,540);
        assertEquals(40f,v.defaultTextSize,.001);
    }
    @Test public void smallDefaultAndLargeRoundTrip()throws Exception{
        Fixture v=make(true);v.layout(0,0,224,126);
        for(int i=0;i<5;i++){
            scale(true);
            for(int j=0;j<2;j++){
                assertEquals(40f,v.defaultTextSize,.001);
                v.layout(0,0,960,540);assertEquals(56f,v.defaultTextSize,.001);
                v.layout(0,0,224,126);
            }
            scale(false);assertEquals(.02f,v.bottomPaddingFraction,.001);
            v.layout(0,0,960,540);assertEquals(40f,v.defaultTextSize,.001);
            v.layout(0,0,224,126);
        }
    }
    @Test public void smallRelativeUsesCorrectDenominator()throws Exception{
        Fixture v=make(true);v.layout(0,0,224,150);v.setPadding(0,25,0,25);
        v.setTextSize(0,.08f);scale(true);
        float padded=v.defaultTextSize;
        v.setTextSize(1,.08f);scale(true);
        assertTrue(padded>v.defaultTextSize);assertTrue(v.defaultTextSize>=.08f);
        scale(false);assertEquals(1,v.defaultTextSizeType);assertEquals(.08f,v.defaultTextSize,.00001);
    }
    @Test public void invalidSizeAndWindow()throws Exception{
        Fixture v=make(false);root.addView(v);scale(true);assertEquals(0,v.writes);
        v.defaultTextSizeType=3;v.layout(0,0,960,540);scale(true);assertEquals(0,v.writes);
        v.defaultTextSizeType=0;
        for(float value:new float[]{Float.NaN,Float.POSITIVE_INFINITY,0,-Float.MAX_VALUE}){
            v.defaultTextSize=value;scale(true);assertEquals(0,v.writes);
        }
        Fixture other=make(false);other.layout(0,0,960,540);scale(true);
        assertEquals(0,other.writes);
    }
    @Test public void otherPlayersKeepLargeAndSmallScale()throws Exception{
        set("targetPkg","other.media");
        Fixture v=make(true);v.layout(0,0,224,126);scale(true);
        assertEquals(56f,v.defaultTextSize,.001);
        v.setTextSize(2,26f);root.removeView(v);
        assertEquals(26f,v.defaultTextSize,.001);
        assertEquals(.02f,v.bottomPaddingFraction,.0001);
    }
    @Test public void actualPctRange()throws Exception{
        Fixture v=make(true);
        v.layout(0,0,224,126);
        for(int i:new int[]{70,80,100,140,240,260}){
            android.content.SharedPreferences p=a.getSharedPreferences("custom",0);
            p.edit().putBoolean(PipConstants.appKey(YT,PipConstants.SUFFIX_OVERRIDE),true)
                .putInt(PipConstants.appKey(YT,PipConstants.SUFFIX_SUBTITLE_SCALE_PCT),i).commit();
            PipConfig cfg=PipConfig.resolve(p,YT);
            assertEquals(Math.max(80,Math.min(240,i)),cfg.subtitleScalePct);
            set("config",cfg);scale(true);assertEquals(40f*cfg.subtitleScalePct/100f,v.defaultTextSize,.001);
        }
        scale(false);assertEquals(40f,v.defaultTextSize,.001);
    }

    @Test public void compactToExpandedIsContinuous()throws Exception{
        Fixture v=make(true);
        float density=a.getResources().getDisplayMetrics().density;
        v.setTextSize(2,40*density);
        float previous=40f;
        for(int i=200;i<=360;i++){
            v.layout(0,0,Math.round(i*density),Math.round(i*density*9/16));
            float dp=v.defaultTextSize/density;
            assertTrue(dp>=previous-.001f && dp<=previous+.4f);
            previous=dp;
        }
        assertEquals(56,previous,.001);
        int writes=v.writes;
        for(int i=0;i<50;i++) scale(true);
        assertEquals(writes,v.writes);
    }

    @Test public void separateWindowAndLateLayoutAfterLeave()throws Exception{
        try(ActivityController<Activity> other=Robolectric.buildActivity(Activity.class).setup()){
            Fixture alien=make(false);
            other.get().setContentView(alien);alien.layout(0,0,960,540);scale(true);
            assertEquals(0,alien.writes);
            Fixture mine=make(true);
            assertEquals(56f,mine.defaultTextSize,.001);
            AppPipHook.leavePip(a);
            assertEquals(40f,mine.defaultTextSize,.001);
            mine.layout(0,0,900,500);
            root.removeView(mine);root.addView(mine);
            assertEquals(40f,mine.defaultTextSize,.001);
        }
    }

    @Test public void unrecoverableFieldsLeaveOpaquePlayerAlone()throws Exception{
        View v=new View(a);
        call("registerSubtitleView",new Class<?>[]{View.class},v);
        root.addView(v);
        v.layout(0,0,960,540);scale(true);scale(false);
        assertEquals(1f,v.getScaleY(),0);
        assertEquals(0,v.getTranslationY(),0);
    }
}
