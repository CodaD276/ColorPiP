import com.local.colorpip.ui.IosPipLayoutMetrics;

public final class IosPipLayoutCheck {
    public static void main(String[] args) {
        int checked = 0;
        for (int dir : new int[]{1, -1}) {
            IosPipLayoutMetrics previous = null;
            for (int i = 0; i <= 1060; i++) {
                int width = dir > 0 ? 140 + i : 1200 - i;
                int height = Math.round(width * 16f/9);
                previous = IosPipLayoutMetrics.compute(width, height, 3.5f, 26, 3, 0, true, previous);
                int diameter = previous.cornerBtnSizePx;
                if (diameter <= 2 * previous.cornerIconPadPx
                        || 2 * (previous.cornerMarginPx + diameter) > width)
                    throw new AssertionError("Corner controls overlap at " + width);
                if (width == 224 && (height != 398 || diameter != 91))
                    throw new AssertionError("Reduced diameter before using available margin");
            }
        }
        for (float density : new float[]{1f, 2.5f, 3.5f}) {
            for (float aspect : new float[]{0.75f, 1f, 16f / 9f, 2.4f}) {
                for (int width = 320; width <= 1320; width++) {
                    int height = Math.round(width / aspect);
                    IosPipLayoutMetrics m = IosPipLayoutMetrics.compute(width, height, density, 26f, 3, 0);
                    int inset = Math.round(m.trackHeightPx / 3f);
                    if (m.showProgressTrack && (m.trackHeightPx <= 2 * inset ||
                            m.trackHeightPx + m.trackBottomMarginPx >= height)) {
                        throw new AssertionError("Progress capsule at " + width + "x" + height);
                    }
                    if (m.showSkipButtons) {
                        float sideCenter = width * .5f - m.centerGapPx - (m.skipBtnSizePx + m.playBtnSizePx) * .5f;
                        if (sideCenter < m.skipBtnSizePx * .5f || Math.abs(sideCenter - width * .21f) > 1f) {
                            throw new AssertionError("Off-center transport row at " + width + "x" + height);
                        }
                    }
                    checked++;
                }
            }
        }
        for (float aspect : new float[]{9f/16f, 1f, 16f/9f, 2.4f}) {
            for (float fraction : new float[]{.58f, .745f, .91f}) {
                int[] box = com.local.colorpip.core.PipSizing.dimensions(2772, 1272, 2500, 1100,
                        aspect, fraction, 3.5f, 42f, false);
                IosPipLayoutMetrics m = IosPipLayoutMetrics.compute(box[0], box[1], 3.5f, 26, 3, 0);
                float mid = box[1]/2f + m.centerVerticalBiasPx;
                if (box[0]>2500 || box[1]>1100 || !m.showProgressTrack
                        || mid + m.playBtnSizePx*.5f >= box[1]-m.trackBottomMarginPx-m.trackHeightPx
                        || 2*m.cornerMarginPx+2*m.cornerBtnSizePx>=box[0])
                    throw new AssertionError("Landscape geometry, aspect " + aspect);
            }
        }
        IosPipLayoutMetrics m = IosPipLayoutMetrics.compute(176, 120, 1, 20, 3, 0);
        for (int width : new int[]{174,176,173,177}) {
            m = IosPipLayoutMetrics.compute(width,120,1,20,3,0,false,m);
            if (!m.showSkipButtons) throw new AssertionError("Skip buttons flickered");
        }
        System.out.println("Layout combinations checked: " + checked + " plus landscape & hysteresis");
    }
}
