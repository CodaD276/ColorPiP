"""Isolated system hosts. Run after building the production JAR."""
from pathlib import Path
import os, subprocess, sys

out = Path(sys.argv[1]) if len(sys.argv)>1 else Path('build/qa/regression')
apis = sys.argv[2:] or ['36', '37']
for api in apis:
    for folder in sorted(Path('tests/regression').iterdir()):
        if not folder.is_dir() or (int(api) < 36 and folder.name == 'glass'):
            continue
        env = dict(os.environ, COLORPIP_REGRESSION=folder.name)
        if ('CP_CACHE_'+api) in env:
            env['COLORPIP_ROBO_SDK']=env['CP_CACHE_'+api]
        subprocess.run([sys.executable,'-X','utf8','tests/robo.py',api,str(out/folder.name)],env=env,check=True)
