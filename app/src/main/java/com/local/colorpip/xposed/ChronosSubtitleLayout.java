package com.local.colorpip.xposed;

import android.util.Log;

import java.io.File;
import java.lang.reflect.Method;
import java.util.WeakHashMap;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/** Extends the installed Bilibili subtitle package's own layout and font rasterizer. */
final class ChronosSubtitleLayout {
    private static final String MARKER = "colorPipSubtitlePx";
    private static final String TRACK_MARKER = "colorPipResizeTracks";
    private static final String ENTRY = "res/src/danmaku/business/demand/entry_point/";
    private static final Pattern PLAYER_VIEW = Pattern.compile(
            "\\b(?:class\\s+Pe\\b|Pe\\s*=\\s*class\\b)");
    private static final Pattern VECTOR = Pattern.compile(
            "\\b(?:function\\s+ri\\s*\\(|ri\\s*=\\s*(?:function\\b|(?:\\([^)]*\\)|[\\w$]+)\\s*=>))");

    // The host can preload a second player. Evidence belongs to a package and its
    // engine pointer. Neither map retains a player, package, path or script text.
    static final class Scripts { volatile Boolean matched; }
    private static final Object scriptFiles = new Object();
    private static final WeakHashMap<Object, Scripts> packages = new WeakHashMap<>();
    private static final WeakHashMap<Object, Binding> engines = new WeakHashMap<>();
    private static final class Binding {
        final long pointer;
        final Scripts scripts;

        Binding(long pointer, Scripts scripts) {
            this.pointer = pointer;
            this.scripts = scripts;
        }
    }

    static synchronized Scripts scripts(Object engine, long pointer) {
        Binding binding = engines.get(engine);
        return binding != null && binding.pointer == pointer ? binding.scripts : null;
    }

    static synchronized void bind(Object engine, long pointer, Scripts scripts) {
        if (scripts == null) engines.remove(engine);
        else engines.put(engine, new Binding(pointer, scripts));
    }

    private static synchronized Scripts packageScripts(Object source) {
        return packages.computeIfAbsent(source, ignored -> new Scripts());
    }

    private ChronosSubtitleLayout() {}

