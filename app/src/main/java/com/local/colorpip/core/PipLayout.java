package com.local.colorpip.core;

import java.util.Arrays;
import static com.local.colorpip.core.PipConstants.*;

/** Immutable settings. Anchors use available travel, offsets use the window axes. */
public final class PipLayout {
    public static final int MIN = 0, SIZE = 1, MAX = 2, RADIUS = 3, X = 4, Y = 5;
    public static final int CLOSE = 1, EXPAND = 2, BACK = 3, PLAY = 4, FORWARD = 5, TRACK = 6;
    public static final int THICKNESS = 24, SYSTEM = -1;
    private static final String[] KEYS = new String[THICKNESS + 1];
    static {
        KEYS[MIN] = KEY_MIN_WIDTH_PCT;
        KEYS[SIZE] = KEY_DEFAULT_WIDTH_PCT;
        KEYS[MAX] = KEY_MAX_WIDTH_PCT;
        KEYS[RADIUS] = KEY_CORNER_RADIUS_DP;
        KEYS[X] = "layout_anchor_x";
        KEYS[Y] = "layout_anchor_y";
        String[] names = {"", "close", "expand", "back", "play", "forward", "track"};
        String[] axes = {"scale", "x", "y"};
        for (int i = CLOSE; i <= TRACK; i++)
            for (int d = 0; d < 3; d++)
                KEYS[scale(i) + d] = "layout_" + names[i] + "_" + axes[d];
        KEYS[THICKNESS] = "layout_track_thickness";
    }

    public static int scale(int object) { return 6 + (object - 1) * 3; }
    public static boolean anchor(int i) { return i == X || i == Y; }
    public static boolean offset(int i) { return i >= scale(CLOSE) && i % 3 != 0; }
    public static int low(int i) {
        if (i <= MAX) return PipSizing.MIN_PERCENT;
        if (i <= Y) return 0;
        return offset(i) ? -90 : i >= scale(TRACK) ? 40 : 65;
    }
    public static int high(int i) {
        if (i <= Y) return i == RADIUS ? 36 : 100;
        return offset(i) ? 90 : i == scale(TRACK) ? 115 : 155;
    }
    public static int initial(int i) {
        switch (i) {
            case MIN: return DEFAULT_MIN_WIDTH_PCT;
            case SIZE: return DEFAULT_WIDTH_PCT;
            case MAX: return DEFAULT_MAX_WIDTH_PCT;
            case RADIUS: return DEFAULT_CORNER_RADIUS_DP;
            case X: case Y: return SYSTEM;
            default: return offset(i) ? 0 : 100;
        }
    }
    static String key(String pkg, int i) {
        if (pkg == null || i == MIN || i == MAX) return KEYS[i];
        return appKey(pkg, i == RADIUS ? SUFFIX_CORNER_DP : ":" + KEYS[i]);
    }

    static String landscapeKey(String pkg, int i) {
        String key = "landscape_" + KEYS[i];
        return pkg == null ? key : appKey(pkg, ":" + key);
    }

    static int[] readLandscape(PipConfig.Values prefs, String pkg) {
        int[] ratios = new int[3];
        int found = 0;
        for (int i = MIN; i <= MAX; i++) {
            ratios[i] = prefs.number(landscapeKey(pkg, i), -1, PipSizing.MIN_PERCENT, 100);
            if (ratios[i] >= 0) found++;
        }
        if (found == 0) return null;
        if (found == 3 && ordered(ratios)) return ratios;
        if (prefs.unchecked != null) throw new IllegalArgumentException("landscape limits");
        return null;
    }

    static boolean ordered(int[] ratios) {
        return ratios.length == 3 && ratios[MIN] >= PipSizing.MIN_PERCENT && ratios[MAX] <= 100
                && ratios[MIN] <= ratios[SIZE] && ratios[SIZE] <= ratios[MAX];
    }

    private final int[] values;
    public final boolean customControls;

    private PipLayout(int[] data) {
        values = data;
        boolean changed = false;
        for (int i = scale(CLOSE); i <= THICKNESS; i++) changed |= data[i] != initial(i);
        customControls = changed;
    }

    static PipLayout read(PipConfig.Values prefs, String pkg, int min, int size, int max, int radius) {
        int[] data = new int[KEYS.length];
        data[MIN] = min;
        data[SIZE] = size;
        data[MAX] = max;
        data[RADIUS] = radius;
        for (int i = X; i <= THICKNESS; i++) {
            int value = initial(i);
            if (prefs != null) {
                int floor = anchor(i) ? SYSTEM : low(i);
                value = prefs.number(KEYS[i], value, floor, high(i));
                if (pkg != null) value = prefs.number(key(pkg, i), value, floor, high(i));
            }
            data[i] = value;
        }
        return new PipLayout(data);
    }

    public int get(int index) { return values[index]; }
    public int[] snapshot() { return values.clone(); }
    public static PipLayout restore(int[] data) {
        if (data == null || data.length != KEYS.length || data[MIN] > data[SIZE] || data[SIZE] > data[MAX])
            return null;
        for (int i = 0; i < data.length; i++)
            if (data[i] > high(i) || (data[i] < low(i) && !(anchor(i) && data[i] == SYSTEM))) return null;
        return new PipLayout(data.clone());
    }

    public PipLayout with(int index, int value, boolean perApp) {
        if (perApp && (index == MIN || index == MAX)) throw new IllegalArgumentException("global limits");
        if (index == SIZE && perApp) value = Math.max(values[MIN], Math.min(values[MAX], value));
        else if (!anchor(index) || value != SYSTEM) value = Math.max(low(index), Math.min(high(index), value));
        if (values[index] == value) return this;
        int[] next = snapshot();
        if (index <= MAX) PipSizing.moveRatio(next, index, value);
        else next[index] = value;
        return new PipLayout(next);
    }

    public int position(int axis, int start, int end, int system) {
        int pct = get(axis);
        return pct == SYSTEM ? system : start + Math.round((end - start) * (pct / 100f));
    }

    @Override public int hashCode() { return Arrays.hashCode(values); }
    @Override public boolean equals(Object other) {
        return other instanceof PipLayout && Arrays.equals(values, ((PipLayout) other).values);
    }
}
