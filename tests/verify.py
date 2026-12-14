"""Offline verification. Run from repo root with JDK 21 on PATH and ANDROID_HOME set."""
import argparse,os,re,subprocess as sp,sys,tempfile,zipfile
from pathlib import Path

def run(*cmd):
    print(">",Path(str(cmd[0])).name, str(cmd[-1])[-80:],flush=True)
    sp.run(cmd,check=True)

def py(script,*args):
    run(sys.executable,"-X","utf8",script,*args)

def main():
    ap=argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--out",type=Path,default=Path("build/qa"))
    ap.add_argument("--built",action="store_true",help="Use existing production build")
    ap.add_argument("--apis",nargs="*",type=int,default=[33,34,36,37])
    ap.add_argument("--gpu",nargs=3,metavar=("R3_SOURCE","ANGLE_DIR","JNA_JAR"))
    p=ap.parse_args()
    if not p.built: py("build.py")
    out=p.out.absolute()
    out.mkdir(exist_ok=True,parents=True)
    sdk=Path(os.environ["ANDROID_HOME"])/"platforms/android-36/android.jar"
    with zipfile.ZipFile("build/unsigned-unaligned.apk") as apk:
        for name in ("LICENSE","NOTICE"):
            assert apk.read("assets/"+name)==Path(name).read_bytes(), name
        notice=apk.read("assets/NOTICE").decode("utf8")
        assert "Copyright © 2026 CodaD276" in notice and "https://github.com/CodaD276/ColorPiP" in notice
    prod=Path("build/app-classes.jar")
    with zipfile.ZipFile(prod) as z:
        assert all(not x.startswith(("android/","de/robv/","org/junit/")) and
                   not x.endswith(("Check.class","Test.class")) for x in z.namelist())
    with tempfile.TemporaryDirectory(dir=out) as tmp:
        dest=Path(tmp)
        cp=os.pathsep.join(map(str,[dest,prod,"build/xposed-stubs.jar",sdk]))
        files=sorted(Path("tests").glob("*Check.java"))
        run("javac","-proc:none","-encoding","UTF-8","-cp",cp,"-d",dest,*files)
        for file in files:
            pkg=re.search(r"^package (.*?);",file.read_text(encoding="utf8"),re.M)
            name=(pkg[1]+"." if pkg else "")+file.stem
            run("java","-ea","-Dfile.encoding=UTF-8","-cp",cp,name)
        print("JVM suites OK:",len(files),flush=True)
        py("tests/window/close.py",dest/"close")
    for api in p.apis: py("tests/robo.py",str(api),out)
    if p.gpu: py("tests/gpu/bench.py",p.gpu[0],out/"gpu",*p.gpu[1:])
    print("Verification passed",flush=True)

if __name__=="__main__": main()
