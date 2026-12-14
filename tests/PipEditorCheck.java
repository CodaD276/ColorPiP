package com.local.colorpip.core;

import com.local.colorpip.ui.ControlLayout;
import com.local.colorpip.ui.IosPipLayoutMetrics;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;

import static com.local.colorpip.core.PipLayout.*;

public final class PipEditorCheck {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static PipConfig resolve(Map<String, Object> values, String pkg) {
        return PipConfig.resolve(new PipConfig.Values(values, null), pkg);
    }

    public static void main(String[] args) {
        Map<String, Object> saved = new HashMap<>();
        saved.put(PipConstants.KEY_MIN_WIDTH_PCT, 58);
        saved.put(PipConstants.KEY_DEFAULT_WIDTH_PCT, 65);
        saved.put(PipConstants.KEY_MAX_WIDTH_PCT, 91);
        PipLayout original = resolve(saved, null).layout;
        check(original.position(X, 30, 450, 78) == 78);
        check(original.with(X, 25, false).position(X, 30, 450, 0) == 135);
        check(original.with(Y, 100, false).position(Y, -5, 701, 0) == 701);
        check(!original.customControls);
        check(original.with(SIZE, 99, true).get(SIZE) == 91);
        check(original.with(SIZE, 22, true).get(SIZE) == 58);
        PipLayout raised = original.with(MIN, 70, false);
        check(raised.get(SIZE) == 70 && raised.get(MAX) == 91);
        check(raised.with(MIN, 22, false).get(SIZE) == 70);
        int ratios = 0;
        for (int min = 16; min <= 100; min += 3)
            for (int size = min; size <= 100; size += 3)
                for (int max = size; max <= 100; max += 3)
                    for (int index = 0; index < 3; index++)
                        for (int next = 16; next <= 100; next++) {
                            int[] triple = {min, size, max};
                            int[] before = triple.clone();
                            PipSizing.moveRatio(triple, index, next);
                            check(triple[0] <= triple[1] && triple[1] <= triple[2]);
                            check(triple[index] == next);
                            for (int j = 0; j < 3; j++) {
                                if (j < index && before[j] <= next || j > index && before[j] >= next)
                                    check(triple[j] == before[j]);
                            }
                            ratios++;
                        }
        String pkg = "org.example.player";
        saved.put(PipLayout.key(null, scale(PLAY)), 114);
        saved.put(PipLayout.key(pkg, scale(PLAY)), 87);
        saved.put(PipLayout.key(pkg, RADIUS), 12);
        check(resolve(saved, pkg).layout.get(scale(PLAY)) == 114);
        saved.put(PipConstants.appKey(pkg, PipConstants.SUFFIX_OVERRIDE), true);
        check(resolve(saved, pkg).layout.get(scale(PLAY)) == 87);
        check(resolve(saved, pkg).cornerRadiusDp == 12);
        check(resolve(saved, "org.example.other").layout.get(scale(PLAY)) == 114);
        saved.put(PipConstants.KEY_MENU_STYLE, PipConstants.MENU_STYLE_CLASSIC);
        check(!resolve(saved, pkg).menuOpticsEnabled());
        check(resolve(saved, pkg).layout.get(scale(PLAY)) == 87);
        for (int i = X; i <= THICKNESS; i++) {
            PipLayout changed = original.with(i, high(i), false);
            check(PipLayout.restore(changed.snapshot()).equals(changed));
            check(original.equals(changed.with(i, initial(i), false)));
            int[] invalid = changed.snapshot();
            invalid[i]++;
            check(PipLayout.restore(invalid) == null);
            Map<String, Object> values = new HashMap<>(saved);
            values.put(PipLayout.key(pkg, i), high(i) + 1);
            try {
                PipConfig.resolve(new PipConfig.Values(values, new HashSet<>(values.keySet())), pkg);
                throw new AssertionError("accepted invalid layout field " + i);
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().equals(PipLayout.key(pkg, i)));
            }
        }

        int layouts = 0, adapted = 0;
        Random random = new Random(20261213);
        for (float d : new float[]{1, 2, 2.625f, 3.5f, 4})
            for (float ar : new float[]{.42f, .5625f, 1f, 16f/9f, 21f/9f, 2.39f})
                for (int width = 64; width <= 640; width += 4)
                    for (int count : new int[]{1, 3}) {
                        int w = Math.round(width*d), h = Math.max(Math.round(48*d), Math.round(w / ar));
                        PipLayout draft = original.with(RADIUS, random.nextInt(37), false);
                        IosPipLayoutMetrics m = IosPipLayoutMetrics.compute(w, h, d, draft.get(RADIUS),
                                count, 0, true, null);
                        ControlLayout normal = new ControlLayout(m, draft, d);
                        check(normal.get(CLOSE).x == m.cornerMarginPx && normal.get(EXPAND).w == m.cornerBtnSizePx);
                        check(normal.get(PLAY).w == m.playBtnSizePx);
                        check(normal.get(PLAY).y == (h - m.playBtnSizePx) / 2 + m.centerVerticalBiasPx);
                        for (int i = scale(CLOSE); i <= THICKNESS; i++)
                            draft = draft.with(i, initial(i) + random.nextInt(51) - 25, false);
                        ControlLayout adjusted = new ControlLayout(m, draft, d);
                        check((adjusted.get(BACK) != null) == m.showSkipButtons);
                        check((adjusted.get(FORWARD) != null) == m.showSkipButtons);
                        check((adjusted.get(TRACK) != null) == m.showProgressTrack);
                        for (int i = CLOSE; i <= TRACK; i++) {
                            ControlLayout.Box b = adjusted.get(i);
                            if (b == null) continue;
                            check(b.x >= 0 && b.y >= 0 && b.right() <= w && b.bottom() <= h);
                            if (adjusted.adapted(i)) {
                                check(b.x == normal.get(i).x && b.w == normal.get(i).w);
                                adapted++;
                            }
                            for (int j = i + 1; j <= TRACK; j++) {
                                ControlLayout.Box other = adjusted.get(j);
                                if (other == null) continue;
                                if (b.right() > other.x && b.x < other.right() && b.bottom() > other.y && b.y < other.bottom()) {
                                    ControlLayout.Box a0 = normal.get(i), b0 = normal.get(j);
                                    check(a0.right() > b0.x && a0.x < b0.right() && a0.bottom() > b0.y && a0.y < b0.bottom());
                                }
                            }
                        }
                        layouts++;
                    }
        check(adapted > 0);
        System.out.println("Editor: " + ratios + " crossings, " + layouts + " layouts, " + adapted
                + " adaptations, reset, invalid values, legacy and per-app scope passed.");
    }
}
