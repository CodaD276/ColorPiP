#!/usr/bin/env python3
"""
Minimal, Gradle-free build script for ColorPiP.

Toolchain resolution (first match wins):
  JDK          : $JAVA_HOME -> javac on PATH -> local.properties (jdk.dir)
  Android SDK  : $ANDROID_HOME -> $ANDROID_SDK_ROOT -> local.properties (sdk.dir)
  Platform     : $ANDROID_PLATFORM (default: android-36)
  Build tools  : $ANDROID_BUILD_TOOLS (default: newest installed version)

Signing (optional, for release builds):
  $COLORPIP_KEYSTORE, $COLORPIP_KEYSTORE_PASS, $COLORPIP_KEY_ALIAS, $COLORPIP_KEY_PASS
  python build.py --release requires all publisher credentials (key password defaults to store password).
  A development build without publisher credentials uses build/debug.keystore.
"""
import argparse
import os
import re
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

PROJECT_DIR = Path(__file__).resolve().parent
MAIN_DIR = PROJECT_DIR / "app" / "src" / "main"
BUILD_DIR = PROJECT_DIR / "build"
DIST_DIR = PROJECT_DIR / "dist"

IS_WINDOWS = os.name == "nt"
EXE = ".exe" if IS_WINDOWS else ""
BAT = ".bat" if IS_WINDOWS else ""


def load_local_properties() -> dict:
    props = {}
    path = PROJECT_DIR / "local.properties"
    if not path.exists():
        return props
    for raw in path.read_text(encoding="utf-8", errors="replace").splitlines():
        line = raw.strip()
        if not line or line.startswith("#") or line.startswith("!") or "=" not in line:
            continue
        k, v = line.split("=", 1)
        val = v.strip().replace("\\\\", "\\").replace("\\:", ":")
        props[k.strip()] = val
    return props


def _fail(msg):
    print(f"\nERROR: {msg}", file=sys.stderr)
    sys.exit(1)


def resolve_jdk_bin(local_props: dict) -> Path:
    candidates = []
    if os.environ.get("JAVA_HOME"):
        candidates.append(Path(os.environ["JAVA_HOME"]) / "bin")
    javac_on_path = shutil.which("javac")
    if javac_on_path:
        candidates.append(Path(javac_on_path).resolve().parent)
    if local_props.get("jdk.dir"):
        candidates.append(Path(local_props["jdk.dir"]) / "bin")
    for c in candidates:
        if (c / f"javac{EXE}").exists():
            return c
    _fail("JDK 17+ not found. Set JAVA_HOME, put javac on PATH, or configure jdk.dir in local.properties.")


def resolve_sdk(local_props: dict) -> Path:
    for key in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        if os.environ.get(key) and Path(os.environ[key]).exists():
            return Path(os.environ[key])
    if local_props.get("sdk.dir") and Path(local_props["sdk.dir"]).exists():
        return Path(local_props["sdk.dir"])
    _fail("Android SDK not found. Set ANDROID_HOME / ANDROID_SDK_ROOT or configure sdk.dir in local.properties.")


def _version_key(name: str):
    return [int(p) if p.isdigit() else 0 for p in re.split(r"[.\-]", name)]


def resolve_build_tools(sdk: Path) -> Path:
    wanted = os.environ.get("ANDROID_BUILD_TOOLS")
    root = sdk / "build-tools"
    if wanted:
        p = root / wanted
        if not p.exists():
            _fail(f"Build tools {wanted} not found in {root}")
        return p
    if not root.exists():
        _fail(f"No build-tools directory in {sdk}. Install via sdkmanager \"build-tools;36.0.0\".")
    versions = sorted((d for d in root.iterdir() if d.is_dir()), key=lambda d: _version_key(d.name))
    if not versions:
        _fail(f"No build-tools installed in {root}.")
    return versions[-1]


def read_version_name() -> str:
    manifest = (MAIN_DIR / "AndroidManifest.xml").read_text(encoding="utf-8")
    version = re.search(r'android:versionName="([^"]+)"', manifest).group(1)
    code = re.search(r'android:versionCode="(\d+)"', manifest).group(1)
    constants = (MAIN_DIR / "java/com/local/colorpip/core/PipConstants.java").read_text(encoding="utf-8")
    if f'MODULE_VERSION_NAME = "{version}";' not in constants or f'MODULE_VERSION_CODE = {code};' not in constants:
        _fail("Manifest and runtime diagnostics versions differ.")
    for name in ("README.md", "README.zh-CN.md"):
        if f"dist/ColorPiP-v{version}-dev.apk" not in (PROJECT_DIR / name).read_text(encoding="utf-8"):
            _fail(f"Update the development APK path in {name}.")
    return version


