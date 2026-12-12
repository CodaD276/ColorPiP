package com.local.colorpip.xposed;

import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Extends the installed Bilibili subtitle package's own layout and font rasterizer. */
final class ChronosSubtitleLayout {
    private static final String MARKER = "colorPipSubtitlePx";
    private static final String TRACK_MARKER = "colorPipResizeTracks";
    private static final String ENTRY = "res/src/danmaku/business/demand/entry_point/";
    private static Path lastPatched;

    private ChronosSubtitleLayout() {}

    static void install(ClassLoader loader) {
        Class<?> type = XposedHelpers.findClassIfExists("com.bilibili.cron.ChronosPackage", loader);
        if (type == null) return;
        final java.lang.reflect.Method sandbox;
        try {
            sandbox = type.getDeclaredMethod("nativeSandBoxDirectory", long.class);
            sandbox.setAccessible(true);
        } catch (ReflectiveOperationException ignored) {
            return;
        }
        XposedBridge.hookAllMethods(type, "nativeExtractContentsIfNeeded", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (!NativePipBridgeHook.bridgeEnabled() || !Boolean.TRUE.equals(param.getResult()) || param.args.length != 1) return;
                try {
                    Object directory = sandbox.invoke(param.thisObject, param.args[0]);
                    if (directory instanceof String) inspectDirectory((String) directory);
                } catch (Throwable e) {
                    Log.w("ColorPiPCC", "Chronos subtitle package was not patched", e);
                }
            }
        });
    }

    private static synchronized void inspectDirectory(String directory) throws Exception {
        File root = new File(directory).getCanonicalFile();
        if ("sandbox".equals(root.getName())) root = root.getParentFile();
        if (root == null || !root.getPath().contains("/tv.danmaku.bili/files/cron/")) return;
        Path entry = root.toPath().resolve(ENTRY);
        if (entry.equals(lastPatched)) return;
        Path mainPath = entry.resolve("index_main.js");
        Path workerPath = entry.resolve("@cronc.worker.dfm_script.js");
        if (!Files.isRegularFile(mainPath) || !Files.isRegularFile(workerPath)) return;
        String main = Files.readString(mainPath, StandardCharsets.UTF_8);
        String worker = Files.readString(workerPath, StandardCharsets.UTF_8);
        if (!main.contains(MARKER)) {
            main = replaceOne(main, "e|=this.updateSubtitleFontMode(A(t.font_mode)?t.font_mode:void 0)",
                    "e|=this.updateSubtitleFontMode(A(t.font_mode)?t.font_mode:void 0),"
                    + "e|=(A(t.colorpip_subtitle_px)&&this._userInfo." + MARKER + "!==t.colorpip_subtitle_px"
                    + "?(this._userInfo." + MARKER + "=t.colorpip_subtitle_px,4):0)");
            main = replaceOne(main, "subtitleFontMode:Z.instance.subtitleConfig.info.fontMode",
                    "subtitleFontMode:Z.instance.subtitleConfig.info.fontMode,"
                    + MARKER + ":Z.instance.subtitleConfig.info." + MARKER);
        }
        if (!worker.contains(MARKER)) {
            worker = replaceOne(worker, "this._fontMode=t,this.applyRendererConfig(this._mainRenderer",
                    "this._fontMode=t,this." + MARKER + "=e.json." + MARKER + "||0,"
                    + "this.applyRendererConfig(this._mainRenderer");
            String nativeLayout = "e.maxLayoutWidth=this.renderMaxLayoutWidth(t),e.factor=this.rendererFactor(s)";
            String otherStyle = ",globalThis.__bilSubtitleStyle.apply(e)";
            if (worker.contains(nativeLayout + otherStyle)) nativeLayout += otherStyle;
            worker = replaceOne(worker, nativeLayout, nativeLayout
                    + ",this.applyColorPipSubtitle(e,t)");
            worker = replaceOne(worker, "handleOnVideoFrameChanged(e){var i;const t=e.json.videoFrame",
                    "applyColorPipSubtitle(r,secondary){if(this." + MARKER + ">0&&r.factor>0)"
                    + "{r.fontSize=this." + MARKER + "*(secondary ? .90 : 1)/r.factor;}}"
                    + "handleOnVideoFrameChanged(e){var i;const t=e.json.videoFrame");
        }
        if (main == null || worker == null) return;
        if (!main.contains(TRACK_MARKER) || !worker.contains("colorPipRebaseTrackCache")) {
            String tracksMain = patchMainTrackContinuity(main);
            String tracksWorker = patchWorkerTrackContinuity(worker);
            if (tracksMain != null && tracksWorker != null) {
                main = tracksMain;
                worker = tracksWorker;
            } else {
                Log.w("ColorPiPCC", "Bilibili track continuity anchors do not match");
            }
        }

        // Only update the extracted executable scripts once, before Chronos starts them.
        // The companion module's own injected font, color and background style is left intact.
        writeIfChanged(workerPath, worker);
        writeIfChanged(mainPath, main);
        lastPatched = entry;
        Log.i("ColorPiPCC", "Bilibili native subtitle layout enabled");
    }

    private static String patchMainTrackContinuity(String source) {
        if (source.contains(TRACK_MARKER)) return source;
        // A resize refreshes the native formatter without seeking back over active comments.
        source = replaceOne(source,
                "i.setMessageHandler(\"OnVideoSizeChanged\",t=>(this.onVideoFrameChanged(t.args,\"OnVideoSizeChanged\"),new pt))",
                "i.setMessageHandler(\"OnVideoSizeChanged\",t=>(globalThis.colorPipTrackViewport=t.args?.colorpip_track_viewport===true,this.onVideoFrameChanged(t.args,\"OnVideoSizeChanged\"),new pt))");
        source = replaceOne(source,
                "onFormatterAreaChanged(i,t=!0){var e;",
                "onFormatterAreaChanged(i,t=!0){var e;if(globalThis.colorPipTrackViewport&&(i.startsWith(\"DrawableSize:\")||i.startsWith(\"VisibleRect:\")||globalThis.colorPipResizeConfig&&i.startsWith(\"Occupancy:\")))t=false;");
        source = replaceOne(source,
                "density:t,factor:s,restart:i};",
                "density:t,factor:s,restart:i,colorPipKeepTracks:!!globalThis.colorPipTrackViewport&&!i};");
        source = replaceOne(source,
                "Z.instance.isRevision&&(Z.instance.danmakuConfig.updateByLocal(i),Y(i)&&Z.instance.subtitleConfig.updateByLocal(i[this._subtitleConfigKey]))",
                "if(Z.instance.isRevision){const previous=globalThis.colorPipResizeConfig;globalThis.colorPipResizeConfig=!!globalThis.colorPipTrackViewport&&i?.colorpip_resize_config===true;try{Z.instance.danmakuConfig.updateByLocal(i),Y(i)&&Z.instance.subtitleConfig.updateByLocal(i[this._subtitleConfigKey]);}finally{globalThis.colorPipResizeConfig=previous;}}");
        source = replaceOne(source,
                "strokeWidth:e.strokeWidth}},void 0,this.dmDriver.providerTokens),this.dmDriver.seekTo(Math.max(this.dmDriver.currentTime,0),\"CHANGE_DM_PREFERENCE\")",
                "strokeWidth:e.strokeWidth,colorPipKeepTracks:!!globalThis.colorPipResizeConfig}},void 0,this.dmDriver.providerTokens),globalThis.colorPipResizeConfig||this.dmDriver.seekTo(Math.max(this.dmDriver.currentTime,0),\"CHANGE_DM_PREFERENCE\")");
        source = replaceOne(source,
                "onDrawableSizeChanged(i){super.onDrawableSizeChanged(i),this.clearOnScreen(\"OnDrawableSizeChanged\")}",
                "onDrawableSizeChanged(i){const old=this._size;super.onDrawableSizeChanged(i);if(globalThis.colorPipTrackViewport&&this.name===\"common\"&&old?.[0]>0&&old[1]>0&&i[0]>0&&i[1]>0){this._danmakuDisplayer.colorPipResizeTracks(old,i);}else{this.clearOnScreen(\"OnDrawableSizeChanged\");}}");
        source = replaceOne(source,
                "(i&2||i&32)&&(this.clearOnScreen(\"OnDanmakuConfigChanged\"),this._danmakuDisplayer.duration=t.duration)",
                "(i&2||i&32)&&((this.name===\"common\"&&globalThis.colorPipResizeConfig)||this.clearOnScreen(\"OnDanmakuConfigChanged\"),this._danmakuDisplayer.duration=t.duration)");
        return replaceOne(source, "set superViewSize(t){this._selfBounds.size=t,",
                String.join("\n",
                        "colorPipResizeTracks(oldSize,newSize){",
                        "  const sx=newSize[0]/oldSize[0], sy=newSize[1]/oldSize[1];",
                        "  if(sx===1&&sy===1)return;",
                        "  const now=this._context.dmDriver.currentTime;",
                        "  let kept=0;",
                        "  this.forEach(view=>{",
                        "    if(!(view instanceof Pe)||view.isReleased())return;",
                        "    const layout=view.meta.layoutInfo, mode=layout.mode;",
                        "    if(mode!==1&&mode!==4&&mode!==5&&mode!==6)return;",
                        "    const position=view.position, scale=view.scale;",
                        "    if(!ri(position)||!ri(scale))return;",
                        "    const until=view.meta.progress+(layout.duration??this._duration);",
                        "    if(until<=now)return;",
                        "    view.position=[position[0]*sx,position[1]*sy];",
                        "    view.scale=[scale[0]*sx,scale[1]*sy];",
                        "    if(mode===1||mode===6){",
                        "      const width=view.size[0]*view.scale[0], anchor=view.anchorPoint[0];",
                        "      const end=mode===1?(anchor-1)*width:newSize[0]+anchor*width;",
                        "      const move=cron.Action.moveXTo(end,until-Math.max(now,view.meta.progress));",
                        "      const action=view.meta.progress>now?cron.Action.sequence([cron.Action.waitForDuration(view.meta.progress-now),move]):move;",
                        "      view.removeAction(Pe.MOVEMENT_KEY);",
                        "      view.runAction(action,Pe.MOVEMENT_KEY,()=>{view.removeFromSuperView();view.release();});",
                        "    }",
                        "    kept++;",
                        "  });",
                        "  m.i(\"[ColorPiPTracks] retained=\"+kept+\" size=\"+newSize.join(\"x\"));",
                        "}",
                        "set superViewSize(t){this._selfBounds.size=t,"));
    }

    private static String patchWorkerTrackContinuity(String source) {
        if (source.contains("colorPipRebaseTrackCache")) return source;
        // Keep native collision reservations in the same coordinate space as the retained views.
        source = replaceOne(source,
                "onDisplayedAreaChanged(e){var l;const t=e.commonDanmakuDisplayedArea;",
                "onDisplayedAreaChanged(e){var l;if(e.colorPipKeepTracks&&this._drawableSize?.[0]>0&&this._drawableSize[1]>0&&e.drawableArea?.width>0&&e.drawableArea.height>0){this._compositor.obtainFormatter(\"common\")?.colorPipRebaseTrackCache?.(e.drawableArea.width/this._drawableSize[0],e.drawableArea.height/this._drawableSize[1]);}const t=e.commonDanmakuDisplayedArea;");
        source = replaceOne(source,
                "this._compositor.updateFormatterConfig(void 0,s,i),this._stream.restart(),this._stream.duration=i,this.clearRetainer()",
                "this._compositor.updateFormatterConfig(void 0,s,i),this._stream.duration=i,e.colorPipKeepTracks||(this._stream.restart(),this.clearRetainer())");
        return replaceOne(source, "set visibleArea(e){this._bottomCache.visibleArea=e}",
                String.join("\n",
                        "colorPipRebaseTrackCache(sx,sy){",
                        "  if(sx===1&&sy===1)return;",
                        "  for(const cache of [this._topCache,this._bottomCache,this._l2RCache,this._r2LCache]){",
                        "    for(const item of cache.cacheList){",
                        "      item.posY*=sy;",
                        "      item.width*=sx;",
                        "      item.height*=sy;",
                        "    }",
                        "    cache._overlapRandomYList=[];",
                        "  }",
                        "}",
                        "set visibleArea(e){this._bottomCache.visibleArea=e}"));
    }

    private static String replaceOne(String source, String anchor, String replacement) {
        if (source == null) return null;
        int first = source.indexOf(anchor);
        if (first < 0 || source.indexOf(anchor, first + anchor.length()) >= 0) return null;
        return source.substring(0, first) + replacement + source.substring(first + anchor.length());
    }

    private static void writeIfChanged(Path path, String updated) throws Exception {
        if (Files.readString(path, StandardCharsets.UTF_8).equals(updated)) return;
        Path staged = Files.createTempFile(path.getParent(), "colorpip-caption", ".tmp");
        try {
            Files.writeString(staged, updated, StandardCharsets.UTF_8);
            Files.move(staged, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
