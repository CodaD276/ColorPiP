package com.local.colorpip.ui;
import android.view.*;
import android.widget.*;
import android.os.*;
import java.time.Duration;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import com.local.colorpip.core.*;
import static com.local.colorpip.ui.StudioCheck.field;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=36, qualifiers="zh-rCN-w412dp-h915dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class DiagnosticRouteCheck {
 @Test public void diagnosticRouteInteractivity() throws Exception {
  try(var ctrl=Robolectric.buildActivity(DiagnosticsActivity.class).setup()) {
   DiagnosticsActivity h = ctrl.get();
   Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(800));
   var r = new DiagnosticsActivity.DiagReport();
   r.worldReadable=r.selfHook=r.sysServerLiveProbe=true;
   r.appItems.add(new DiagnosticsActivity.AppDiagItem("org.example.media","Player",true,true,false,false,null));
   Bundle b=new Bundle();
   b.putBoolean("alive",true);
   b.putInt("version_code",PipConstants.MODULE_VERSION_CODE);
   b.putString("version_name",PipConstants.MODULE_VERSION_NAME);
   b.putBoolean("shell_supported",true); b.putString("shell_runtime", "PiP2"); b.putBoolean("prefs_readable",true); b.putBoolean("g2_ready",true);
   r.readSystemUi(true,b);
   h.renderDiagnostics(r);
   DiagnosticRoute route=field(h,"topologyContainer");
   View root=h.getWindow().getDecorView();
   root.measure(View.MeasureSpec.makeMeasureSpec(1236,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(2745,View.MeasureSpec.EXACTLY));
   root.layout(0,0,1236,2745);
   StudioCheck.capture(root,"route");
   assertTrue(route.getChildAt(2).getBackground() instanceof FacetDrawable);
   TextView check=field(h,"recheck");
   View button=(View)check.getParent();
   var old=button.getBackground();
   TextView note=(TextView)route.getChildAt(8);
   for(int i:new int[]{4,6,0,2}) {
    String prev=note.getText().toString();
    assertTrue(route.getChildAt(i).performClick());
    assertNotEquals(prev,note.getText().toString());
    assertSame(old,button.getBackground());
    for(int j=0;j<7;j+=2)assertEquals(i==j,route.getChildAt(j).getBackground() instanceof FacetDrawable);
   }
   b.remove("version_name");r.readSystemUi(true,b);h.renderDiagnostics(r);
   assertFalse(route.getChildAt(2).getBackground() instanceof FacetDrawable);
   b.putString("version_name",PipConstants.MODULE_VERSION_NAME);r.readSystemUi(true,b);h.renderDiagnostics(r);
   assertTrue(route.getChildAt(2).getBackground() instanceof FacetDrawable);
   LinearLayout repairs=field(h,"repairs");
   assertEquals(0,repairs.getChildCount());
   ViewGroup group=(ViewGroup)repairs.getParent();
   View disclosure=group.getChildAt(group.indexOfChild(repairs)-1);
   assertTrue(disclosure.performClick()); assertTrue(repairs.getChildCount()>0);
   assertEquals(View.VISIBLE,repairs.getVisibility());
   assertTrue(disclosure.performClick()); assertEquals(View.GONE,repairs.getVisibility());
  }
 }
 @Test public void directLinksPreviewWithoutCopy() throws Exception {
  try (var hub=Robolectric.buildActivity(DiagnosticsActivity.class).setup()){
   var h=hub.get();
   var manager=h.getSystemService(android.content.ClipboardManager.class);
   manager.setPrimaryClip(android.content.ClipData.newPlainText("sentinel","untouched"));
   for(boolean controls:new boolean[]{true,false}){
    if(controls) DiagnosticsActivity.openControls(h);
    else DiagnosticsActivity.openFeedback(h);
    var intent=Shadows.shadowOf(h).getNextStartedActivity();
    assertNotNull(intent);
    try(var ctrl=Robolectric.buildActivity(DiagnosticsActivity.class,intent).setup()){
     var screen=ctrl.get();
     Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1600));
     for(int i=0;i<100 && (boolean)field(screen,"scanning");i++){Thread.sleep(20);Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20));}
     assertFalse((boolean)field(screen,"scanning"));
     var sheet=StudioCheck.dialog();
     int title=controls?com.local.colorpip.R.string.source_controls:com.local.colorpip.R.string.feedback_preview;
     assertNotNull(StudioCheck.named(sheet.getWindow().getDecorView(),screen.getString(title)));
     assertEquals("untouched",manager.getPrimaryClip().getItemAt(0).getText().toString());
     sheet.dismiss();
    }
   }
  }
 }
}