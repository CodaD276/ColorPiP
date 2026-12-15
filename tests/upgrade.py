"""Check a signed candidate against one or more trusted, previously shipped APKs."""
import argparse
from pathlib import Path
import re
import subprocess
import sys

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import build


def inspect(apk, tools):
    def read(tool, *args):
        return subprocess.check_output([tools / tool, *args, apk], encoding="utf-8")

    verification = read("apksigner" + build.BAT, "verify", "--print-certs")
    certificates = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$",
                              verification, re.MULTILINE)
    if len(certificates) != 1:
        raise SystemExit(f"{apk.name} must have exactly one verified signing certificate")
    aapt = "aapt2" + build.EXE
    info = read(aapt, "dump", "badging")
    version = re.search(r"^package: name='com\.local\.colorpip' versionCode='(\d+)'", info, re.MULTILINE)
    if not version or "application-debuggable" in info or "android.permission.REQUEST_INSTALL_PACKAGES" in info:
        raise SystemExit(f"{apk.name} failed release manifest checks")
    minimum = re.search(r"^(?:minSdkVersion|sdkVersion):'(\d+)'", info, re.MULTILINE)
    if not minimum:
        raise SystemExit(f"Missing minimum SDK for {apk.name}")
    build.verify_icons(read(aapt, "dump", "resources"))
    read("zipalign" + build.EXE, "-c", "-p", "4")
    return certificates[0], int(version[1]), int(minimum[1])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("candidate", type=Path)
    parser.add_argument("previous", type=Path, nargs="+")
    args = parser.parse_args()
    tools = build.resolve_build_tools(build.resolve_sdk(build.load_local_properties()))
    cert, code, minimum = inspect(args.candidate, tools)
    for previous in args.previous:
        old_cert, old_code, old_min = inspect(previous, tools)
        if cert != old_cert:
            raise SystemExit(f"Signing certificate differs from {previous.name}")
        if code <= old_code:
            raise SystemExit(f"versionCode must increase beyond {old_code}")
        if minimum > old_min:
            raise SystemExit(f"Minimum SDK increased from {old_min} to {minimum}")
        print(f"{previous.name} -> {args.candidate.name} ({old_code} -> {code}) OK")


if __name__ == "__main__":
    main()
