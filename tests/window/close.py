from pathlib import Path
import subprocess as sp,sys
d=Path(sys.argv[1])
d.mkdir(exist_ok=True,parents=True)
src=Path("app/src/main/java/com/local/colorpip/xposed")
def fake(path,body):
 p=d/(path.split('.')[-1]+'.java')
 p.write_text("package "+path.rsplit('.',1)[0]+";\n"+body+"\n")
fake('android.content.ComponentName','public class ComponentName {String s;public ComponentName(String p){s=p;} public String getPackageName(){return s;} public String getClassName(){return s;}}')
fake('android.content.Intent','public class Intent{public static final int FLAG_RECEIVER_FOREGROUND=1; public Intent(String a){}public Intent setPackage(String a){return this;}public Intent addFlags(int a){return this;}public Intent putExtra(String a,Object b){return this;}}')
fake('android.os.SystemClock','public class SystemClock {public static long uptimeMillis(){return 1L;}public static long elapsedRealtimeNanos(){return 1000000L;}}')
fake('com.local.colorpip.core.PipConstants','public class PipConstants {public static final String BILI_PACKAGE="tv.danmaku.bili",ACTION_PIP_CLOSED="close";public static boolean isBiliFamilyPackage(String s){return BILI_PACKAGE.equals(s);}}')
fake('android.graphics.Rect','public class Rect {public Rect(){} public Rect(int a,int b,int c,int d){} public int width(){return 800;} public int height(){return 450;} public boolean isEmpty(){return false;}}')
fake('android.media.session.MediaController','public class MediaController {public Object getSessionToken(){return this;}public int pauses;public String owner="video";public String getPackageName(){return owner;} public MediaController getTransportControls(){return this;} public boolean gone; public void pause(){if(gone)throw new IllegalStateException();pauses++;}}')
fake('android.util.Log','public class Log {public static int w(String a,String b,Throwable e){return 0;}public static int i(String a,String b){return 0;}public static int d(String a,String b,Throwable e){return 0;}}')
fake('android.content.Context','public class Context {public void sendBroadcast(Intent i){}public <T> T getSystemService(Class<T> c){return c.cast(new android.view.WindowManager());}public Context getResources(){return this;}public Context getDisplayMetrics(){return this;}public float density=3;}')
fake('android.view.View','public class View{public android.content.Context getContext(){return new android.content.Context();}}')
fake('android.view.WindowManager','public class WindowManager {public static boolean allowed=true;public boolean isCrossWindowBlurEnabled(){return allowed;}}')
fake('android.view.SurfaceControl','''public class SurfaceControl {
 public float alpha=1;public boolean visible=true;public static int peak,alive;
 public boolean valid=true; public boolean isValid(){return valid;} public static boolean fail;public void release(){alive--;}
 public static class Builder {
 public Builder setName(String s){return this;}public Builder setParent(SurfaceControl p){return this;}public void setEffectLayer(){}
 public SurfaceControl build(){alive++;return new SurfaceControl();}}
 public static class Transaction implements AutoCloseable {
 public Transaction setLayer(SurfaceControl c,int i){return this;}
 public Transaction setCrop(SurfaceControl c,android.graphics.Rect r){return this;}
 public Transaction setVisibility(SurfaceControl c,boolean b){c.visible=b;return this;}
 public Transaction reparent(SurfaceControl c,SurfaceControl d){return this;}
 public Transaction setAlpha(SurfaceControl c,float f){c.alpha=f;return this;}
 public void setBackgroundBlurRadius(SurfaceControl c,int r){peak=Math.max(peak,r);}
 public void apply(){if(fail){fail=false; throw new IllegalStateException();}}public void close(){}}
}''')
fake('android.view.animation.LinearInterpolator','public class LinearInterpolator{}')
fake('android.animation.Animator','public class Animator{}')
fake('android.animation.AnimatorListenerAdapter','public class AnimatorListenerAdapter {public void onAnimationEnd(Animator a){}}')
fake('android.animation.ValueAnimator','''public class ValueAnimator extends Animator {
 public static ValueAnimator last; public float f; public AnimatorListenerAdapter l;
 public interface Update {void onUpdate(ValueAnimator v);}
 Update u;public static ValueAnimator ofFloat(float a,float b){return last=new ValueAnimator();}
 public static boolean areAnimatorsEnabled(){return true;}
 public void addUpdateListener(Update c){u=c;} public void addListener(AnimatorListenerAdapter e){l=e;}
 public void start(){f=.55f;u.onUpdate(this);}
 public void end(){f=1;u.onUpdate(this);cancel();}public void cancel(){l.onAnimationEnd(this);}
 public float getAnimatedFraction(){return f;}public void setDuration(int t){}public void setInterpolator(Object o){}
}''')
fake('de.robv.android.xposed.XposedHelpers','''public class XposedHelpers {
 public static Object callMethod(Object a,String n,Object... args){
 try{for(var m:a.getClass().getDeclaredMethods())if(m.getName().equals(n)){m.setAccessible(true);return m.invoke(a,args);}}
 catch(Exception e){throw new IllegalStateException(e);}throw new NoSuchMethodError(n);}
}''')
ns='com.local.colorpip.xposed.'
fake(ns+'PipWindow','class PipWindow {static String itemToken(android.media.session.MediaController media){return "item";}}')
hook=(src/'SystemUiPipHook.java').read_text()
def method(n):
 a=hook.index('    static Object '+n+'(')
 return hook[a:hook.index('\n    }',a)+6]
