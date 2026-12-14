package com.local.colorpip.ui;
import android.content.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.Config;
import com.local.colorpip.core.*;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36,qualifiers="zh-rCN-w364dp-h792dp-xxhdpi")
public class AppAudit {
 private static Field field(String name) throws Exception {Field f=MainActivity.class.getDeclaredField(name);f.setAccessible(true);return f;}
 @Test public void coldIcons() throws Exception {
  var c=Robolectric.buildActivity(MainActivity.class).setup();
  var h=c.get();
  var pool=(ThreadPoolExecutor)field("executor").get(h);
  CountDownLatch stop=new CountDownLatch(1),ready=new CountDownLatch(2);
  try{
   for(int i=0;i<2;i++)pool.execute(()->{ready.countDown();try{stop.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}});
   assertTrue(ready.await(3,TimeUnit.SECONDS));
   field("inventory").set(h,CompletableFuture.completedFuture(null));
   field("filteredApps").set(h,List.of(new AppEntry("org.example.synthetic","Test",true,false,true)));
   BaseAdapter a=(BaseAdapter)field("listAdapter").get(h);
   View v=null;FrameLayout scratch=new FrameLayout(h);
   int pre=pool.getQueue().size();
   for(int i=0;i<12;i++)v=a.getView(0,v,scratch);
   System.out.println("icon same-row binds=12 cold, workers held, additional jobs="+(pool.getQueue().size()-pre));
   assertEquals(1,pool.getQueue().size()-pre);
  }finally{stop.countDown();c.pause().stop().destroy();}
 }
 @Test public void motion() {
  Context ctx=RuntimeEnvironment.getApplication();
  PrefsStore st=new PrefsStore(ctx);
  FacetDrawable.setMode(ctx,false);
  String doc=st.exportToJsonString();
  assertNotNull(doc);
  FacetDrawable.setMode(ctx,true);
  assertTrue(st.importBackup(doc).saved());
  System.out.println("motion loop=false during export, loop=true before restore, restored loop="+FacetDrawable.isLoop(ctx));
  assertFalse(FacetDrawable.isLoop(ctx));
  FacetDrawable.setMode(ctx,true);
  assertTrue(st.restore(st.previewImport(doc),false).saved());
  assertTrue(FacetDrawable.isLoop(ctx));
  assertTrue(st.importBackup("{\"entries\":{\"appearance_mode\":1}}").saved());
  assertTrue(FacetDrawable.isLoop(ctx));
 }
 @Test public void importBoundaries() throws Exception {
  PrefsStore store=new PrefsStore(RuntimeEnvironment.getApplication());
  String doc=store.exportToJsonString();
  for (int delta:new int[]{-1,0,1}) {
   String source=doc+" ".repeat(PrefsStore.MAX_BACKUP_BYTES+delta-doc.getBytes(StandardCharsets.UTF_8).length);
   var input=new java.io.ByteArrayInputStream(source.getBytes(StandardCharsets.UTF_8));
   if (delta<=0) assertNotNull(store.previewImport(PrefsStore.readDocument(input)));
   else {
    assertThrows(PrefsStore.BackupTooLarge.class,()->PrefsStore.readDocument(input));
    assertNull(store.previewImport(source));
   }
  }
  assertThrows(java.io.IOException.class,()->PrefsStore.readDocument(
      new java.io.ByteArrayInputStream(new byte[]{(byte)0xc3,0x28})));
 }

