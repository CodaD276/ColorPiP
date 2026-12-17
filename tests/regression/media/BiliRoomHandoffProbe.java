package com.local.colorpip.xposed;
import android.app.Activity;
import android.util.Rational;
import android.widget.FrameLayout;
import android.view.View;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import com.bilibili.bililive.room.ui.roomv3.vertical.adapter.LiveFeedItemFrameLayout;
import com.local.colorpip.core.PipConstants;
import static com.local.colorpip.xposed.MediaOwnershipProbe.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36)
public class BiliRoomHandoffProbe {
    @Test public void screenModeStaysWithHost() throws Exception{
        BiliTracksProbe p=new BiliTracksProbe();
        p.setup();
        try {
            String json="{\"method\":\"OnPlayerFullScreen\",\"args\":{\"fullScreen\":false,\"fullscreen\":false}}";
            p.session.enter(new Activity());
            for (String pkg:new String[]{PipConstants.BILI_PACKAGE,PipConstants.BILI_IN_PACKAGE,PipConstants.BILI_HD_PACKAGE}) {
                set(APP,"targetPkg",pkg);
                byte[] changed=BiliTracksProbe.message(json);
                String effective=changed==null?json:ChronosFrame.parse(changed).json;
                org.json.JSONObject args=new org.json.JSONObject(effective).getJSONObject("args");
                assertFalse(args.getBoolean("fullScreen"));
                assertFalse(args.getBoolean("fullscreen"));
                assertNull(BiliTracksProbe.message("{\"method\":\"Other\",\"args\":{\"FullScreen\":false}}"));
                assertNull(BiliTracksProbe.message("{\"method\":\"OnPlayerFullScreen\",\"args\":{}}"));
                String mixed="{\"args\":{\"panelHeight\":83,\"fullScreen\":true,\"children\":[{\"fullscreen\":false}]}}";
                args = new org.json.JSONObject(ChronosFrame.parse(BiliTracksProbe.message(mixed)).json).getJSONObject("args");
                assertTrue(args.getBoolean("fullScreen"));
                assertFalse(args.getJSONArray("children").getJSONObject(0).getBoolean("fullscreen"));
                assertEquals(0,args.getInt("panelHeight"));
            }
        } finally {p.clean();set(APP,"targetPkg",PipConstants.BILI_PACKAGE);}
    }
    @Test public void knownGrantNames(){
        assertTrue(PipConstants.isPlayerActivity(PipConstants.BILI_HD_PACKAGE,"com.bilibili.ship.theseus.playlist.HDUnitedPlaylistActivity"));
        assertTrue(PipConstants.isPlayerActivity(PipConstants.BILI_PACKAGE,"com.bilibili.video.videodetail.VideoDetailsActivity"));
        assertFalse(PipConstants.isPlayerActivity(PipConstants.BILI_PACKAGE,"com.bilibili.music.podcast.MusicPodcastPlayListActivity"));
    }
    static class Measured extends FrameLayout{
        int measures;
        Measured(Activity a){super(a);}
        protected void onMeasure(int w,int h){measures++;super.onMeasure(w,h);}
    }
    static void lay(View v,int w,int h){v.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));v.layout(0,0,w,h);}
    void runRoom(int id) throws Exception {
        try(var controller=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=controller.get();
            FrameLayout root=new FrameLayout(a);
            LiveFeedItemFrameLayout page=new LiveFeedItemFrameLayout(a);
            Measured old=new Measured(a), fresh=new Measured(a);
            BiliLiveProbe.Render first=new BiliLiveProbe.Render(a), next=new BiliLiveProbe.Render(a);
            old.addView(first);fresh.addView(next);root.addView(page);
            if(id>0){old.setId(id);fresh.setId(id);}
            page.addView(old);a.setContentView(root);
            lay(root,320,180);
            BiliLiveLayout live=BiliLiveLayout.create(root,first,id,new Rational(16,9));
            assertNotNull(live);
            live.onPreDraw();
            int start=old.measures;
            for(int i=0;i<50;i++)live.onPreDraw();
            assertEquals(start,old.measures);
            assertEquals(1,first.calls);
            View overlay=new View(a);page.addView(overlay);
            live.onPreDraw();
            assertEquals(View.INVISIBLE,overlay.getVisibility());
            overlay.setVisibility(View.VISIBLE);live.onPreDraw();
            assertEquals(View.INVISIBLE,overlay.getVisibility());
            lay(root,180,320);live.onPreDraw();
            assertTrue(first.last.height()<120);
            page.removeView(old);page.addView(fresh);lay(root,180,320);live.onPreDraw();
            Object active=field(BiliLiveLayout.class,"slot").get(live);
            assertSame(fresh,active);assertEquals(1,next.calls);
            live.close();
        }
    }
    @Test public void noIdSlotHandoff()throws Exception{runRoom(0);}
    @Test public void idSlotHandoff()throws Exception{runRoom(74);}

    @Test public void queryIdIsOnlyAHintAndAnAmbiguousHandoffWaits() throws Exception {
        try(var controller=Robolectric.buildActivity(Activity.class).setup()){
            Activity a=controller.get();
            FrameLayout root=new FrameLayout(a);
            LiveFeedItemFrameLayout page=new LiveFeedItemFrameLayout(a);
            root.addView(page);
            a.setContentView(root);
            Measured old=new Measured(a), next=new Measured(a), other=new Measured(a), preload=new Measured(a);
            BiliLiveProbe.Render first=new BiliLiveProbe.Render(a), second=new BiliLiveProbe.Render(a);
            old.addView(first);
            next.addView(second);
            other.addView(new BiliLiveProbe.Render(a));
            preload.addView(new BiliLiveProbe.Render(a));
            page.addView(old);
            page.addView(preload);
            lay(root,320,180);
            BiliLiveLayout live=BiliLiveLayout.create(root,first,97,new Rational(16,9));
            live.onPreDraw();
            page.addView(next);
            page.addView(other);
            live.onPreDraw();
            assertEquals(0,second.calls);
            page.removeView(old);
            lay(root,320,180);
            live.onPreDraw();
            assertEquals(0,second.calls);
            page.removeView(other);
            page.setVisibility(View.INVISIBLE);
            live.onPreDraw();
            assertEquals(0,second.calls);
            page.setVisibility(View.VISIBLE);
            live.onPreDraw();
            assertEquals(1,second.calls);
            assertEquals(View.INVISIBLE,preload.getVisibility());
            live.sourceAspectChanged(new Rational(9,16));
            live.onPreDraw();
            assertEquals(2,second.calls);
            assertTrue(second.last.width()<120);
            live.sourceAspectChanged(new Rational(9,16));
            live.onPreDraw();
            assertEquals(2,second.calls);
            live.close();
            assertEquals(View.VISIBLE,preload.getVisibility());
        }
    }
}