def verify_icons(resources):
    expected = (PROJECT_DIR / "stable-resource-ids.txt").read_text(encoding="utf-8")
    linked = {name: value for value, name in re.findall(r"resource (0x\w+) drawable/(\w+)", resources)}
    pins = re.findall(r"drawable/(\w+) = (0x\w+)", expected)
    missing = {name for name in linked if name.startswith("ic_ios_")} - set(dict(pins))
    if missing:
        _fail("Unpinned iOS menu icons: " + ", ".join(sorted(missing)))
    if not pins or any(linked.get(name) != value for name, value in pins):
        _fail("A pinned RemoteAction drawable is missing or has a different resource ID.")
    print(f"Verified: {len(pins)} stable drawable IDs.")


def run_cmd(cmd, env=None, quiet=False):
    print(">>", " ".join(str(x) for x in cmd))
    res = subprocess.run([str(x) for x in cmd], env=env, capture_output=True)
    stdout = res.stdout.decode("utf-8", errors="replace") if res.stdout else ""
    try:
        stderr = res.stderr.decode("utf-8") if res.stderr else ""
    except UnicodeDecodeError:
        stderr = res.stderr.decode("gbk", errors="replace") if res.stderr else ""
    if stdout and not quiet:
        print(stdout.rstrip())
    if stderr:
        print(stderr.rstrip(), file=sys.stderr)
    if res.returncode != 0:
        raise RuntimeError(f"Command failed ({res.returncode}): {cmd[0]}")
    return stdout


def collect_files(root: Path, suffix: str):
    return sorted(str(p) for p in root.rglob(f"*{suffix}") if p.is_file())


