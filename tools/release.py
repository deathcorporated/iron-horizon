"""Build launcher profiles without redistributing third-party mod jars. Run after install."""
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
overrides = {}
for src, dst in [('common',''),('client-overrides',''),('kubejs','kubejs')]:
    base = PACK/src
    for p in sorted(base.rglob('*')):
        if p.is_file():
            rel = (Path(dst)/p.relative_to(base)).as_posix()
            assert rel not in overrides and p.suffix in {'.png','.snbt','.json','.json5','.txt','.js','.toml'}
            overrides[rel] = p

def hashed(p, alg='sha512'):
    with p.open('rb') as f:
        return hashlib.file_digest(f,alg).hexdigest()

def encode(data):
    return json.dumps(data,ensure_ascii=False,indent=2).encode('utf-8')

def build():
    assert lock['manifest_sha256']==hashed(PACK/'pack.toml','sha256')
    DIST.mkdir(exist_ok=True)
    mr, cf, lines = [], [], []
    for e in client:
        src=PACK/'client'/e['dest']/e['filename']
        rel=src.relative_to(PACK/'client').as_posix()
        assert hashed(src)==e['sha512'], rel
        assert e['url'].startswith('https://') and not re.search(r'\s', e['url'])
        mr.append(dict(path=rel,hashes=dict(sha1=hashed(src,'sha1'),sha512=e['sha512']),
                       env=dict(client='required',server='unsupported'),downloads=[e['url']],fileSize=src.stat().st_size))
        lines.append((rel,e['sha512'],e['url']))
        m=re.search(r'/curse/maven/[^/]+-(\d+)/(\d+)/',e['url'])
        if m:
            cf.append(dict(projectID=int(m[1]),fileID=int(m[2]),required=True))
    assert len(mr)==127 and len(cf)==12
    lines.extend((rel,hashed(p),'') for rel,p in overrides.items())
    assert len({l[0] for l in lines})==len(lines)
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(['javac','-encoding','UTF-8','--release','17','-d',tmp,str(ROOT/'tools/Setup.java')],check=True)
        with ZipFile(setup,'w',ZIP_DEFLATED) as z:
            z.writestr('META-INF/MANIFEST.MF','Manifest-Version: 1.0\r\nMain-Class: Setup\r\n\r\n')
            for cls in sorted(Path(tmp).glob('Setup*.class')):z.write(cls,cls.name)
            z.writestr('files.tsv',''.join('\t'.join(row)+'\n' for row in lines).encode())
            for rel,p in overrides.items():z.write(p,'profile/'+rel)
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
    paths=[setup,mrpack,curse,kit]
    for path in paths:
        with ZipFile(path) as z:
            assert not z.testzip() and len(z.namelist())==len(set(z.namelist()))
            assert not any(n.endswith('.jar') and n!='overrides/'+setup.name for n in z.namelist())
        print(path.name,path.stat().st_size)
    (DIST/'SHA256SUMS').write_text(''.join(f'{hashed(p,"sha256")}  {p.name}\n' for p in paths))

if __name__=='__main__':build()
