package com.local.colorpip.ui;

import android.animation.ValueAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;
import static com.local.colorpip.ui.StudioCheck.*;
import static android.view.MotionEvent.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PanelDragCheck {
    private static void send(View handle, int action, int ms, float x, float y) {
        MotionEvent e = MotionEvent.obtain(10,10+ms,action,x,y,0);
        assertTrue(handle.dispatchTouchEvent(e));
        e.recycle();
    }

    @Test public void editorClipsInsteadOfResizingRowsAndUpdatesTitleDuringDrag() throws Exception {
        try (var c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = c.get();
            installSample(h);
            insets(h);
            PipEditor ed = field(h,"editor");
            View grip=field(ed,"grip"), panel=field(ed,"panel"), strip=field(ed,"strip");
            TextView range=field(ed,"range"), title=field(ed,"handle");
            LinearLayout rows=field(ed,"rows");
            SeekBar slider=find(rows, SeekBar.class);
            int tabHeight=strip.getHeight(), rowHeight=rows.getChildAt(0).getHeight(), sliderHeight=slider.getHeight();
            int[] stops=field(ed,"stops");
            int collapse=stops[0]-stops[1], expand=stops[1]-stops[2];
            assertTrue(sliderHeight>0 && tabHeight>0 && collapse>0 && expand>0);
            send(grip,ACTION_DOWN,0,450,60);
            int ms=0;
            for (int dy : new int[]{-expand/3, -expand, -expand/2, collapse/4, collapse, collapse+100, 0}) {
                send(grip,ACTION_MOVE,ms+=120,450,60+dy);
                settle(h);
                if (dy >= collapse) {
                    assertEquals("小窗",title.getText().toString());
                    assertEquals(View.GONE,range.getVisibility());
                    assertEquals(View.GONE,strip.getVisibility());
                    assertTrue(panel.getHeight()<=grip.getHeight()+panel.getPaddingBottom());
                } else {
                    assertEquals(View.VISIBLE,range.getVisibility());
                    assertEquals(View.VISIBLE,strip.getVisibility());
                    assertEquals(tabHeight,strip.getHeight());
                    assertEquals(rowHeight,rows.getChildAt(0).getHeight());
                    assertEquals(sliderHeight,slider.getHeight());
                }
            }
            send(grip,ACTION_CANCEL,ms+100,450,60);
            settle(h);
            grip.performClick();
            settle(h);
            assertEquals(tabHeight,strip.getHeight());
            assertEquals(sliderHeight,slider.getHeight());
            grip.performClick();
            ValueAnimator spring=field(ed,"settling");
            if (spring!=null) {
                spring.setCurrentPlayTime(180);
                assertEquals("小窗",title.getText().toString());
                assertEquals(View.GONE,range.getVisibility());
            }
            settle(h);
            assertEquals(View.GONE,strip.getVisibility());
            assertEquals(grip.getHeight()+panel.getPaddingBottom(),panel.getHeight());
        }
    }

    @Test public void editorFollowsBeforeReleaseAndDoesNotCommitOnCancel() throws Exception {
        try (var c = Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h = c.get();
            installSample(h);
            insets(h);
            PipEditor ed = field(h,"editor");
            View grip=field(ed,"grip"), panel=field(ed,"panel");
            int normal=panel.getHeight();
            send(grip,ACTION_DOWN,0,45,60);
            send(grip,ACTION_MOVE,160,45,-75);
            settle(h);
            assertEquals(normal+135,panel.getHeight(),2);
            send(grip,ACTION_CANCEL,245,45,-75);
            settle(h);
            assertEquals(normal,panel.getHeight());
            assertFalse((Boolean)field(ed,"limits"));
            int[] stops=field(ed,"stops");
            int collapse=stops[0]-stops[1];
            send(grip,ACTION_DOWN,0,450,60);
            send(grip,ACTION_MOVE,220,450,60+collapse);
            send(grip,ACTION_UP,300,450,60+collapse);
            settle(h);
            assertEquals(0,(int)field(ed,"level"));
            assertEquals(View.GONE,((View)field(ed,"strip")).getVisibility());
            send(grip,ACTION_DOWN,0,450,60);
            send(grip,ACTION_MOVE,250,450,60-stops[0]+stops[2]);
            settle(h);
            assertEquals(View.VISIBLE,((View)field(ed,"strip")).getVisibility());
            send(grip,ACTION_UP,320,450,60-stops[0]+stops[2]);
            settle(h);
            assertEquals(2,(int)field(ed,"level"));
            assertTrue(panel.getHeight()>normal);
            assertFalse(ed.dirty());
        }
    }

    @Test public void sheetFollowsAndReturnsOrDismisses() throws Exception {
        try (var c=Robolectric.buildActivity(MainActivity.class).setup()) {
            MainActivity h=c.get();
            insets(h);
            PipEditor ed=field(h,"editor");
            StudioSheet sheet=new StudioSheet(h,ed.p,"Sheet").note("Content");
            sheet.show();
            settle(h);
            View grip=field(sheet,"header"), panel=field(sheet,"panel");
            send(grip,ACTION_DOWN,0,350,24);
            send(grip,ACTION_MOVE,80,350,180);
            assertEquals(156,panel.getTranslationY(),1);
            send(grip,ACTION_CANCEL,130,350,180);
            settle(h);
            assertTrue(sheet.isShowing());
            assertEquals(0,panel.getTranslationY(),.5);
            send(grip,ACTION_DOWN,0,350,30);
            send(grip,ACTION_MOVE,90,350,-100);
            assertTrue(panel.getScaleY()>1 && panel.getScaleY()<=1.036f);
            send(grip,ACTION_UP,150,350,-100);
            settle(h);
            assertEquals(1,panel.getScaleY(),.001);
            send(grip,ACTION_DOWN,0,350,30);
            send(grip,ACTION_MOVE,230,350,410);
            send(grip,ACTION_UP,280,350,410);
            settle(h);
            assertFalse(sheet.isShowing());
        }
    }

    @Test public void seekingReproducesMovingLayersWithFixedMountain() {
        var scene=new LakeScene(org.robolectric.RuntimeEnvironment.getApplication().getResources());
        Bitmap a=Bitmap.createBitmap(800,450,Bitmap.Config.ARGB_8888);
        Bitmap b=Bitmap.createBitmap(800,450,Bitmap.Config.ARGB_8888);
        scene.draw(new Canvas(a),40);
        scene.draw(new Canvas(b),50);
        assertFalse(a.sameAs(b));
        assertEquals(a.getPixel(210,150),b.getPixel(210,150));
        assertNotEquals(a.getPixel(282,320),b.getPixel(282,320));
        assertNotEquals(a.getPixel(337,320),b.getPixel(337,320));
        assertFalse(Bitmap.createBitmap(a,330,20,250,100).sameAs(Bitmap.createBitmap(b,330,20,250,100)));
        assertFalse(Bitmap.createBitmap(a,450,310,100,80).sameAs(Bitmap.createBitmap(b,450,310,100,80)));
        scene.draw(new Canvas(b),40);
        assertTrue(a.sameAs(b));
    }
}
