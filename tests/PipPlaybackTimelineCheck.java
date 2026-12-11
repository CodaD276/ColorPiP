import com.local.colorpip.core.PipPlaybackTimeline;

public final class PipPlaybackTimelineCheck {
    private static void equal(long expected, long actual) {
        if (expected != actual) throw new AssertionError("expected " + expected + ", got " + actual);
    }

    public static void main(String[] args) {
        PipPlaybackTimeline time = new PipPlaybackTimeline();
        long first = time.bind("bili", "episode-a");
        equal(1200, time.position(1000, 100, 200, 2f, true));
        equal(1000, time.position(1000, 100, 200, 1f, false));
        equal(1000, time.position(1000, 100, 200, 0f, true));
        equal(1000, time.position(1000, 0, 200, 1f, true));
        time.recordSeek(first, 9000, 300, 100);
        equal(9000, time.position(1000, 100, 400, 1f, false));
        equal(9100, time.position(1000, 100, 400, 1f, true));
        equal(9060, time.position(9000, 340, 400, 1f, true));

        time.recordSeek(first, 9000, 450, 340);
        time.bind("bili", "episode-b");
        equal(650, time.position(500, 350, 500, 1f, true));
        time.recordSeek(first, 9000, 500, 350);
        equal(750, time.position(500, 350, 600, 1f, true));
        long current = time.bind("bili", "episode-b");
        time.recordSeek(current, 8000, 550, 350);
        time.newTask();
        time.bind("bili", "episode-b");
        equal(850, time.position(500, 350, 700, 1f, true));
        equal(0, time.position(-1, 350, 700, 1f, true));
        current = time.bind("bili", "next");
        time.recordSeek(current, 20000, 1000, 850);
        equal(20100, time.position(4000, 1050, 1100, 1f, true));
        equal(20000, time.position(-1, 1090, 1120, 0f, false));
        time.recordSeek(current, 3000, 1150, 1100);
        equal(3000, time.position(20100, 1160, 1200, 1f, false));
        equal(3012, time.position(3012, 1250, 1300, 1f, false));
        time.recordSeek(current, 80000, 2000, 1250);
        equal(3012, time.position(3012, 2010, 3500, 1f, false));
        System.out.println("Playback timeline checks passed");
    }
}
