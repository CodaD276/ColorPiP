package com.local.colorpip.xposed;

/** The close button must never pause an unrelated or stale session. */
public final class PipCloseCheck {
    public static void main(String[] args) {
        assert PipClose.matches("video", "video", "video");
        assert PipClose.matches("video", null, "video");
        assert !PipClose.matches("video", "video", "music");
        assert !PipClose.matches("video", "old", "video");
        assert !PipClose.matches(null, "video", "video");
        assert !PipClose.matches(null, null, null);

        float alpha = 1f, blur = 0f;
        for (int i = -1; i <= 1001; i++) {
            float t = i / 1000f;
            float nextAlpha = PipSoftExit.opacity(t);
            float nextBlur = PipSoftExit.softness(t);
            assert nextAlpha >= 0 && nextAlpha <= alpha;
            assert nextBlur <= 1 && nextBlur >= blur;
            assert alpha - nextAlpha < .002f && nextBlur - blur < .003f;
            alpha = nextAlpha;
            blur = nextBlur;
        }
        assert alpha == 0f && blur == 1f;
        assert PipSoftExit.radius(60, 0) == 0;
        assert PipSoftExit.radius(60, .5f) * PipSoftExit.opacity(.5f) >= 45f;
        assert PipSoftExit.radius(60, .75f) <= 180;
        assert PipSoftExit.radius(60, .75f) * PipSoftExit.opacity(.75f) >= 20f;
        assert PipSoftExit.softness(.5f) > .7f && PipSoftExit.opacity(.5f) > .5f;
        System.out.println("Close ownership and soft-focus curves passed");
    }
}
