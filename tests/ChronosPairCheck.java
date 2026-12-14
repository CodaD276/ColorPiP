package com.local.colorpip.xposed;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;

/** Synthetic structure only. No player package or extracted script is used. */
public class ChronosPairCheck {
    private static final String MAIN = "i.setMessageHandler(\"OnVideoSizeChanged\",t=>(this.onVideoFrameChanged(t.args,\"OnVideoSizeChanged\"),new pt))"
            + "\n" + "onFormatterAreaChanged(i,t=!0){var e;"
            + "\n" + "density:t,factor:s,restart:i};"
            + "\n" + "Z.instance.isRevision&&(Z.instance.danmakuConfig.updateByLocal(i),Y(i)&&Z.instance.subtitleConfig.updateByLocal(i[this._subtitleConfigKey]))"
            + "\n" + "strokeWidth:e.strokeWidth}},void 0,this.dmDriver.providerTokens),this.dmDriver.seekTo(Math.max(this.dmDriver.currentTime,0),\"CHANGE_DM_PREFERENCE\")"
            + "\n" + "onDrawableSizeChanged(i){super.onDrawableSizeChanged(i),this.clearOnScreen(\"OnDrawableSizeChanged\")}"
            + "\n" + "(i&2||i&32)&&(this.clearOnScreen(\"OnDanmakuConfigChanged\"),this._danmakuDisplayer.duration=t.duration)"
            + "\n" + "set superViewSize(t){this._selfBounds.size=t,";
    private static final String WORKER = "onDisplayedAreaChanged(e){var l;const t=e.commonDanmakuDisplayedArea;"
            + "\n" + "this._compositor.updateFormatterConfig(void 0,s,i),this._stream.restart(),this._stream.duration=i,this.clearRetainer()"
            + "\n" + "set visibleArea(e){this._bottomCache.visibleArea=e}";

    private static final String MAIN_LAYOUT =
            "e|=this.updateSubtitleFontMode(A(t.font_mode)?t.font_mode:void 0)\n"
            + "subtitleFontMode:Z.instance.subtitleConfig.info.fontMode\n";
    private static final String WORKER_LAYOUT =
            "this._fontMode=t,this.applyRendererConfig(this._mainRenderer\n"
            + "e.maxLayoutWidth=this.renderMaxLayoutWidth(t),e.factor=this.rendererFactor(s),"
            + "globalThis.__bilSubtitleStyle.apply(e)\n"
            + "handleOnVideoFrameChanged(e){var i;const t=e.json.videoFrame\n";
    private static final String PLAYER =
            "class Pe{};Pe.MOVEMENT_KEY=0;const ri=x=>!!x;\n"
            + "cron.Action.moveXTo();cron.Action.sequence();cron.Action.waitForDuration();\n";
    private static final String CACHE =
            "this._topCache.cacheList;this._bottomCache;this._r2LCache;this._l2RCache;"
            + "this._overlapRandomYList;this._compositor.obtainFormatter();\n";

    public static void main(String[] args) throws Exception {
        byte[] packet = {1, 0, 0, 0, 4, '[', '{', '}', ']', -1, 7};
        ChronosFrame frame = ChronosFrame.parse(packet);
        assert frame != null && "{}".equals(frame.json);
        assert java.util.Arrays.equals(packet, ChronosFrame.encode(frame, frame.json));
        assert ChronosFrame.parse(new byte[]{1,127,-1,-1,-1,123,125}) == null;
        assert ChronosFrame.parse(new byte[]{1,0,0,0,3,123,125}) == null;
        assert ChronosFrame.parse(new byte[65537]) == null;
        String payload = "{\"type\":\"字幕\"}";
        assert payload.equals(ChronosFrame.parse(ChronosFrame.encode(frame, payload)).json);
        String main = PLAYER + MAIN_LAYOUT + MAIN;
        String worker = CACHE + WORKER_LAYOUT + WORKER;
        String[] pair = ChronosSubtitleLayout.prepare(main, worker);
        assert pair != null && pair[0].contains("colorPipResizeTracks");
        assert pair[1].contains("globalThis.__bilSubtitleStyle.apply(e),this.applyColorPipSubtitle(e,t)");
        assert java.util.Arrays.equals(pair, ChronosSubtitleLayout.prepare(pair[0], pair[1]));
        assert ChronosSubtitleLayout.prepare(pair[0], worker) == null;
        assert ChronosSubtitleLayout.prepare(main, pair[1]) == null;
        for (String name : new String[]{"class Pe", "const ri", "Pe.MOVEMENT_KEY", "cron.Action.moveXTo",
                "cron.Action.waitForDuration", "cron.Action.sequence"}) {
            assert ChronosSubtitleLayout.prepare(main.replace(name, "renamed"), worker) == null;
        }
        for (String name : new String[]{"_r2LCache", "_topCache", ".cacheList", ".obtainFormatter("}) {
            assert ChronosSubtitleLayout.prepare(main, worker.replace(name, "renamed")) == null;
        }
        for (String anchor : (MAIN_LAYOUT + MAIN).split("\n")) {
            assert ChronosSubtitleLayout.prepare(main.replace(anchor, ""), worker) == null;
            assert ChronosSubtitleLayout.prepare(main + anchor, worker) == null;
        }
        for (String anchor : (WORKER_LAYOUT + WORKER).split("\n")) {
            assert ChronosSubtitleLayout.prepare(main, worker.replace(anchor, "")) == null;
            assert ChronosSubtitleLayout.prepare(main, worker + anchor) == null;
        }

        Path dir = Files.createTempDirectory("colorpip-pair");
        Path a = dir.resolve("main.js"), b = dir.resolve("worker.js");
        try {
            Files.writeString(a, main);
            Files.writeString(b, worker);
            for (Path fail : new Path[]{a,b}) {
                try {
                    ChronosScriptPair.install(a, b, main, worker, pair, (src, dst) -> {
                        if (dst.equals(fail)) throw new IOException("simulated failure");
                        Files.move(src, dst, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    });
                    throw new AssertionError("commit succeeded despite injected fault");
                } catch (IOException expected) {
                    assert "simulated failure".equals(expected.getMessage());
                    assert Files.readString(a).equals(main) && Files.readString(b).equals(worker);
                }
            }
            ChronosScriptPair.install(a, b, main, worker, pair);
            assert Files.readString(a).equals(pair[0]) && Files.readString(b).equals(pair[1]);
            try {
                ChronosScriptPair.install(a, b, main, worker, pair);
                throw new AssertionError("stale inputs");
            } catch (IOException changed) {
                assert changed.getMessage().contains("changed");
            }
        } finally {
            Files.deleteIfExists(a);
            Files.deleteIfExists(b);
            try (java.util.stream.Stream<Path> files = Files.list(dir)) {
                assert files.findAny().isEmpty() : "staging file left after commit";
            }
            try { Files.delete(dir); }
            catch (java.nio.file.DirectoryNotEmptyException pendingDelete) {
                // Windows can briefly retain a delete-pending directory entry.
                dir.toFile().deleteOnExit();
            }
        }
        System.out.println("Chronos pair: 16 anchor pairs, dependencies, companion style, replay and rollback passed");
    }
}
