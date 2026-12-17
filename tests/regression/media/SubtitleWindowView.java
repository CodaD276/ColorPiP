package com.google.android.libraries.youtube.player.subtitles.ui;

import android.content.Context;
import android.widget.FrameLayout;

// Contract fixture only. Distinct method and field names from the observed player.
public final class SubtitleWindowView extends FrameLayout {
    public float current;
    public SubtitleWindowView(Context context) { super(context); }
    public void acceptSize(float sp) { current = sp; }
}