    static void install(ClassLoader loader) {
        Class<?> type = XposedHelpers.findClassIfExists("com.bilibili.cron.ChronosPackage", loader);
        Class<?> engine = XposedHelpers.findClassIfExists("com.bilibili.cron.ChronosEngine", loader);
        if (type == null || engine == null) return;
        final Method sandbox;
        final java.lang.reflect.Field pointer;
        try {
            sandbox = type.getDeclaredMethod("nativeSandBoxDirectory", long.class);
            sandbox.setAccessible(true);
            pointer = type.getDeclaredField("nativePtr");
            pointer.setAccessible(true);
        } catch (ReflectiveOperationException ignored) {
            return;
        }
        XposedBridge.hookAllMethods(type, "nativeExtractContentsIfNeeded", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length != 1 || !(param.args[0] instanceof Long)) return;
                Scripts pair = packageScripts(param.thisObject);
                pair.matched = null;
                if (NativePipBridgeHook.bridgeEnabled() && Boolean.TRUE.equals(param.getResult()))
                    inspect(pair, sandbox, param.thisObject, (Long)param.args[0], true);
            }
        });
        // Both the boolean and callback signatures start with (pointer, package, entry).
        XposedBridge.hookAllMethods(engine, "nativeRunPackage", new XC_MethodHook() {
            @Override protected void afterHookedMethod(MethodHookParam param) {
                if (param.args.length < 2 || !(param.args[0] instanceof Long) || !type.isInstance(param.args[1])) return;
                long ptr = (Long)param.args[0];
                if (param.getThrowable() != null || Boolean.FALSE.equals(param.getResult())
                        || !NativePipBridgeHook.bridgeEnabled()) {
                    bind(param.thisObject, ptr, null);
                    return;
                }
                Object source = param.args[1];
                Scripts pair = packageScripts(source);
                // A cached package can skip extraction after process restart.
                // Only recognize a complete, already patched pair on this path.
                if (pair.matched == null) {
                    try {
                        inspect(pair, sandbox, source, pointer.getLong(source), false);
                    } catch (IllegalAccessException ignored) {}
                }
                bind(param.thisObject, ptr, pair);
            }
        });
    }

    private static void inspect(Scripts pair, Method sandbox, Object source, long ptr, boolean install) {
        if (ptr == 0L) return;
        try {
            Object directory = sandbox.invoke(source, ptr);
            if (directory instanceof String) {
                synchronized (scriptFiles) {
                    pair.matched = inspectDirectory((String) directory, install);
                }
            }
        } catch (Throwable e) {
            Log.w("ColorPiPCC", "Chronos subtitle package could not be verified");
        }
    }

    static Boolean inspectDirectory(String directory, boolean install) throws Exception {
        File root = new File(directory).getCanonicalFile();
        if ("sandbox".equals(root.getName())) root = root.getParentFile();
        if (root == null || !root.getPath().replace(File.separatorChar, '/').contains("/tv.danmaku.bili/files/cron/")) return null;
        Path entry = root.toPath().resolve(ENTRY);
        Path mainPath = entry.resolve("index_main.js");
        Path workerPath = entry.resolve("@cronc.worker.dfm_script.js");
        // Other Chronos packages (gifts, etc.) do not carry the on-demand entry.
        if (!Files.isDirectory(entry)) return null;
        if (!Files.isRegularFile(mainPath) || !Files.isRegularFile(workerPath)
                || !mainPath.toRealPath().startsWith(root.toPath())
                || !workerPath.toRealPath().startsWith(root.toPath())) return null;
        String main = Files.readString(mainPath, StandardCharsets.UTF_8);
        String worker = Files.readString(workerPath, StandardCharsets.UTF_8);
        String[] pair = prepare(main, worker);
        if (pair == null) {
            Log.w("ColorPiPCC", "Unknown or mismatched Chronos scripts, keeping original pair");
            return false;
        }
        if (!main.equals(pair[0]) || !worker.equals(pair[1])) {
            if (!install) return false;
            ChronosScriptPair.install(mainPath, workerPath, main, worker, pair);
            Log.i("ColorPiPCC", "Bilibili native subtitle layout enabled");
        }
        return true;
    }

    static String[] prepare(String main, String worker) {
        boolean font = main.contains(MARKER);
        if (font != worker.contains(MARKER) || (font && (!main.contains("colorpip_subtitle_px")
                || !worker.contains("applyColorPipSubtitle(r,secondary)")))) return null;
        if (main.contains(TRACK_MARKER) != worker.contains("colorPipRebaseTrackCache")) return null;
        if (!font) {
            main = replaceOne(main, "e|=this.updateSubtitleFontMode(A(t.font_mode)?t.font_mode:void 0)",
                    "e|=this.updateSubtitleFontMode(A(t.font_mode)?t.font_mode:void 0),"
                    + "e|=(A(t.colorpip_subtitle_px)&&this._userInfo." + MARKER + "!==t.colorpip_subtitle_px"
                    + "?(this._userInfo." + MARKER + "=t.colorpip_subtitle_px,4):0)");
            main = replaceOne(main, "subtitleFontMode:Z.instance.subtitleConfig.info.fontMode",
                    "subtitleFontMode:Z.instance.subtitleConfig.info.fontMode,"
                    + MARKER + ":Z.instance.subtitleConfig.info." + MARKER);
            worker = replaceOne(worker, "this._fontMode=t,this.applyRendererConfig(this._mainRenderer",
                    "this._fontMode=t,this." + MARKER + "=e.json." + MARKER + "||0,"
                    + "this.applyRendererConfig(this._mainRenderer");
            if (main == null || worker == null) return null;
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
        if (worker == null) return null;
        String tracksMain = patchMainTrackContinuity(main);
        String tracksWorker = patchWorkerTrackContinuity(worker);
        if (tracksMain == null || tracksWorker == null) return null;
        return new String[]{tracksMain, tracksWorker};
    }

    private static String patchMainTrackContinuity(String source) {
        if (!PLAYER_VIEW.matcher(source).find() || !VECTOR.matcher(source).find()
                || !source.contains("Pe.MOVEMENT_KEY") || !source.contains("cron.Action.moveXTo")
                || !source.contains("cron.Action.sequence") || !source.contains("cron.Action.waitForDuration"))
            return null;
        if (source.contains(TRACK_MARKER))
            return source.contains("colorPipResizeTracks(oldSize,newSize){") && source.contains("colorPipKeepTracks")
                    ? source : null;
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
                        "  });",
                        "}",
                        "set superViewSize(t){this._selfBounds.size=t,"));
    }

    private static String patchWorkerTrackContinuity(String source) {
        for (String dependency : new String[]{"_topCache", "_bottomCache", "_l2RCache", "_r2LCache",
                ".cacheList", "_overlapRandomYList", ".obtainFormatter("}) {
            if (!source.contains(dependency)) return null;
        }
        if (source.contains("colorPipRebaseTrackCache"))
            return source.contains("colorPipRebaseTrackCache(sx,sy){") && source.contains("colorPipKeepTracks")
                    ? source : null;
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
}