def main():
    parser = argparse.ArgumentParser(description="Build ColorPiP with the Android SDK.")
    parser.add_argument("--release", action="store_true", help="require a publisher signing key")
    release = parser.parse_args().release
    if release:
        required = ("COLORPIP_KEYSTORE", "COLORPIP_KEYSTORE_PASS", "COLORPIP_KEY_ALIAS")
        missing = [name for name in required if not os.environ.get(name)]
        if missing:
            _fail("Missing publisher signing environment: " + ", ".join(missing))
        if Path(os.environ["COLORPIP_KEYSTORE"]).resolve() == (BUILD_DIR / "debug.keystore").resolve():
            _fail("The development key cannot be used for a release build.")
    local_props = load_local_properties()
    jdk_bin = resolve_jdk_bin(local_props)
    sdk = resolve_sdk(local_props)
    platform = os.environ.get("ANDROID_PLATFORM", "android-36")
    build_tools = resolve_build_tools(sdk)

    javac = jdk_bin / f"javac{EXE}"
    jar = jdk_bin / f"jar{EXE}"
    keytool = jdk_bin / f"keytool{EXE}"
    android_jar = sdk / "platforms" / platform / "android.jar"
    aapt2 = build_tools / f"aapt2{EXE}"
    d8 = build_tools / f"d8{BAT}"
    zipalign = build_tools / f"zipalign{EXE}"
    apksigner = build_tools / f"apksigner{BAT}"
    dexdump = build_tools / f"dexdump{EXE}"

    for tool in (javac, jar, keytool, android_jar, aapt2, d8, zipalign, apksigner, dexdump):
        if not tool.exists():
            _fail(f"Missing toolchain file: {tool}")

    print(f"JDK         : {jdk_bin}")
    print(f"Android SDK : {sdk}")
    print(f"Platform    : {platform}")
    print(f"Build tools : {build_tools.name}")

    env = os.environ.copy()
    env["JAVA_HOME"] = str(jdk_bin.parent)
    env["PATH"] = f"{jdk_bin}{os.pathsep}{env.get('PATH', '')}"

    version_name = read_version_name()
    channel = "" if release else "-dev"
    output_apk = DIST_DIR / f"ColorPiP-v{version_name}{channel}.apk"

    if BUILD_DIR.exists():
        for sub in ("stub_classes", "gen", "classes", "dex"):
            p = BUILD_DIR / sub
            if p.exists():
                shutil.rmtree(p)
        for f in ("xposed-stubs.jar", "app-classes.jar", "res.zip", "unsigned-unaligned.apk", "unsigned-aligned.apk"):
            fp = BUILD_DIR / f
            if fp.exists():
                fp.unlink()
    BUILD_DIR.mkdir(parents=True, exist_ok=True)
    DIST_DIR.mkdir(parents=True, exist_ok=True)

    # 1. Compile-only Xposed API stubs (never packaged into the APK).
    stub_classes = BUILD_DIR / "stub_classes"
    stub_classes.mkdir(parents=True, exist_ok=True)
    stub_sources = collect_files(PROJECT_DIR / "stubs", ".java")
    run_cmd([javac, "--release", "11", "-encoding", "UTF-8", "-cp", android_jar, "-d", stub_classes, *stub_sources], env)
    stubs_jar = BUILD_DIR / "xposed-stubs.jar"
    run_cmd([jar, "cf", stubs_jar, "-C", stub_classes, "."], env)

    # 2. Resources.
    res_zip = BUILD_DIR / "res.zip"
    run_cmd([aapt2, "compile", "--dir", MAIN_DIR / "res", "-o", res_zip], env)
    gen_dir = BUILD_DIR / "gen"
    gen_dir.mkdir(parents=True, exist_ok=True)
    unsigned_unaligned = BUILD_DIR / "unsigned-unaligned.apk"
    run_cmd([
        aapt2, "link",
        "-I", android_jar,
        "--manifest", MAIN_DIR / "AndroidManifest.xml",
        # The running SystemUI keeps these RemoteAction resource IDs across APK updates.
        "--stable-ids", PROJECT_DIR / "stable-resource-ids.txt",
        "-A", MAIN_DIR / "assets",
        "-R", res_zip,
        "--java", gen_dir,
        "--auto-add-overlay",
        "-o", unsigned_unaligned,
    ], env)

    verify_icons(run_cmd([aapt2, "dump", "resources", unsigned_unaligned], env, quiet=True))

    # 3. Java sources.
    classes_dir = BUILD_DIR / "classes"
    classes_dir.mkdir(parents=True, exist_ok=True)
    app_sources = collect_files(MAIN_DIR / "java", ".java")
    gen_sources = collect_files(gen_dir, ".java")
    cp = f"{android_jar}{os.pathsep}{stubs_jar}"
    run_cmd([
        javac, "--release", "11", "-encoding", "UTF-8",
        "-Xlint:-options",
        "-cp", cp,
        "-d", classes_dir,
        *app_sources, *gen_sources,
    ], env)

    # 4. Dex (only app classes; stubs stay out).
    app_classes_jar = BUILD_DIR / "app-classes.jar"
    run_cmd([jar, "cf", app_classes_jar, "-C", classes_dir, "."], env)
    dex_dir = BUILD_DIR / "dex"
    dex_dir.mkdir(parents=True, exist_ok=True)
    run_cmd([d8, "--release", "--min-api", "31", "--lib", android_jar, "--output", dex_dir, app_classes_jar], env)
    classes_dex = dex_dir / "classes.dex"
    if not classes_dex.exists():
        raise RuntimeError("d8 did not produce classes.dex")

    dex_dump = run_cmd([dexdump, "-f", classes_dex], env, quiet=True)
    leaked = [line.strip() for line in dex_dump.splitlines()
              if "Class descriptor" in line and "Lde/robv/android/xposed/" in line]
    if leaked:
        raise RuntimeError(f"Xposed stub class leaked into classes.dex: {leaked}")
    print("Verified: classes.dex has zero Xposed stub class definitions.")

    with zipfile.ZipFile(unsigned_unaligned, "a") as zf:
        zf.write(classes_dex, "classes.dex", compress_type=zipfile.ZIP_STORED)
        for notice in ("LICENSE", "NOTICE"):
            zf.write(PROJECT_DIR / notice, "assets/" + notice, compress_type=zipfile.ZIP_DEFLATED)

    unsigned_aligned = BUILD_DIR / "unsigned-aligned.apk"
    run_cmd([zipalign, "-f", "-p", "4", unsigned_unaligned, unsigned_aligned], env)

    # 5. Sign.
    ks_env = os.environ.get("COLORPIP_KEYSTORE")
    if ks_env:
        keystore = Path(ks_env)
        ks_pass = os.environ.get("COLORPIP_KEYSTORE_PASS", "")
        key_alias = os.environ.get("COLORPIP_KEY_ALIAS", "release")
        key_pass = os.environ.get("COLORPIP_KEY_PASS", ks_pass)
        if not keystore.exists():
            _fail(f"COLORPIP_KEYSTORE points to a missing file: {keystore}")
    else:
        keystore = BUILD_DIR / "debug.keystore"
        ks_pass, key_alias, key_pass = "android", "androiddebugkey", "android"
        if not keystore.exists():
            run_cmd([
                keytool, "-genkeypair", "-v",
                "-keystore", keystore,
                "-alias", key_alias,
                "-keyalg", "RSA",
                "-keysize", "2048",
                "-validity", "10000",
                "-storepass", ks_pass,
                "-keypass", key_pass,
                "-dname", "CN=ColorPiP Debug,O=Local,C=CN",
            ], env)

    env["COLORPIP_SIGN_STORE"] = ks_pass
    env["COLORPIP_SIGN_KEY"] = key_pass
    signed_tmp = output_apk.with_suffix(".apk.tmp")
    if signed_tmp.exists():
        signed_tmp.unlink()
    run_cmd([
        apksigner, "sign",
        "--ks", keystore,
        "--ks-key-alias", key_alias,
        "--ks-pass", "env:COLORPIP_SIGN_STORE",
        "--key-pass", "env:COLORPIP_SIGN_KEY",
        "--v4-signing-enabled", "false",
        "--out", signed_tmp,
        unsigned_aligned,
    ], env)

    run_cmd([apksigner, "verify", "--verbose", "--print-certs", signed_tmp], env)
    run_cmd([aapt2, "dump", "badging", signed_tmp], env)
    signed_tmp.replace(output_apk)
    print(f"\nBUILD SUCCESS: {output_apk} ({output_apk.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
