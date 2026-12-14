package com.local.colorpip.xposed;

import android.app.Activity;
import android.graphics.SurfaceTexture;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.view.Surface;
import java.lang.reflect.Method;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import java.lang.reflect.Field;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, manifest=Config.NONE)
public class BridgeMediaTest {
    private final PipBridgeMedia media = new PipBridgeMedia();
    private ActivityController<Activity> owner;
    private MediaSession.Callback callback;
    private PlaybackState published; // Robolectric does not emulate cross-process controller playback state.

    public static class Live {
        public void start() {}
        public void pause() {}
    }

    public static class Player extends Live {
        public void seekTo(long position) {}
    }

    @Before public void setup() {
        owner = Robolectric.buildActivity(Activity.class).setup();
        callback = new MediaSession.Callback() {};
    }

    @After public void teardown() {
        media.release();
        owner.pause().stop().destroy();
    }

    private MediaSession publish(Object player, long generation, long duration) throws Exception {
        published = media.publish(owner.get(), player, generation, new Handler(Looper.getMainLooper()),
                callback, true, 120, duration);
        Field field = PipBridgeMedia.class.getDeclaredField("fallback");
        field.setAccessible(true);
        return (MediaSession)field.get(media);
    }

    @Test public void controlsRequireRealPlayer() throws Exception {
        assertNull(publish(null, 1, 0));
        assertNull(publish(new Object(), 1, 0));
        MediaSession session = publish(new Live(), 1, 0);
        assertNotNull(session);
        assertTrue(session.isActive());
        assertEquals(0, published.getActions() & PlaybackState.ACTION_SEEK_TO);
        assertTrue((published.getActions() & PlaybackState.ACTION_PAUSE) != 0);
        assertNull(publish(null, 2, 0));
        media.release();
    }

    @Test public void samePlayerChangingContent() throws Exception {
        Player player = new Player();
        MediaSession first = publish(player, 2, 800);
        assertSame(first, media.match(first.getSessionToken()));
        assertSame(first, publish(player, 2, 800));
        assertTrue((published.getActions() & PlaybackState.ACTION_SEEK_TO) != 0);
        MediaSession next = publish(player, 3, 0);
        assertNotSame(first, next);
        assertNull(media.match(first.getSessionToken()));
        assertEquals(0, published.getActions() & PlaybackState.ACTION_SEEK_TO);
        media.release();
        assertNull(media.match(next.getSessionToken()));
    }

    @Test public void appSessionArrivesLateAndBecomesAmbiguous() throws Exception {
        MediaSession one = new MediaSession(owner.get(), "one");
        MediaSession two = new MediaSession(owner.get(), "two");
        MediaSession.Callback other = new MediaSession.Callback() {};
        try {
            assertNotNull(publish(new Player(), 1, 800));
            one.setCallback(callback);
            two.setCallback(other);
            media.callback(one, callback);
            media.callback(two, other);
            one.setActive(true);
            assertNull(publish(new Player(), 1, 800));
            assertSame(one, media.match(one.getSessionToken()));
            assertTrue(media.ownsCallback(callback));
            assertFalse(media.ownsCallback(other));
            two.setActive(true);
            assertTrue(media.hasApp());
            assertNull(media.match(one.getSessionToken()));
            assertFalse(media.ownsCallback(callback));
            assertNull(publish(new Player(), 1, 800));
            media.callback(one, null);
            assertSame(two, media.soleApp());
            two.setActive(false);
            assertNotNull(publish(new Player(), 2, 800));
        } finally {
            one.release();
            two.release();
        }
    }

    // Robolectric has no compositor. Supply validity only, keeping real Surface object identities.
    static final class RenderSurface extends Surface {
        RenderSurface(SurfaceTexture texture) { super(texture); }
        @Override public boolean isValid() { return true; }
    }

    @Test public void surfaceIdentityAndColorTransfer() throws Exception {
        Method attach = AppPipHook.class.getDeclaredMethod("configureSession",
                MediaCodec.class, Surface.class, MediaFormat.class);
        Method detach = AppPipHook.class.getDeclaredMethod("retireSession", MediaCodec.class);
        attach.setAccessible(true);
        detach.setAccessible(true);
        MediaCodec one = MediaCodec.createDecoderByType("video/avc");
        MediaCodec two = MediaCodec.createDecoderByType("video/avc");
        SurfaceTexture first = new SurfaceTexture(false), second = new SurfaceTexture(false);
        Surface a = new RenderSurface(first), b = new RenderSurface(second);
        try {
            MediaFormat format = MediaFormat.createVideoFormat("video/avc", 1920, 1080);
            attach.invoke(null, one, a, format);
            assertNull(AppPipHook.surfaceTransfer(a));
            format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO);
            attach.invoke(null, one, a, format);
            assertEquals("SDR", AppPipHook.surfaceTransfer(a));
            for (int transfer : new int[]{MediaFormat.COLOR_TRANSFER_HLG, MediaFormat.COLOR_TRANSFER_ST2084}) {
                format.setInteger(MediaFormat.KEY_COLOR_TRANSFER, transfer);
                attach.invoke(null, two, b, format);
                assertTrue(AppPipHook.isHdrSurface(b));
                assertFalse(AppPipHook.isHdrSurface(a));
            }
            attach.invoke(null, two, b, MediaFormat.createVideoFormat("video/dolby-vision", 3840, 2160));
            assertEquals("Dolby Vision", AppPipHook.surfaceTransfer(b));
            attach.invoke(null, two, a, format);
            assertNull(AppPipHook.surfaceTransfer(a));
            assertNull(AppPipHook.surfaceTransfer(b));
            detach.invoke(null, two);
            assertEquals("SDR", AppPipHook.surfaceTransfer(a));
        } finally {
            detach.invoke(null, one);
            detach.invoke(null, two);
            one.release();
            two.release();
            a.release();
            b.release();
            first.release();
            second.release();
        }
    }
}
