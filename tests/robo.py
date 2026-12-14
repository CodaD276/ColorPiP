from pathlib import Path
import os,subprocess as sp,zipfile,sys,tempfile
u=Path(sys.argv[2]).absolute()
g=Path.home()/'.gradle/caches/modules-2/files-2.1'
m=Path(os.environ.get('COLORPIP_ROBO_SDK', Path.home()/'.m2/repository/org/robolectric/android-all-instrumented'))
api=int(sys.argv[1])
release={31:"12",32:"12.1"}.get(api,str(api-20))
outdir=u/('test'+str(api))
outdir.mkdir(exist_ok=True,parents=True)
sources=[]
classes=[]
import re
# The framework substitutes have the same fully qualified names in different groups.
# Compile each against the unmodified production JAR on its own classpath.
group=os.getenv("COLORPIP_REGRESSION")
directory=Path("tests/regression")/group if group else Path("tests")
if group: os.environ["CP_PROBES"]=str(directory.resolve())
for src in sorted(directory.glob("*.java" if group else "*/*.java")):
 if src.parent.name=="gpu": continue
 text=src.read_text(encoding="utf8")
 name=re.search(r"^package (.*?);",text,re.M)[1]+"."+src.stem
 if len(sys.argv)>3 and src.stem not in sys.argv[3:]: continue
 f=outdir/src.name
 f.write_text(re.sub(r"sdk\s*=\s*36","sdk="+str(api),text),encoding="utf8")
 if not group or src.stem.endswith(("Probe","Audit")): classes.append(name)
 sources.append(f)
assert classes
os.environ['CPUI']=str(outdir)
dest=Path(tempfile.mkdtemp(prefix="classes-",dir=outdir))
dest.mkdir(exist_ok=True,parents=True)
jars=[dest,Path.cwd()/'build/app-classes.jar',Path.cwd()/'build/xposed-stubs.jar']
for group in ['org.robolectric','junit','org.hamcrest','org.bouncycastle','androidx.annotation','org.conscrypt','org.yaml','com.google.testparameterinjector','com.google.auto.value','org.ow2.asm','com.google.guava','javax.inject','javax.annotation','com.google.errorprone','com.google.code.findbugs','com.google.j2objc','com.ibm.icu','com.almworks.sqlite4java','org.jetbrains.annotations','org.jspecify']:
 jars.extend(sorted((g/group).rglob('*.jar'),reverse=True))
jars.extend((g/'org.jetbrains.kotlin').rglob('kotlin-stdlib-2.4.20.jar'))
for group in ['androidx.test','androidx.test.espresso']:
 for aar in (g/group).rglob('*.aar'):
  out=outdir/(aar.stem+'.jar')
  out.write_bytes(zipfile.ZipFile(aar).read('classes.jar'))
  jars.append(out)
loc=dest/'com/android/tools'
loc.mkdir(exist_ok=True,parents=True)
(loc/'test_config.properties').write_text('android_merged_manifest=app/src/main/AndroidManifest.xml\nandroid_resource_apk=build/unsigned-unaligned.apk\nandroid_custom_package=com.local.colorpip\nandroid_merged_assets=app/src/main/assets\nandroid_merged_resources=app/src/main/res\n')
sdk=Path(os.environ['ANDROID_HOME'])/'platforms/android-36/android.jar'
cp=os.pathsep.join(str(k) for k in jars if '1.80.2' not in str(k))
sp.run(['javac','-proc:none','-encoding','UTF-8','-cp',cp+os.pathsep+str(sdk),'-d',dest,*sources],check=True)
args=['java','--add-opens=java.base/jdk.internal.access=ALL-UNNAMED','--add-opens=java.base/java.io=ALL-UNNAMED','--add-opens=java.base/java.lang=ALL-UNNAMED','-Xmx1700m','-Djava.awt.headless=true','-Dfile.encoding=UTF-8','-Dstdout.encoding=UTF-8','-Dstderr.encoding=UTF-8','-Drobolectric.graphicsMode=NATIVE', '-Drobolectric.offline=true','-Drobolectric.dependency.dir='+str(next(m.glob(release+'-robolectric-*-i7'))),'-cp',cp+os.pathsep+str(sdk),'org.junit.runner.JUnitCore',*classes]
if os.environ.get('CP_CAPTURE')=='yes':
 args.insert(1,'-Dcp.capture=true')
with open(outdir/'robo.log','w',encoding='utf8') as log:
 rc=sp.run(args,stdout=log,stderr=sp.STDOUT).returncode
lines=(outdir/'robo.log').read_text(encoding='utf8',errors='replace').splitlines()
print("API",api," ".join(classes),flush=True)
print("\n".join(x for x in lines if not ("Davey!" in x or "Matching wrappers" in x))[-2500:])
sys.exit(rc)
