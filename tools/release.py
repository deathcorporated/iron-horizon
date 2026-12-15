"""Build launcher profiles without redistributing third-party mod jars. Full release requires an installed client."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile
import tomllib
from zipfile import ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
PACK = ROOT / 'sborka'
DIST = ROOT / 'dist'
VERSION = '1.0.0-beta.1'
conf = tomllib.loads((PACK/'pack.toml').read_text())
lock = json.loads((PACK/'pack.lock.json').read_text())
mc, neo = conf['minecraft'], conf['neoforge']
name = 'Iron Horizon'
brand = 'Iron-Horizon'
setup = DIST / f'{brand}-Setup.jar'
client = [e for e in lock['files'] if 'client' in e['sides']]


def check(condition, message):
    # Packaging must enforce integrity even when PYTHONOPTIMIZE is set.
    if not condition:
        raise ValueError(message)


overrides = {}
for src, dst in [('common',''),('client-overrides',''),('kubejs','kubejs')]:
    base = PACK/src
    check(base.is_dir(), f'Missing overrides directory: {src}')
    for p in sorted(base.rglob('*')):
        if p.is_file():
            rel = (Path(dst)/p.relative_to(base)).as_posix()
            check(rel not in overrides, f'Duplicate override: {rel}')
            check(p.suffix in {'.png','.snbt','.json','.json5','.txt','.js','.toml'},
                  f'Unexpected override: {rel}')
            overrides[rel] = p

def hashed(p, alg='sha512'):
    with p.open('rb') as f:
        return hashlib.file_digest(f,alg).hexdigest()

def encode(data):
    return json.dumps(data,ensure_ascii=False,indent=2).encode('utf-8')

def check_lock():
    check(lock['manifest_sha256']==hashed(PACK/'pack.toml','sha256'),
          'pack.toml does not match pack.lock.json')


def installer_entries():
    check_lock()
    check(len(client)==127, f'Unexpected client file count: {len(client)}')
    entries = []
    for e in client:
        filename = e['filename']
        check(e['dest'] in {'mods','resourcepacks'} and filename not in {'','.','..'}
              and not re.search(r'[/\\:\t\r\n]', filename), f'Bad client path: {filename}')
        rel = f"{e['dest']}/{filename}"
        check(re.fullmatch(r'[0-9a-f]{128}', e['sha512']), f'Bad SHA-512: {rel}')
        check(e['url'].startswith('https://') and not re.search(r'\s', e['url']), f'Bad URL: {rel}')
        entries.append((rel,e['sha512'],e['url']))
    paths = [rel for rel,_,_ in entries] + list(overrides)
    check(len({path.casefold() for path in paths})==len(paths), 'Duplicate client path (case-insensitive)')
    return entries


def build_setup(output, entries):
    lines = entries + [(rel,hashed(p),'') for rel,p in overrides.items()]
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(['javac','-encoding','UTF-8','--release','17','-d',tmp,str(ROOT/'tools/Setup.java')],check=True)
        with ZipFile(output,'w',ZIP_DEFLATED) as z:
            z.writestr('META-INF/MANIFEST.MF','Manifest-Version: 1.0\r\nMain-Class: Setup\r\n\r\n')
            for cls in sorted(Path(tmp).glob('Setup*.class')):z.write(cls,cls.name)
            z.writestr('files.tsv',''.join('\t'.join(row)+'\n' for row in lines).encode())
            for rel,p in overrides.items():z.write(p,'profile/'+rel)


def build(setup_only=False):
    entries = installer_entries()
    if setup_only:
        # Keep the standalone installer separate from an existing, verified release.
        output = DIST/'standalone'/setup.name
        output.parent.mkdir(parents=True,exist_ok=True)
        build_setup(output, entries)
        finish([output])
        return

    DIST.mkdir(exist_ok=True)
    mr, cf = [], []
    for rel,sha,url in entries:
        src=PACK/'client'/rel
        check(hashed(src)==sha, f'Lock hash mismatch: {rel}')
        mr.append(dict(path=rel,hashes=dict(sha1=hashed(src,'sha1'),sha512=sha),
                       env=dict(client='required',server='unsupported'),downloads=[url],fileSize=src.stat().st_size))
        m=re.search(r'/curse/maven/[^/]+-(\d+)/(\d+)/',url)
        if m:
            cf.append(dict(projectID=int(m[1]),fileID=int(m[2]),required=True))
    check(len(cf)==12, f'Unexpected CurseForge file count: {len(cf)}')
    build_setup(setup, entries)
    index=dict(formatVersion=1,game='minecraft',versionId=VERSION,name=name,
               summary='Heavy industry, airships and space • Russian quests', files=mr,
               dependencies=dict(minecraft=mc,neoforge=neo))
    manifest=dict(minecraft=dict(version=mc,modLoaders=[dict(id='neoforge-'+neo,primary=True)]),
                  manifestType='minecraftModpack',manifestVersion=1,name=name,version=VERSION,
                  author='deathcorporated',files=cf,overrides='overrides')
    mrpack=DIST/f'{brand}.mrpack'
    curse=DIST/f'{brand}-CurseForge.zip'
    for path,filename,meta in [(mrpack,'modrinth.index.json',index),(curse,'manifest.json',manifest)]:
        with ZipFile(path,'w',ZIP_DEFLATED) as z:
            z.writestr(filename,encode(meta))
            for rel,p in overrides.items():z.write(p,'overrides/'+rel)
            if path==curse:
                z.write(setup,'overrides/'+setup.name)
                z.writestr('overrides/START-HERE.txt','Перед первым запуском откройте Iron-Horizon-Setup.jar с Java 21 и выберите эту папку. Закройте игру на время установки.\n')
    kit=DIST/f'{brand}-Server-Kit.zip'
    with ZipFile(kit,'w',ZIP_DEFLATED) as z:
        for p in list(overrides.values())+[PACK/a for a in ('pack.toml','pack.lock.json','README.md','start.sh','build.py','server.properties')]:
            z.write(p,p.relative_to(ROOT).as_posix())
        z.write(ROOT/'docs/roadmap.html','Iron-Horizon-roadmap.html')
    finish([setup,mrpack,curse,kit])


def finish(paths):
    for path in paths:
        with ZipFile(path) as z:
            check(z.testzip() is None, f'{path.name}: corrupt zip member')
            check(len(z.namelist())==len(set(z.namelist())), f'{path.name}: duplicate archive paths')
            allowed = {'overrides/'+setup.name} if path.name == f'{brand}-CurseForge.zip' else set()
            check(not any(n.lower().endswith('.jar') and n not in allowed for n in z.namelist()),
                  f'{path.name}: unexpected JAR')
        print(path.relative_to(ROOT),path.stat().st_size)
    (paths[0].parent/'SHA256SUMS').write_text(''.join(f'{hashed(p,"sha256")}  {p.name}\n' for p in paths))

if __name__=='__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--setup-only', action='store_true',
                        help='Build only dist/standalone installer from locked hashes, without cached mods')
    build(setup_only=parser.parse_args().setup_only)