fake(ns+'SystemUiPipHook','import java.lang.reflect.*;\nclass SystemUiPipHook {\n'+method("getFieldValue")+'\n'+method("callMethodZero")+'\n}')
fake(ns+'CloseModel','''import android.animation.*;import android.view.*;import android.graphics.Rect;import android.media.session.*;import android.content.ComponentName;
public class CloseModel {
 Object mPipScheduler=this,mPipTransitionState=this,mPipTransitionController=this,mPipBoundsState=this,mShellTaskOrganizer=this;
 static class Task {
 int taskId,userId=0,displayId=0,mode=1,launchIntoPipHostTaskId=-1,lastParentTaskIdBeforePip=44;
 boolean isVisible=false;
 ComponentName topActivity=new ComponentName("video");
 Object token=new Object();Object getToken(){return token;}int getWindowingMode(){return mode;}
 Task(int n){taskId=n;}}
 static final int EXITING_PIP=8;
 int state=EXITING_PIP,cleanups;
 Object mFinishCallback;
 int getState(){return state;}
 void cleanUpState(){cleanups++;state=9;}
 Task pip=new Task(45),parent=new Task(44);
 Object getRunningTaskInfo(int id){return parent;}Object getPipTaskInfo(){return pip;}Object getPipTaskToken(){return pip.token;}
 SurfaceControl leash=new SurfaceControl();Rect getBounds(){return new Rect();}SurfaceControl getPinnedTaskLeash(){return leash;}
 Object mCloseAction;boolean pinned=true,sameMedia=true;boolean isInPip(){return pinned;}int remove,expand,reorder,commit,fallback,hidden;boolean fail;
 Object getRemovePipTransaction(){remove++;return this;}Object getExitPipViaExpandTransaction(){expand++;return this;}
 void reorder(Object t,boolean toFront){assert t==parent.token && !toFront;reorder++;}
 void hideMenu(int mode,boolean resize){assert mode==0 && !resize;hidden++;}
 void startRemoveTransition(Object arg,boolean fade){assert hidden==1 && !fade && arg==this;if(fail)throw new IllegalStateException();commit++;}
 void onPipDismiss(){fallback++;}
 MediaController session=new MediaController();
 boolean begin(){return PipClose.begin(new View(),this,this,session,pip.topActivity.getPackageName(),()->sameMedia);}
 static class Change {
  Object former;int mode=4;SurfaceControl layer=new SurfaceControl();Task task;
  Object getLastParent(){return former;}int getMode(){return mode;}Task getTaskInfo(){return task;}
  SurfaceControl getLeash(){return layer;}Change(Object a){former=a;}
 }
 static class Info {
  int type=1003;java.util.List<Change> list;
  java.util.List<Change> getChanges(){return list;}int getType(){return type;}
 }
 static void transfer(CloseModel m,boolean join){
  Change player=new Change(m.pip.token),unrelated=new Change(new Object()),opening=new Change(m.pip.token),
         entireTask=new Change(m.pip.token);
  opening.mode=1;entireTask.task=m.parent;
  Info info=new Info();info.list=java.util.List.of(unrelated,opening,entireTask,player);
  SurfaceControl.Transaction tx=new SurfaceControl.Transaction();
  info.type=1;assert PipClose.hideTransferredPlayer(info,tx)==null;assert player.layer.visible;
  info.type=1003;Object token=PipClose.hideTransferredPlayer(info,tx);
  assert token==(join?m.pip.token:null);
  PipClose.finishTransferredExit(m,new Object());
  m.mFinishCallback=new Object();PipClose.finishTransferredExit(m,token);
  m.mFinishCallback=null;m.state=4;PipClose.finishTransferredExit(m,token);
  assert m.cleanups==0;
  m.state=CloseModel.EXITING_PIP;PipClose.finishTransferredExit(m,token);
  PipClose.finishTransferredExit(m,token);
  assert m.cleanups==(join?1:0);
  assert player.layer.visible!=join && unrelated.layer.visible && opening.layer.visible && entireTask.layer.visible;
  player.layer.visible=true;assert PipClose.hideTransferredPlayer(info,tx)==null;assert player.layer.visible;
 }
 public static void main(String[] args){
 for(int n=0;n<15;n++){
 CloseModel m=new CloseModel();WindowManager.allowed=n!=10;SurfaceControl.peak=0;
 switch(n){case 1:m.parent=null;break;case 2:m.parent.userId=1;break;case 3:m.parent.displayId=2;break;
 case 4:m.parent.mode=6;break;case 5:m.parent.topActivity=new ComponentName("other");break;case 6:m.pip.lastParentTaskIdBeforePip=-1;break;
 case 7:m.pip.launchIntoPipHostTaskId=91;break;case 8:m.parent.isVisible=true;break;case 9:m.parent.taskId=71;break;
 case 11:m.session.owner="music";break;case 12:m.fail=true;break;}
 boolean allow=n==0 ||n==8 || n>=10;
 assert PipClose.isPlayerHost(m.pip,m.parent)==allow;
 assert PipClose.shouldExpand(m,m.parent)==allow;
 if(n==11){assert !m.begin() && m.session.pauses==0 && m.commit==0;continue;}
 assert m.begin() && m.begin();assert m.session.pauses==1;
 assert m.leash.alpha>0 && m.leash.alpha<1 && m.commit==0;
 assert (SurfaceControl.peak>0)==WindowManager.allowed;
 if(n==13)m.pip.token=new Object();
 if(n==14)PipClose.detach(m);else ValueAnimator.last.end();
 assert !PipClose.isClosing(m) && SurfaceControl.alive==0;
 if(n>=12){assert m.commit==0 && m.leash.alpha==1f && m.fallback==(n==12?1:0);continue;}
 boolean join=n==0||n>=10;
 transfer(m,join);\n assert m.commit==1 && m.leash.alpha==0 && m.expand==(join?1:0) && m.reorder==m.expand && m.remove==1-m.expand;
 }
 CloseModel app=new CloseModel();
 app.pip.topActivity=app.parent.topActivity=new ComponentName("tv.danmaku.bili");
 assert PipClose.shouldExpand(app,app.parent);
 assert !PipClose.shouldExpand(app,app.pip);
 app.pinned=false;assert !PipClose.shouldExpand(app,app.parent);
 app.pinned=true;app.parent.userId=1;assert !PipClose.shouldExpand(app,app.parent);
 app.parent.userId=0;app.parent.displayId=1;assert !PipClose.shouldExpand(app,app.parent);
 app.parent.displayId=0;app.parent.taskId=43;assert !PipClose.shouldExpand(app,app.parent);
 app.parent.taskId=44;app.parent.topActivity=new ComponentName("other");assert !PipClose.shouldExpand(app,app.parent);
 app.parent.topActivity=app.pip.topActivity;
 app.session.owner="tv.danmaku.bili";
 CloseModel rejected=new CloseModel();rejected.session.gone=true;
 assert !rejected.begin() && !PipClose.isClosing(rejected);
 assert !PipClose.begin(new View(),rejected,rejected,null,"video",()->true);
 assert app.begin();assert !PipClose.shouldExpand(app,app.parent);PipClose.detach(app);
 CloseModel stale=new CloseModel();stale.leash.valid=false;
 assert !stale.begin() && stale.session.pauses==0 : "invalid window received pause";
 stale.leash.valid=true;stale.mCloseAction=new Object();assert !stale.begin() && stale.session.pauses==0;
 stale.mCloseAction=null;assert stale.begin();
 stale.pip=new Task(46);stale.leash=new SurfaceControl();assert stale.begin();
 assert stale.session.pauses==2 : "new task lost X on reused controller";
 PipClose.detach(stale);PipClose.detach(stale);assert SurfaceControl.alive==0;
 for(int i=0;i<4;i++){
  CloseModel swapped=new CloseModel();assert swapped.begin();
  if(i==0)swapped.sameMedia=false;
  if(i==1)swapped.pip.userId=2;
  if(i==2)swapped.pip.displayId=3;
  if(i==3)swapped.pip.topActivity=new ComponentName("newPage");
  ValueAnimator.last.end();assert swapped.commit==0 && swapped.leash.alpha==1f && SurfaceControl.alive==0;
 }
 CloseModel changed=new CloseModel();changed.sameMedia=false;
 assert changed.begin() && changed.session.pauses==0 && !PipClose.isClosing(changed);
 CloseModel interrupted=new CloseModel();
 assert interrupted.begin();SurfaceControl.fail=true;ValueAnimator.last.end();
 assert !PipClose.isClosing(interrupted) && SurfaceControl.alive==0;
 System.out.println("15 close cases plus missing/rejected media, invalid layer, custom X, reused controller, detach, frame failure and transfer passed");}
}''')
sp.run(['javac','--release','11','-encoding','UTF-8','-d',d,*d.glob('*.java'),src/'PipClose.java',src/'PipSoftExit.java'],check=True)
sp.run(['java','-ea','-cp',d,ns+'CloseModel'],check=True)