 @Test public void optionalMotionRollsBackWithFailedWrite() throws Exception {
  Context context=RuntimeEnvironment.getApplication();
  PrefsStore ok=new PrefsStore(context);
  FacetDrawable.setMode(context,false);
  String file=ok.exportToJsonString();
  FacetDrawable.setMode(context,true);
  SharedPreferences real=ok.raw();
  SharedPreferences denied=(SharedPreferences)java.lang.reflect.Proxy.newProxyInstance(
    SharedPreferences.class.getClassLoader(),new Class[]{SharedPreferences.class},(p,m,a)-> {
     if (!"edit".equals(m.getName())) return m.invoke(real,a);
     SharedPreferences.Editor ed=real.edit();
     return java.lang.reflect.Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
         new Class[]{SharedPreferences.Editor.class},(self,method,args)->{
          if ("commit".equals(method.getName())) return false;
          Object result=method.invoke(ed,args);
          return result==ed?self:result;
         });
    });
  PrefsStore failing=new PrefsStore(new ContextWrapper(context) {
   @Override public SharedPreferences getSharedPreferences(String name,int mode) {return denied;}
  });
  assertEquals(PrefsStore.ImportResult.WRITE_FAILED,failing.importBackup(file));
  assertTrue(FacetDrawable.isLoop(context));
  FacetDrawable.setMode(context,false);
  var old = new org.json.JSONObject(file);
  old.remove("highlightLoop");
  old.put("versionCode",113);
  old.put("versionName","1.10.0");
  assertTrue(ok.importBackup(old.toString()).saved());
  assertFalse(FacetDrawable.isLoop(context));
 }

 @Test @Config(qualifiers="en-rUS-w1320dp-h820dp-xhdpi")
 public void wideScreenKeepsPagesAndDockCentered() throws Exception {
  try(var host=Robolectric.buildActivity(MainActivity.class).setup()) {
   var chrome=host.get().studio;
   int width=2640;
   chrome.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                  View.MeasureSpec.makeMeasureSpec(1640, View.MeasureSpec.EXACTLY));
   chrome.layout(0,0,width,1640);
   Field f=StudioChrome.class.getDeclaredField("stack");f.setAccessible(true);
   FrameLayout stack=(FrameLayout)f.get(chrome);
   assertEquals(320,stack.getPaddingLeft());
   assertEquals(stack.getPaddingLeft(),stack.getPaddingRight());
   for (int i=0;i<3;i++) {chrome.show(i);assertEquals(i,chrome.current());}
  }
 }

 @Test public void largeProfile() throws Exception {
  Context ctx=RuntimeEnvironment.getApplication();
  PrefsStore store=new PrefsStore(ctx);
  String pkg="com.example.videoplayer.a000";
  PipLayout before=store.getSavedConfig(pkg).layout;
  assertTrue(store.saveLayout(pkg,before,before.with(PipLayout.X,23,true)).saved());
  String prefix=PipConstants.PREFIX_APP+pkg+":";
  Map<String,?> source=store.raw().getAll();
  SharedPreferences.Editor editor=store.raw().edit();
  int keys=0;
  for(int i=1;i<=400;i++){
   for(var item:source.entrySet())if(item.getKey().startsWith(prefix)){
    String k=item.getKey().replace(pkg,"com.example.videoplayer.a"+(1000+i));
    if(item.getValue() instanceof Integer)editor.putInt(k,(Integer)item.getValue());else editor.putBoolean(k,(Boolean)item.getValue());
    if(i==1)keys++;
   }
  }
  assertTrue(editor.commit());
  var backup=store.exportToJsonString();
  assertNotNull(backup);
  int bytes=backup.getBytes(StandardCharsets.UTF_8).length;
  boolean valid=store.previewImport(backup)!=null;
  System.out.println("401 synthetic layouts: keys per override="+keys+" JSON bytes="+bytes+" store parsed="+valid+" UI import limit="+PrefsStore.MAX_BACKUP_BYTES);
  assertTrue(valid);assertTrue(bytes>512*1024 && bytes<PrefsStore.MAX_BACKUP_BYTES);
  assertEquals(backup,PrefsStore.readDocument(new java.io.ByteArrayInputStream(backup.getBytes(StandardCharsets.UTF_8))));
  assertTrue(store.clearAppOverride(pkg).saved());
  assertTrue(store.importBackup(backup).saved());
  assertTrue(store.hasSavedProfile(pkg));
 }
}