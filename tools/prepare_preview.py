"""Stage an independent 1.10.4 source tree. The original build inputs stay untouched."""
import argparse
from pathlib import Path
from shutil import copy2

ROOT = Path(__file__).resolve().parents[1]
FILES = ['.gitignore', '.gitattributes', 'build.py', 'LICENSE', 'NOTICE',
         'README.md', 'README.zh-CN.md', 'stable-resource-ids.txt']


def stage(dest, preview):
    if dest == ROOT or ROOT in dest.parents:
        raise ValueError("Use an empty destination outside this checkout")
    dest.mkdir(parents=True, exist_ok=False)
    paths = [ROOT / name for name in FILES]
    for name in ('app', 'docs', 'tests', 'stubs', 'tools'):
        paths.extend((ROOT / name).rglob('*'))
    for path in paths:
        if path.is_symlink() or path.suffix.lower() in {'.keystore', '.jks', '.pem', '.p12', '.key'}:
            raise ValueError(path)
        if path.is_dir() or '__pycache__' in path.parts or path.suffix == '.pyc':
            continue
        target = dest / path.relative_to(ROOT)
        target.parent.mkdir(parents=True, exist_ok=True)
        copy2(path, target)
    if preview:
        constants = dest / 'app/src/main/java/com/local/colorpip/core/PipConstants.java'
        data = constants.read_bytes()
        if b'IOS27_PREVIEW = true;' not in data:
            if data.count(b'IOS27_PREVIEW = false;') != 1:
                raise ValueError('Missing preview flag')
            constants.write_bytes(data.replace(b'IOS27_PREVIEW = false;', b'IOS27_PREVIEW = true;'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('destination', type=Path)
    parser.add_argument('--ios27', action='store_true')
    args = parser.parse_args()
    stage(args.destination.resolve(), args.ios27)
