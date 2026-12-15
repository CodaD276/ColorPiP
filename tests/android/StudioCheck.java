package com.local.colorpip.ui;

import android.view.*;
import android.widget.*;
import android.content.*;
import android.graphics.*;
import java.util.*;
import java.io.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import org.robolectric.android.controller.ActivityController;
import com.local.colorpip.core.*;
import static com.local.colorpip.core.PipLayout.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class StudioCheck {
 static File dir=new File(System.getenv("CPUI"));
 static <T>T field(Object a,String key)throws Exception{
    var f=a.getClass().getDeclaredField(key);f.setAccessible(true);return (T)f.get(a);
 }
 static void snap(MainActivity host,String name)throws Exception{
    capture(host.studio,name);
 }
 static void capture(View v,String name)throws Exception{
    int w=v.getWidth(),h=v.getHeight();
    System.out.println("snap "+name+" "+w+"x"+h+" at "+v.getResources().getDisplayMetrics().density);
    Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
    v.draw(new Canvas(b));
    try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}
 }

 static android.app.Dialog dialog(){
    android.app.Dialog d=org.robolectric.shadows.ShadowDialog.getLatestDialog();
    assertTrue(d instanceof StudioSheet);assertTrue(d.isShowing());return d;
 }
 static void clickRow(MainActivity h,String name){
    View text=named(h.studio,name);assertNotNull(name,text);((View)text.getParent()).performClick();settle(h);
 }
 static void snapSheet(MainActivity h,String name)throws Exception{
    settle(h);View frame=dialog().getWindow().getDecorView();
    View root=frame.findViewById(android.R.id.content);
    Bitmap b=Bitmap.createBitmap(frame.getWidth(),frame.getHeight(),Bitmap.Config.ARGB_8888);
    Canvas surface=new Canvas(b);
    h.studio.draw(surface);
    root.draw(surface);
    try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}
 }
 static void settle(MainActivity host){
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(700));
    View v=host.studio;
    v.measure(View.MeasureSpec.makeMeasureSpec(v.getWidth(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(v.getHeight(),View.MeasureSpec.EXACTLY));
    v.layout(0,0,v.getWidth(),v.getHeight());
 }
 static void insets(MainActivity host) {
    float d=host.getResources().getDisplayMetrics().density;
    host.studio.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(),
        Insets.of(0,(int)(36*d),0,(int)(20*d))).build());
    settle(host);
 }
 static void installSample(MainActivity host)throws Exception{
    String sample=System.getenv("COLORPIP_TEST_PROFILE");
    String raw=sample == null ?
            "{\"schema\":\"colorpip_backup_v1\",\"versionCode\":108,\"versionName\":\"fixture\",\"entries\":"
            + "{\"global_enabled\":true,\"menu_style\":1,\"ios_render_mode\":0,\"min_width_pct\":58,"
            + "\"default_width_pct\":65,\"max_width_pct\":91,\"corner_radius_dp\":26,\"appearance_mode\":0,\"menu_appearance_mode\":0,\"close_on_completion\":false}}"
            : java.nio.file.Files.readString(java.nio.file.Path.of(sample));
    PrefsStore.ImportResult result=host.prefsStore.importBackup(raw);
    assertTrue(result==PrefsStore.ImportResult.SAVED||result==PrefsStore.ImportResult.SYNC_FAILED);
    org.json.JSONObject expected=new org.json.JSONObject(raw).getJSONObject("entries");
    Map<String,?> actual=host.prefsStore.raw().getAll();
    assertEquals(expected.length(),actual.size());
    for(Iterator<String> keys=expected.keys();keys.hasNext();) {
        String key=keys.next();
        assertEquals(expected.get(key),actual.get(key));
    }
    PipEditor ed=field(host,"editor");
    ed.open(null,"全局配置");
    assertEquals(65,ed.draft.get(SIZE));assertEquals(91,ed.draft.get(MAX));
    assertEquals(58,ed.draft.get(MIN));assertFalse(ed.draft.customControls);
 }
 static void touch(PipCanvas v,int what,float x,float y){
    MotionEvent e=MotionEvent.obtain(10,20,what,x,y,0);
    v.onTouchEvent(e);e.recycle();
 }
 static void pinch(PipCanvas v,int action,float x1,float x2,float y) {
    MotionEvent.PointerProperties[] pp=new MotionEvent.PointerProperties[2];
    MotionEvent.PointerCoords[] pc=new MotionEvent.PointerCoords[2];
    for(int i=0;i<2;i++){
        pp[i]=new MotionEvent.PointerProperties();pp[i].id=i;pp[i].toolType=MotionEvent.TOOL_TYPE_FINGER;
        pc[i]=new MotionEvent.PointerCoords();pc[i].x=i==0?x1:x2;pc[i].y=y;pc[i].pressure=1;
    }
    MotionEvent ev=MotionEvent.obtain(10,50,action,2,pp,pc,0,0,1,1,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0);
    v.onTouchEvent(ev);ev.recycle();
 }
 static <T extends View> T find(View root, Class<T> type) {
     if(type.isInstance(root))return type.cast(root);
     if(root instanceof ViewGroup){
       ViewGroup group=(ViewGroup)root;
       for(int i=0;i<group.getChildCount();i++){
         T v=find(group.getChildAt(i),type);
         if(v!=null)return v;
       }
     }
     return null;
 }
 static TextView named(View root,String text) {
    if(root instanceof TextView && text.contentEquals(((TextView)root).getText()))return (TextView)root;
    if(root instanceof ViewGroup){
      ViewGroup group=(ViewGroup)root;
      for(int i=0;i<group.getChildCount();i++){TextView v=named(group.getChildAt(i),text);if(v!=null)return v;}
    }
    return null;
 }
 @Test public void authorAndProject() throws Exception {
    try (ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
        MainActivity host=c.get();
        insets(host);
        host.switchPage(2);
        settle(host);
        Map<String,?> initial=host.prefsStore.raw().getAll();
        clickRow(host,"关于 ColorPiP");
        snapSheet(host,"about");
        View about=dialog().getWindow().getDecorView();
        assertNotNull(named(about,"作者  CodaD276"));
        assertNotNull(named(about,"© 2026 CodaD276 与 ColorPiP 贡献者"));
        TextView project=named(about,"GitHub 项目主页\ngithub.com/CodaD276/ColorPiP");
        assertNotNull(project);
        assertEquals(0,project.getLayout().getEllipsisCount(1));
        assertTrue(project.performClick());
        Intent link=Shadows.shadowOf(host).getNextStartedActivity();
        assertEquals(Intent.ACTION_VIEW,link.getAction());
        assertEquals("https://github.com/CodaD276/ColorPiP",link.getDataString());
        clickRow(host,"关于 ColorPiP");
        named(dialog().getWindow().getDecorView(),"开源许可证\nGPL-3.0-only").performClick();
        settle(host);
        String notice=((TextView)((StudioSheet)dialog()).content().getChildAt(0)).getText().toString();
        assertTrue(notice.contains("CodaD276") && notice.contains("GPL-3.0-only"));
        dialog().cancel();
        clickRow(host,"关于 ColorPiP");
        named(dialog().getWindow().getDecorView(),"查看安装包签名").performClick();
        settle(host);
        assertNotNull(named(dialog().getWindow().getDecorView(),"安装包签名"));
        dialog().cancel();
        assertEquals(initial,host.prefsStore.raw().getAll());
    }
 }
 @Test public void cornerSweep()throws Exception {
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()) {
        MainActivity host=c.get();installSample(host);insets(host);
        PipEditor ed=field(host,"editor");
        PipCanvas v=field(ed,"preview");
        int failures=0;
        for(int x:new int[]{0,100}) {
            ed.select(0);ed.change(X,x);ed.change(Y,50);
            v.draw(new Canvas(Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888)));
            float travel=field(v,"travelY"),x0=v.getWidth()*.5f,y0=v.getHeight()*.5f;
            touch(v,0,x0,y0);
            int prev=50;
            for (int n=0;n<=65;n++) {
                touch(v,2,x0,y0-travel*n/100f);
                int now=ed.draft.get(Y);
                if(n>=49&&n<=52) System.out.println("edge x="+x+" dy=-"+n+" stored="+now+" visible="+(now==SYSTEM?50:now));
                if(now<0||now>prev||ed.draft.get(X)!=x)failures++;
                prev=now;
            }
            touch(v,1,x0,y0-travel*.65f);
            assertEquals(0,ed.draft.get(Y));
        }
        assertEquals("nonmonotonic / unset anchors",0,failures);
        ed.open(null,"全局配置");ed.select(PLAY);
        int key=scale(PLAY)+1;ed.change(key,-1);
        assertEquals(-1,ed.draft.get(key));
        v.draw(new Canvas(Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888)));
        ControlLayout boxes=field(v,"controls");ControlLayout.Box box=boxes.get(PLAY);
        float left=field(v,"left"),top=field(v,"top"),zoom=field(v,"zoom");
        int width=field(v,"w");
        float cx=left+(box.x+box.w*.5f)*zoom,cy=top+(box.y+box.h*.5f)*zoom;
        System.out.println("component width="+width*zoom+" slop="+field(v,"slop")+" raw="+ed.draft.get(key)+" base="+PipEditor.editorValue(ed.draft,key)+" gap="+(boxes.get(FORWARD).x-box.right()));
        touch(v,0,cx,cy);touch(v,2,cx+width*zoom*.09f,cy);
        assertTrue((boolean)field(v,"moving"));
        touch(v,1,cx+width*zoom*.09f,cy);
        assertEquals(PLAY,ed.object);assertEquals(8,ed.draft.get(key));
        System.out.println("offset -1 +9 = "+ed.draft.get(key)+"%");
    }
 }
 @Test public void appSheetAndArtwork()throws Exception{
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity host=c.get();installSample(host);insets(host);
        PipEditor ed=field(host,"editor");
        var prefs=host.prefsStore;
        Map<String,?> base=prefs.raw().getAll();
        AppEntry app=new AppEntry("org.example.media","测试播放器",true,false,true);
        var method=MainActivity.class.getDeclaredMethod("openAppConfigSheet",AppEntry.class);
        method.setAccessible(true);method.invoke(host,app);settle(host);
        android.app.Dialog sheet=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        assertTrue(sheet.isShowing());
        View content=sheet.getWindow().getDecorView();
        assertNotNull(named(content,"窗口与播放控制"));snapSheet(host,"appConfig");
        sheet.dismiss();settle(host);assertEquals(base,prefs.raw().getAll());
        ed.open(app.packageName,app.label);
        ed.select(CLOSE);ed.change(scale(CLOSE),90);
        int before=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents().size();
        ((TextView)field(ed,"save")).performClick();
        var signals=Shadows.shadowOf(RuntimeEnvironment.getApplication()).getBroadcastIntents();
        assertEquals(before+1,signals.size());
        assertEquals(PipConstants.ACTION_CONFIG_CHANGED,signals.get(before).getAction());
        assertTrue(signals.get(before).getStringExtra(PipConstants.EXTRA_CHANGED_KEY).startsWith("app:org.example.media:"));
        assertEquals(90,prefs.getConfigForPackage(app.packageName).layout.get(scale(CLOSE)));
        assertFalse(prefs.getGlobalConfig().layout.customControls);
        prefs.putInt(PipConstants.KEY_MENU_STYLE,0);
        prefs.raw().edit().putBoolean(PipConstants.appKey(app.packageName,PipConstants.SUFFIX_OVERRIDE),false).commit();
        ed.reload();ed.change(RADIUS,32);((TextView)field(ed,"save")).performClick();
        assertEquals(90,prefs.getConfigForPackage(app.packageName).layout.get(scale(CLOSE)));
        assertEquals(32,prefs.getConfigForPackage(app.packageName).cornerRadiusDp);
        prefs.putInt(PipConstants.KEY_MENU_STYLE,1);
        prefs.putBoolean(PipConstants.KEY_VIDEO_REFRACTION,false);
        prefs.putInt(PipConstants.KEY_SEEK_STEP_SEC,15);
        ed.reload();settle(host);snap(host,"flat");
        assertEquals(90,prefs.getConfigForPackage(app.packageName).layout.get(scale(CLOSE)));
        System.out.println("App sheet, one scoped update, retained inactive controls, flat material passed.");
    }
 }
 @Test public void numeric()throws Exception{
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity host=c.get();installSample(host);insets(host);
        PipEditor ed=field(host,"editor");
        Map<String,?> initial=host.prefsStore.raw().getAll();
        ed.showRange();settle(host);
        TextView min=named(ed,"58%");
        assertNotNull(min); min.performClick();settle(host);
        android.app.Dialog d=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        EditText n=find(d.getWindow().getDecorView(),EditText.class);
        assertNotNull(n);snapSheet(host,"number");
        StudioSheet num=(StudioSheet)d;FrameLayout scrim=field(num,"scrim");
        assertTrue(n.hasFocus());assertEquals(android.text.InputType.TYPE_CLASS_NUMBER,n.getInputType()&android.text.InputType.TYPE_MASK_CLASS);
        scrim.dispatchApplyWindowInsets(new WindowInsets.Builder()
            .setInsets(WindowInsets.Type.ime(),Insets.of(0,0,0,970))
            .setInsets(WindowInsets.Type.systemBars(),Insets.of(0,108,0,60)).build());
        settle(host);
        assertEquals(970,scrim.getPaddingBottom());
        assertTrue(((View)field(num,"panel")).getBottom()<=scrim.getHeight()-970);
        n.setText("131");named(d.getWindow().getDecorView(),"完成").performClick();settle(host);assertTrue(d.isShowing());
        n.setText("70");
        PipCanvas preview=field(ed,"preview");
        assertEquals(70,((PipLayout)field(preview,"displayed")).get(SIZE));
        assertEquals(65,ed.draft.get(SIZE));
        named(d.getWindow().getDecorView(),"完成").performClick();settle(host);
        assertEquals(70,ed.draft.get(MIN));assertEquals(70,ed.draft.get(SIZE));assertEquals(91,ed.draft.get(MAX));
        assertEquals(initial,host.prefsStore.raw().getAll());
        settle(host);snap(host,"range");
        ((TextView)field(ed,"cancel")).performClick();
        named(dialog().getWindow().getDecorView(),"放弃改动").performClick();
        assertEquals(58,ed.draft.get(MIN));assertEquals(65,ed.draft.get(SIZE));
        ed.select(PLAY);ed.change(scale(PLAY)+1,-1);
        TextView negative=named(ed,"-1%");assertNotNull(negative);negative.performClick();
        d=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        named(d.getWindow().getDecorView(),"恢复此项默认值").performClick();settle(host);
        assertEquals(0,ed.draft.get(scale(PLAY)+1));
        assertEquals(initial,host.prefsStore.raw().getAll());
        host.switchPage(2);settle(host);
        clickRow(host,"小窗控件与手势");
        snapSheet(host,"gestures");
        StudioSheet menu=(StudioSheet)dialog();
        ScrollView scroll=field(menu,"scroll");View header=field(menu,"header");
        assertNull(header.getBackground());int[] pos={0,0};header.getLocationInWindow(pos);
        scroll.scrollTo(0,300);settle(host);int[] moved={0,0};header.getLocationInWindow(moved);
        assertArrayEquals(pos,moved);assertTrue(scroll.getScrollY()>0);assertNotNull(header.getBackground());
        snapSheet(host,"pinned");menu.cancel();settle(host);
        host.switchPage(0);settle(host);
        ed.open(null,"全局配置");
        host.prefsStore.putInt(PipConstants.KEY_MENU_STYLE,0);ed.reload();
        ed.select(PLAY);assertEquals(0,ed.object);
        ed.setTrial(true);assertFalse(ed.trying);
        named(ed,"切换到 iOS").performClick();
        d=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        named(d.getWindow().getDecorView(),"取消").performClick();settle(host);assertFalse(ed.ios());
        named(ed,"切换到 iOS").performClick();
        d=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        named(d.getWindow().getDecorView(),"切换").performClick();settle(host);assertTrue(ed.ios());
        assertEquals(initial,host.prefsStore.raw().getAll());
        ed.select(CLOSE);ed.change(scale(CLOSE),85);
        host.switchPage(1);assertEquals(0,host.studio.current());
        d=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        snapSheet(host,"unsaved");named(d.getWindow().getDecorView(),"继续编辑").performClick();settle(host);assertEquals(0,host.studio.current());assertTrue(ed.dirty());
        host.switchPage(1);d=org.robolectric.shadows.ShadowDialog.getLatestDialog();
        named(d.getWindow().getDecorView(),"放弃改动").performClick();settle(host);assertEquals(1,host.studio.current());
        assertEquals(initial,host.prefsStore.raw().getAll());
        EditText search=field(host,"searchInputView");search.setText("colorpip");
        host.switchPage(2);host.switchPage(1);settle(host);
        assertEquals("colorpip",search.getText().toString());
        System.out.println("Number input, invalid rejection, single reset, classic gate, explicit iOS conversion, unsaved dialog, query retained.");
    }
 }
 static void frame(Window window,String name)throws Exception{
    if(!Boolean.getBoolean("cp.capture"))return;
    View root=window.getDecorView();int w=root.getWidth(),h=root.getHeight();
    Bitmap screen=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
    int[] result={-1};
    PixelCopy.request(window,screen,value->result[0]=value,new android.os.Handler(android.os.Looper.getMainLooper()));
    Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(100));
    System.out.println("copy "+name+" "+w+"x"+h+" code="+result[0]);
    assertEquals(0,result[0]);
    try(FileOutputStream out=new FileOutputStream(new File(dir,"render-"+name+".png"))){screen.compress(Bitmap.CompressFormat.PNG,100,out);}
 }
 static void recordBlur(FrostFrame framed,String name)throws Exception{
    RenderNode display=new RenderNode("test");display.setPosition(0,0,framed.getWidth(),framed.getHeight());
    Canvas record=display.beginRecording();assertTrue(record.isHardwareAccelerated());
    try{framed.draw(record);}finally{display.endRecording();}
    var effect=FrostFrame.class.getDeclaredField("frost");effect.setAccessible(true);
    RenderNode blur=(RenderNode)effect.get(framed);
    System.out.println(name+" recorded blur "+blur.hasDisplayList()+" "+blur.getWidth()+"x"+blur.getHeight()+" in "+framed.getHeight());
    assertTrue(name,blur.hasDisplayList());assertTrue(blur.getHeight()>0);
    if(name.equals("sticky")||name.equals("diag"))assertTrue(blur.getHeight()<framed.getHeight()/2);
 }
 @Test public void installedAndRunningVersions() throws Exception {
    versionWarning("新版尚未生效", "zh");
 }
 @Test @Config(qualifiers="en-rUS-w320dp-h720dp-night-xxhdpi")
 public void englishVersionWarningOnNarrowScreen() throws Exception {
    versionWarning("Update not active", "en");
 }
 private void versionWarning(String warning, String locale) throws Exception {
    android.os.Bundle reply = new android.os.Bundle();
    reply.putBoolean("alive", true);
    reply.putInt("version_code", PipConstants.MODULE_VERSION_CODE);
    reply.putString("version_name", "1.10.0-rc.3");
    reply.putBoolean("prefs_readable", true);
    reply.putBoolean("shell_supported", true);
    reply.putString("shell_runtime", "PiP2");
    DiagnosticsActivity.DiagReport r = new DiagnosticsActivity.DiagReport();
    r.selfHook = r.worldReadable = r.sysServerLiveProbe = true;
    r.appItems.add(new DiagnosticsActivity.AppDiagItem("org.example.media", "Player",
            true, true, false, false, null));
    r.readSystemUi(true, reply);
    assertEquals(SystemUiStatus.VERSION_MISMATCH, r.systemUi);
    try (ActivityController<DiagnosticsActivity> c = Robolectric.buildActivity(DiagnosticsActivity.class).setup()) {
        DiagnosticsActivity h = c.get();
        ScrollView scroll = field(h, "scrollView");
        View root = (View)scroll.getParent();
        root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(),
                Insets.of(0,108,0,60)).build());
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(800));
        h.renderDiagnostics(r);
        root.measure(View.MeasureSpec.makeMeasureSpec(root.getWidth(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(root.getHeight(), View.MeasureSpec.EXACTLY));
        root.layout(0,0,root.getWidth(),root.getHeight());
        TextView title = field(h,"summaryTitleView");
        LinearLayout versions = field(h,"versionComparison");
        TextView log = field(h,"logPreviewTv");
        assertEquals(warning, title.getText().toString());
        assertNotNull(named(field(h,"topologyContainer"), warning));
        assertTrue(log.getText().toString().contains("SystemUI=VERSION_MISMATCH"));
        assertEquals(View.VISIBLE, versions.getVisibility());
        assertEquals(2, versions.getChildCount());
        for (String name : new String[]{PipConstants.MODULE_VERSION_NAME, "1.10.0-rc.3"}) {
            TextView version = named(versions, "v" + name);
            assertNotNull(version);
            assertEquals(1, version.getLineCount());
            assertEquals(0, version.getLayout().getEllipsisCount(0));
        }
        capture(root, "version-" + locale);
        reply.putString("version_name", PipConstants.MODULE_VERSION_NAME);
        reply.putInt("version_code", PipConstants.MODULE_VERSION_CODE - 1);
        r.readSystemUi(true, reply);
        h.renderDiagnostics(r);
        assertEquals(warning, title.getText().toString());
        String prefix = "v" + PipConstants.MODULE_VERSION_NAME + " (";
        assertNotNull(named(versions, prefix + PipConstants.MODULE_VERSION_CODE + ")"));
        assertNotNull(named(versions, prefix + (PipConstants.MODULE_VERSION_CODE - 1) + ")"));
        reply.putInt("version_code", PipConstants.MODULE_VERSION_CODE);
        r.readSystemUi(true, reply);
        h.renderDiagnostics(r);
        assertEquals(View.GONE, versions.getVisibility());
        assertEquals(0, versions.getChildCount());
        assertEquals(h.getString(com.local.colorpip.R.string.all_clear), title.getText().toString());
        assertFalse(log.getText().toString().contains("VERSION_MISMATCH"));
        reply.remove("version_name");
        r.readSystemUi(true, reply);
        h.renderDiagnostics(r);
        assertNotEquals(h.getString(com.local.colorpip.R.string.all_clear), title.getText().toString());
    }
    try (ActivityController<MainActivity> c = Robolectric.buildActivity(MainActivity.class).setup()) {
        MainActivity h = c.get();
        insets(h);
        // Complete the real onResume ping before injecting a build for this layout check.
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(SystemUiStatus.TIMEOUT_MS + 1));
        var show = MainActivity.class.getDeclaredMethod("showStatus", String.class, boolean.class);
        show.setAccessible(true);
        show.invoke(h, h.getString(SystemUiStatus.VERSION_MISMATCH.label), false);
        settle(h);
        PipEditor editor = field(h, "editor");
        TextView badge = field(editor, "status");
        assertEquals(warning, badge.getText().toString());
        assertEquals(0, badge.getLayout().getEllipsisCount(0));
        TextView setting = field(h, "diagBadgeView");
        assertEquals(warning, setting.getText().toString());
        snap(h, "version-home-" + locale);
    }
 }
 @Test public void stickyDiagnostic()throws Exception{
    try(ActivityController<DiagnosticsActivity> c=Robolectric.buildActivity(DiagnosticsActivity.class).setup()){
        DiagnosticsActivity h=c.get();
        ScrollView scroll=field(h,"scrollView");FrostFrame root=(FrostFrame)scroll.getParent();
        root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars(),Insets.of(0,108,0,60)).build());
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(800));
        LinearLayout list=field(h,"bodyLayout");
        list.addView(new View(h),new LinearLayout.LayoutParams(-1,root.getHeight()));
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(180));
        TextView heading=field(h,"compactTitleView");
        assertEquals(1f,heading.getAlpha(),0);int[] initial={0,0};heading.getLocationInWindow(initial);
        View tint=field(h,"navBarBgView");
        assertEquals(0f,tint.getAlpha(),0);
        scroll.scrollTo(0,1); Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(60));
        assertEquals(1f,heading.getAlpha(),0);assertTrue(tint.getAlpha()>0f);
        scroll.scrollTo(0,318);Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(120));
        int[] after={0,0};heading.getLocationInWindow(after);
        assertArrayEquals(initial,after);assertTrue(scroll.getScrollY()>0);
        assertEquals(1f,heading.getAlpha(),0);
        capture(root,"diagnostics");frame(h.getWindow(),"diagnostics");
        recordBlur(root,"diag");
        scroll.scrollTo(0,0);assertEquals(1f,heading.getAlpha(),0);assertEquals(0f,tint.getAlpha(),0);
        var confirm=DiagnosticsActivity.class.getDeclaredMethod("confirmRestartSystemUi");confirm.setAccessible(true);
        confirm.invoke(h);assertNotNull(named(dialog().getWindow().getDecorView(),"仅重启 SystemUI"));
        dialog().cancel();
    }
 }
 @Test public void hardwareLayers()throws Exception{
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity host=c.get();installSample(host);insets(host);
        frame(host.getWindow(),"home");recordBlur(host.studio,"home");
        host.switchPage(1);settle(host);frame(host.getWindow(),"apps");recordBlur(host.studio,"apps");
        host.switchPage(2);settle(host);frame(host.getWindow(),"settings");recordBlur(host.studio,"settings");
        clickRow(host,"小窗控件与手势");StudioSheet sheet=(StudioSheet)dialog();
        ScrollView scroll=field(sheet,"scroll");scroll.scrollTo(0,480);settle(host);
        frame(sheet.getWindow(),"sticky");recordBlur((FrostFrame)scroll.getParent(),"sticky");
        sheet.cancel();
    }
 }
 @Test public void panelChoices() throws Exception {
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity h=c.get();installSample(h);insets(h);
        PipEditor ed=field(h,"editor");Map<String,?> initial=h.prefsStore.raw().getAll();
        ((View)field(ed,"scope")).performClick();snapSheet(h,"scope");dialog().cancel();
        ((View)field(ed,"aspectButton")).performClick();snapSheet(h,"aspect");
        named(dialog().getWindow().getDecorView(),"9:16").performClick();settle(h);
        assertEquals(9f/16,ed.aspect(),.0001);assertFalse(ed.dirty());
        h.switchPage(2);settle(h);
        for(String title:new String[]{"界面外观","窗口与边距","播放与字幕","备份与恢复","关于 ColorPiP"}){
            clickRow(h,title);assertNotNull(named(dialog().getWindow().getDecorView(),title));dialog().cancel();settle(h);
        }
        clickRow(h,"窗口与边距");StudioSheet win=(StudioSheet)dialog();
        IosSwitchView tiny=find(win.content(),IosSwitchView.class);
        if(!h.prefsStore.getGlobalConfig().allowTinyPip){
           tiny.performClick();settle(h);
           if(dialog()!=win){dialog().cancel();settle(h);}
        }
        win.cancel();settle(h);assertEquals(initial,h.prefsStore.raw().getAll());
        AppEntry app=new AppEntry("org.example.video","测试播放器",true,false,true);
        var select=MainActivity.class.getDeclaredMethod("showAppActions",AppEntry.class);
        select.setAccessible(true);select.invoke(h,app);snapSheet(h,"appActions");dialog().cancel();
        h.switchPage(0);settle(h);
        IconLabel[] tabs=field(ed,"tabs"), links=field(h.studio,"links");
        for(IconLabel tab:tabs){
           ImageView i=field(tab,"symbol");TextView t=field(tab,"caption");
           assertTrue(i.getTop()>0);assertEquals(i.getTop(),tab.getHeight()-t.getBottom(),1);
           assertEquals(0,t.getLayout().getEllipsisCount(0));
        }
        int[] icon={0,0};((View)field(links[0],"symbol")).getLocationInWindow(icon);
        System.out.println("aligned top="+tabs[0].getChildAt(0).getTop()+" bottom="+(tabs[0].getHeight()-tabs[0].getChildAt(1).getBottom())+" nav icon y="+icon[1]+" / "+h.studio.getHeight());
        assertTrue(icon[1]>.91f*h.studio.getHeight());
        assertTrue(icon[1]<.934f*h.studio.getHeight());
        System.out.println("title weight="+((TextView)named(h.studio,"ColorPiP")).getTypeface().getWeight()
           +" active="+((TextView)field(tabs[0],"caption")).getTypeface().getWeight()+" labelsp="+((TextView)field(tabs[0],"caption")).getTextSize()/h.getResources().getDisplayMetrics().density);
    }
 }
 @Test @Config(qualifiers="en-rUS-w320dp-h720dp-night-xxhdpi")
 public void englishEditor() throws Exception {
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity h=c.get();installSample(h);insets(h);
        PipEditor ed=field(h,"editor");
        TextView status=field(ed,"status");
        for(SystemUiStatus test:SystemUiStatus.values()){
            ed.status(h.getString(test.label),test==SystemUiStatus.READY);
            settle(h);assertEquals(0,status.getLayout().getEllipsisCount(0));
        }
        snap(h,"editor-en-narrow");
        ed.select(PLAY);ed.change(scale(PLAY),95);settle(h);
        snap(h,"editor-en-selected");
        assertEquals(0,((TextView)field(ed,"save")).getLayout().getEllipsisCount(0));
    }
 }
 @Test @Config(qualifiers="en-rUS-w320dp-h720dp-night-xxhdpi")
 public void largeEditor() throws Exception {
    float previous=RuntimeEnvironment.getFontScale();
    RuntimeEnvironment.setFontScale(1.5f);
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity h=c.get();installSample(h);insets(h);
        PipEditor scaled=field(h,"editor");
        Object[] params=field(scaled,"params");
        TextView caption=field(params[0],"caption");
        View slider=field(params[0],"slider");
        assertNotSame(caption.getParent(),slider.getParent());
        assertEquals(0,caption.getLayout().getEllipsisCount(0));
        assertEquals(0,((TextView)field(scaled,"range")).getLayout().getEllipsisCount(0));
        snap(h,"editor-en-large");
        scaled.select(PLAY);scaled.change(scale(PLAY),95);settle(h);
        snap(h,"editor-en-large-selected");
        assertEquals(0,((TextView)field(scaled,"save")).getLayout().getEllipsisCount(0));
    } finally {
        RuntimeEnvironment.setFontScale(previous);
    }
 }
 @Test public void saveDraftToOneApp() throws Exception {
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity h=c.get();installSample(h);insets(h);
        PipEditor ed=field(h,"editor");
        String pkg="org.example.editor";
        android.content.pm.PackageInfo app=new android.content.pm.PackageInfo();
        app.packageName=pkg;app.applicationInfo=new android.content.pm.ApplicationInfo();
        app.applicationInfo.packageName=pkg;app.applicationInfo.nonLocalizedLabel="保存测试";
        Shadows.shadowOf(h.getPackageManager()).installPackage(app);
        PipLayout initial=ed.draft;
        PipLayout saved=h.prefsStore.getSavedConfig(pkg).layout;
        h.prefsStore.saveLayout(pkg,saved,saved.with(RADIUS,31,true));
        Map<String,?> before=h.prefsStore.raw().getAll();
        ed.select(PLAY);ed.change(scale(PLAY),95);
        ((View)field(ed,"save")).performClick();
        named(dialog().getWindow().getDecorView(),"仅保存给一个应用\n只更新改过的布局参数，保留应用的其他设置。").performClick();
        java.util.concurrent.ExecutorService reader=field(h,"packageReader");
        reader.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);
        settle(h);
        View picker=dialog().getWindow().getDecorView();
        find(picker,EditText.class).setText("EXAMPLE.EDITOR");
        named(picker,"保存测试\n"+pkg).performClick();
        assertEquals(before,h.prefsStore.raw().getAll());
        named(dialog().getWindow().getDecorView(),"仅保存给 保存测试").performClick();
        settle(h);assertEquals(pkg,ed.pkg);assertFalse(ed.dirty());
        assertEquals(initial,h.prefsStore.getGlobalConfig().layout);
        PipLayout updated=h.prefsStore.getConfigForPackage(pkg).layout;
        assertEquals(95,updated.get(scale(PLAY)));
        assertEquals(31,updated.get(RADIUS));
    }
 }
 @Test public void editorEndpoints()throws Exception{
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity host=c.get();installSample(host);insets(host);
        PipEditor ed=field(host,"editor");
        Map<String,?> baseline=host.prefsStore.raw().getAll();
        PipLayout original=ed.draft;
        PipLayout local=original.with(RADIUS,30,true).with(scale(CLOSE),92,true);
        PipLayout draft=original.with(MAX,99,false).with(SIZE,98,false).with(scale(PLAY),89,false);
        PipLayout merged=EditorTargets.merge(original,draft,local);
        assertEquals(91,merged.get(MAX));
        assertEquals(91,merged.get(SIZE));
        assertEquals(30,merged.get(RADIUS));
        assertEquals(92,merged.get(scale(CLOSE)));
        assertEquals(89,merged.get(scale(PLAY)));
        View grip=field(ed,"grip");View panel=field(ed,"panel");
        int normal=panel.getHeight();
        grip.performClick();settle(host);assertTrue(panel.getHeight()>normal);snap(host,"editor-tall");
        grip.performClick();settle(host);assertTrue(panel.getHeight()<normal);snap(host,"editor-small");
        grip.performClick();settle(host);assertEquals(normal,panel.getHeight());
        LinearLayout options=field(ed,"options");
        assertEquals(7,options.getChildCount());
        View play=options.getChildAt(PLAY);
        assertTrue(play.performClick());assertTrue(play.isSelected());
        assertEquals(PLAY,ed.object);assertTrue(ed.focused);
        Object[] params=field(ed,"params");
        View minus=field(params[0],"minus");
        minus.performClick();minus.performClick();assertEquals(98,ed.draft.get(scale(PLAY)));
        ((View)field(ed,"undo")).performClick();assertEquals(original,ed.draft);
        ed.setTrial(true);ed.showReplay(true);
        assertEquals(View.INVISIBLE,((View)field(ed,"preview")).getVisibility());
        ((View)field(ed,"replay")).performClick();
        assertTrue(ed.trying);
        assertEquals(View.VISIBLE,((View)field(ed,"preview")).getVisibility());
        ed.setTrial(false);assertEquals(baseline,host.prefsStore.raw().getAll());
    }
 }
 @Test public void home()throws Exception{
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity host=c.get(); installSample(host);
        insets(host);
        PipEditor ed=field(host,"editor");
        Map<String,?> baseline=host.prefsStore.raw().getAll();
        snap(host,"light");
        LinearLayout card=field(ed,"stage");
        int edge=ed.getTop()+card.getBottom()+Math.round(36*ed.p.density);
        assertEquals(.618f*host.studio.getHeight(),edge,2f);
        PipCanvas canvas=field(ed,"preview");
        touch(canvas,0,30,50);touch(canvas,2,55,100);touch(canvas,1,55,100);
        assertTrue(ed.draft.get(X)>50);assertTrue(ed.draft.get(Y)>50);
        ((View)field(ed,"undo")).performClick();assertEquals(SYSTEM,ed.draft.get(X));
        touch(canvas,0,30,50);pinch(canvas,261,30,250,50);pinch(canvas,2,30,300,50);touch(canvas,1,30,50);
        assertTrue(ed.draft.get(SIZE)>65);((TextView)field(ed,"cancel")).performClick();
        named(dialog().getWindow().getDecorView(),"放弃改动").performClick();assertFalse(ed.dirty());
        ed.showRange();ed.change(MIN,70);assertEquals(70,ed.draft.get(SIZE));assertEquals(91,ed.draft.get(MAX));
        ed.change(MAX,60);assertEquals(60,ed.draft.get(MIN));assertEquals(60,ed.draft.get(SIZE));
        ((TextView)field(ed,"cancel")).performClick();
        named(dialog().getWindow().getDecorView(),"放弃改动").performClick();
        for(int i=CLOSE;i<=TRACK;i++){
            ed.select(i);
            assertFalse(canvas.hidden(i));
            ed.change(scale(i),90);
            assertEquals(90,ed.draft.get(scale(i)));
            ((View)field(ed,"reset")).performClick();
            named(dialog().getWindow().getDecorView(),"重置当前参数").performClick();
            assertFalse(ed.dirty());
        }
        ed.select(PLAY);ed.change(scale(PLAY),110);
        ed.setTrial(true);touch(canvas,0,30,50);touch(canvas,2,200,300);touch(canvas,1,200,300);ed.setTrial(false);
        assertEquals(baseline,host.prefsStore.raw().getAll());
        ed.select(PLAY);
        settle(host);snap(host,"playing");
        c.recreate();host=c.get();settle(host);ed=field(host,"editor");
        assertEquals(110,ed.draft.get(scale(PLAY)));assertTrue(ed.dirty());assertEquals(PLAY,ed.object);
        assertEquals(baseline,host.prefsStore.raw().getAll());
        ((TextView)field(ed,"save")).performClick();
        assertEquals(baseline,host.prefsStore.raw().getAll());
        named(dialog().getWindow().getDecorView(),"保存到全局\n影响跟随全局布局的应用").performClick();
        assertEquals(110,host.prefsStore.getGlobalConfig().layout.get(scale(PLAY)));
        ed.open("org.example.player","本地测试");ed.select(0);ed.change(SIZE,99);ed.change(X,60);
        assertEquals(91,ed.draft.get(SIZE));
        ((TextView)field(ed,"save")).performClick();
        PipConfig a=host.prefsStore.getConfigForPackage("org.example.player");
        assertTrue(a.hasAppOverride);assertEquals(60,a.layout.get(X));assertEquals(91,a.defaultWidthPct);
        assertEquals(SYSTEM,host.prefsStore.getGlobalConfig().layout.get(X));
        assertEquals(65,host.prefsStore.getConfigForPackage("org.example.other").defaultWidthPct);
        String backup=host.prefsStore.exportToJsonString();
        var frozen=host.prefsStore.raw().getAll();
        org.json.JSONObject bad=new org.json.JSONObject(backup);
        bad.getJSONObject("entries").put("layout_play_scale",999);
        assertEquals(PrefsStore.ImportResult.INVALID,host.prefsStore.importBackup(bad.toString()));
        assertEquals(frozen,host.prefsStore.raw().getAll());
        host.prefsStore.clearAppOverride("org.example.player");
        host.prefsStore.resetGlobalToDefaults();assertFalse(host.prefsStore.getGlobalConfig().layout.customControls);
        host.prefsStore.importBackup(backup);assertEquals(frozen,host.prefsStore.raw().getAll());
        host.prefsStore.putInt(PipConstants.KEY_MENU_STYLE,0);ed.reload();ed.setTrial(false);
        assertFalse(ed.ios());assertEquals(0,ed.object);assertEquals(View.GONE,((TextView)field(ed,"trial")).getVisibility());
        assertEquals(2,((LinearLayout)field(ed,"options")).getChildCount());
        assertEquals(110,ed.draft.get(scale(PLAY)));
        ed.change(SIZE,70);((TextView)field(ed,"save")).performClick();
        assertEquals(110,host.prefsStore.getConfigForPackage("org.example.player").layout.get(scale(PLAY)));
        ed.open(null,"全局配置");insets(host);snap(host,"classic");
        host.prefsStore.putInt(PipConstants.KEY_MENU_STYLE,1);ed.reload();assertTrue(ed.ios());
        assertEquals(110,ed.draft.get(scale(PLAY)));
        host.switchPage(1);host.switchPage(2);host.switchPage(1);settle(host);
        assertEquals(1,host.studio.current());snap(host,"apps");
        host.switchPage(2);settle(host);snap(host,"settings");
        host.switchPage(0);settle(host);assertEquals(0,host.studio.current());
        assertEquals(110,ed.draft.get(scale(PLAY)));
        System.out.println("Loaded compatible preferences, geometry, drag, pinch, undo, crossing, cancel, rotation, edits, trial, save, app scope, backup, theme switches and tab navigation passed");
    }
 }
 @Test @Config(qualifiers="zh-rCN-w364dp-h792dp-night-xxhdpi") public void dark()throws Exception{
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity h=c.get();installSample(h);insets(h);snap(h,"dark");
        frame(h.getWindow(),"dark");h.switchPage(1);settle(h);snap(h,"darkApps");
        h.switchPage(2);settle(h);snap(h,"darkSettings");frame(h.getWindow(),"darkSettings");
        clickRow(h,"播放与字幕");snapSheet(h,"darkSheet");dialog().cancel();
    }
 }
 @Test @Config(qualifiers="zh-rCN-w320dp-h620dp-xhdpi") public void narrow()throws Exception{
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity h=c.get();insets(h);snap(h,"narrow");
        PipEditor e=field(h,"editor");e.setExpanded(true);settle(h);snap(h,"full");
        assertEquals(View.GONE,((View)field(e,"panel")).getVisibility());
        assertTrue(e.back());settle(h);assertEquals(View.VISIBLE,((View)field(e,"panel")).getVisibility());
    }
 }
 @Test @Config(qualifiers="zh-rCN-w792dp-h364dp-land-xhdpi") public void wide()throws Exception{
    try(ActivityController<MainActivity> c=Robolectric.buildActivity(MainActivity.class).setup()){
        MainActivity h=c.get();insets(h);snap(h,"wide");
        PipEditor e=field(h,"editor");
        assertEquals(LinearLayout.HORIZONTAL,e.getOrientation());
        h.switchPage(2);settle(h);clickRow(h,"小窗控件与手势");
        StudioSheet menu=(StudioSheet)dialog();ScrollView sc=field(menu,"scroll");
        sc.fullScroll(View.FOCUS_DOWN);settle(h);snapSheet(h,"wideSheet");
        assertTrue(sc.getScrollY()>0);menu.cancel();
    }
 }
}
