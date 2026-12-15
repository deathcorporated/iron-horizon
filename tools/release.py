"""Build launcher profiles or a stock server kit without redistributing third-party mod jars."""
import argparse
import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
import subprocess
import tempfile
import tomllib
from zipfile import BadZipFile, ZipFile, ZIP_DEFLATED

ROOT = Path(__file__).resolve().parents[1]
PACK = ROOT / 'sborka'
DIST = ROOT / 'dist'
VERSION = '1.0.0-beta.2'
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

def first_party_chepukha():
    """Only embed the first-party companion pinned by this source tree."""
    base = PACK/'first-party'
    receipt = base/'chepukha.json'
    if (base.is_symlink() or receipt.is_symlink() or not receipt.is_file()
            or receipt.stat().st_size > 2048):
        raise ValueError('Missing or invalid sborka/first-party/chepukha.json')
    pin = json.loads(receipt.read_text(encoding='utf-8'))
    if (not isinstance(pin, dict) or set(pin) != {'filename', 'sha512'}
            or not isinstance(pin['filename'], str)
            or not isinstance(pin['sha512'], str)
            or not re.fullmatch(r'[a-f0-9]{128}', pin['sha512'])):
        raise ValueError('Invalid Chepukha filename/SHA-512 manifest')
    version = re.fullmatch(r'ironhorizon_titi-([0-9]+\.[0-9]+\.[0-9]+(?:[-.][A-Za-z0-9.-]+)?)\.jar',
                           pin['filename'])
    if version is None:
        raise ValueError('Only the first-party ironhorizon_titi JAR can be bundled')
    jar = base/pin['filename']
    if (jar.is_symlink() or not jar.is_file() or jar.stat().st_size > 16 * 1024 * 1024
            or hashed(jar) != pin['sha512']):
        raise ValueError(f'Chepukha JAR missing or SHA-512 mismatch: {jar}')
    if 'local_titi' in lock and lock['local_titi'] != pin:
        raise ValueError('Installed lock pins a different Chepukha JAR')
    try:
        with ZipFile(jar) as z:
            path = 'META-INF/neoforge.mods.toml'
            meta = z.getinfo(path)
            if meta.file_size > 16 * 1024 or z.namelist().count(path) != 1:
                raise ValueError('Invalid Chepukha mod metadata entry')
            info = tomllib.loads(z.read(meta).decode('utf-8'))
    except (BadZipFile, KeyError, UnicodeError) as error:
        raise ValueError('Missing NeoForge metadata in Chepukha JAR') from error
    mods = info.get('mods', [])
    if (info.get('modLoader') != 'javafml' or not isinstance(mods, list)
            or len(mods) != 1 or not isinstance(mods[0], dict)
            or (mods[0].get('modId'), mods[0].get('version')) != ('ironhorizon_titi', version[1])):
        raise ValueError('Chepukha JAR has an unexpected mod ID, version or loader')
    deps = info.get('dependencies', {}).get('ironhorizon_titi', [])
    required = {d.get('modId'): d.get('versionRange') for d in deps
                if d.get('type') == 'required' and d.get('side') == 'BOTH'}
    if required.get('minecraft') != f'[{mc}]' or required.get('neoforge') != f'[{neo}]':
        raise ValueError('Chepukha JAR does not match the pack Minecraft/NeoForge pins')
    return jar, receipt, pin['sha512']


def verify_pack_lock():
    if lock['manifest_sha256']!=hashed(PACK/'pack.toml','sha256'):
        raise ValueError('pack.toml is different from the pinned pack.lock.json source')


def build_server_kit(path=None):
    """Package the pinned server inputs without requiring a prepared client or Java."""
    verify_pack_lock()
    mod,receipt,local_sha=first_party_chepukha()
    path=path if path is not None else DIST/f'{brand}-Server-Kit.zip'
    if path.suffix.lower()!='.zip':
        raise ValueError('Server Kit output should end in .zip')
    sources=list(overrides.values())+[PACK/a for a in (
        'pack.toml','pack.lock.json','README.md','start.sh','build.py','server.properties')]+[mod,receipt]
    members={p.relative_to(ROOT).as_posix():p for p in sources}
    members['Iron-Horizon-roadmap.html']=ROOT/'docs/roadmap.html'
    if len(members)!=len(sources)+1:
        raise ValueError('Duplicate Server Kit source entries')
    for p in members.values():
        relative=p.relative_to(ROOT)
        chain=[ROOT/Path(*relative.parts[:i]) for i in range(1,len(relative.parts)+1)]
        if (not p.is_file() or any(q.is_symlink() for q in chain)
                or any(part.startswith('.') for part in relative.parts)):
            raise ValueError(f'Unsafe Server Kit source: {relative}')
    mod_rel=mod.relative_to(ROOT).as_posix()
    receipt_rel=receipt.relative_to(ROOT).as_posix()
    path.parent.mkdir(parents=True,exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.server-kit-',dir=path.parent) as tmp:
        staged=Path(tmp)/path.name
        with ZipFile(staged,'w',ZIP_DEFLATED) as z:
            for rel,p in members.items():
                z.write(p,rel)
        with ZipFile(staged) as z:
            names=z.namelist()
            if z.testzip() or len(names)!=len(members) or set(names)!=set(members):
                raise ValueError('Server Kit has corrupt, duplicate or unexpected entries')
            if {n for n in names if n.lower().endswith('.jar')}!={mod_rel}:
                raise ValueError('Server Kit must contain only the pinned first-party JAR')
            if hashlib.sha512(z.read(mod_rel)).hexdigest()!=local_sha:
                raise ValueError('Server Kit Chepukha SHA-512 mismatch')
            if json.loads(z.read(receipt_rel))!=dict(filename=mod.name,sha512=local_sha):
                raise ValueError('Server Kit Chepukha manifest mismatch')
            for rel,p in members.items():
                if z.read(rel)!=p.read_bytes():
                    raise ValueError(f'Server Kit source changed while packaging: {rel}')
        staged.replace(path)
    return path


def client_file_entries(reference=None, reference_sha256=None):
    if (reference is None)!=(reference_sha256 is None):
        raise ValueError('Use --from-mrpack and --mrpack-sha256 together')
    locked={}
    for e in client:
        rel=(Path(e['dest'])/e['filename']).as_posix()
        if (rel in locked or e['dest'] not in {'mods','resourcepacks','shaderpacks'}
                or Path(e['filename']).name!=e['filename'] or '\\' in e['filename']
                or e['filename'] in {'','.','..'} or not re.fullmatch(r'[a-f0-9]{128}',e['sha512'])
                or not e['url'].startswith('https://') or re.search(r'\s',e['url'])):
            raise ValueError(f'Invalid or duplicate client lock entry: {rel}')
        locked[rel]=e
    if len(locked)!=127:
        raise ValueError('Expected exactly 127 remote client files')
    published={}
    if reference is not None:
        cap=32*1024*1024
        if reference.is_symlink() or not reference.is_file() or not re.fullmatch(r'[a-f0-9]{64}',reference_sha256):
            raise ValueError('Use a regular reference MRPack and its published lowercase SHA-256')
        with reference.open('rb') as f:
            payload=f.read(cap+1)
        if len(payload)>cap or hashlib.sha256(payload).hexdigest()!=reference_sha256:
            raise ValueError('Reference MRPack is too large or its published SHA-256 does not match')
        with ZipFile(BytesIO(payload)) as z:
            name='modrinth.index.json'
            meta=z.getinfo(name)
            if meta.file_size>1024*1024 or z.namelist().count(name)!=1:
                raise ValueError('Reference MRPack has an oversized or duplicate index')
            idx=json.loads(z.read(meta))
        if (idx.get('formatVersion')!=1 or idx.get('game')!='minecraft'
                or idx.get('dependencies')!=dict(minecraft=mc,neoforge=neo)
                or not isinstance(idx.get('files'),list) or len(idx['files'])!=len(locked)):
            raise ValueError('Reference MRPack game, loader or client-file count does not match')
        for f in idx['files']:
            rel=f['path']
            if not isinstance(rel,str) or rel in published or rel not in locked:
                raise ValueError(f'Reference MRPack has an unknown or duplicate locked path: {rel!r}')
            e=locked[rel]
            sha1,size=f['hashes']['sha1'],f['fileSize']
            if (f['downloads']!=[e['url']] or f['hashes']['sha512']!=e['sha512']
                    or not isinstance(sha1,str) or not re.fullmatch(r'[a-f0-9]{40}',sha1)
                    or type(size) is not int or size<=0):
                raise ValueError(f'Reference MRPack URL, hash or length is invalid: {rel}')
            published[rel]=(sha1,size)
        if set(published)!=set(locked):
            raise ValueError('Reference MRPack client paths do not match the lock')
    rows=[]
    for rel,e in locked.items():
        if reference is None:
            src=PACK/'client'/rel
            if hashed(src)!=e['sha512']:
                raise ValueError(f'Installed client file does not match SHA-512 lock: {rel}')
            sha1,size=hashed(src,'sha1'),src.stat().st_size
        else:
            sha1,size=published[rel]
        rows.append(dict(path=rel,hashes=dict(sha1=sha1,sha512=e['sha512']),
                         env=dict(client='required',server='unsupported'),downloads=[e['url']],fileSize=size))
    return rows


def build(reference=None, reference_sha256=None, output_dir=DIST):
    verify_pack_lock()
    mod, receipt, local_sha = first_party_chepukha()
    local_rel = 'mods/'+mod.name
    if local_rel in overrides:
        raise ValueError(f'Chepukha path collides with existing override: {local_rel}')
    client_overrides = {**overrides, local_rel: mod}
    mr=client_file_entries(reference,reference_sha256)
    output_dir.mkdir(parents=True,exist_ok=True)
    setup=output_dir/f'{brand}-Setup.jar'
    cf, lines = [], []
    for f in mr:
        url=f['downloads'][0]
        lines.append((f['path'],f['hashes']['sha512'],url))
        m=re.search(r'/curse/maven/[^/]+-(\d+)/(\d+)/',url)
        if m:
            cf.append(dict(projectID=int(m[1]),fileID=int(m[2]),required=True))
    assert len(mr)==127 and len(cf)==12
    lines.extend((rel,hashed(p),'') for rel,p in overrides.items())
    lines.append((local_rel,local_sha,''))
    if len({l[0] for l in lines})!=len(lines):
        raise ValueError('Duplicate Setup profile destination')
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(['javac','-encoding','UTF-8','--release','17','-d',tmp,str(ROOT/'tools/Setup.java')],check=True)
        with ZipFile(setup,'w',ZIP_DEFLATED) as z:
            z.writestr('META-INF/MANIFEST.MF','Manifest-Version: 1.0\r\nMain-Class: Setup\r\n\r\n')
            for cls in sorted(Path(tmp).glob('Setup*.class')):z.write(cls,cls.name)
            z.writestr('files.tsv',''.join('\t'.join(row)+'\n' for row in lines).encode())
            for rel,p in client_overrides.items():z.write(p,'profile/'+rel)
    index=dict(formatVersion=1,game='minecraft',versionId=VERSION,name=name,
               summary='Heavy industry, airships and space • Russian quests', files=mr,
               dependencies=dict(minecraft=mc,neoforge=neo))
    manifest=dict(minecraft=dict(version=mc,modLoaders=[dict(id='neoforge-'+neo,primary=True)]),
                  manifestType='minecraftModpack',manifestVersion=1,name=name,version=VERSION,
                  author='deathcorporated',files=cf,overrides='overrides')
    mrpack=output_dir/f'{brand}.mrpack'
    curse=output_dir/f'{brand}-CurseForge.zip'
    for path,filename,meta in [(mrpack,'modrinth.index.json',index),(curse,'manifest.json',manifest)]:
        with ZipFile(path,'w',ZIP_DEFLATED) as z:
            z.writestr(filename,encode(meta))
            for rel,p in client_overrides.items():z.write(p,'overrides/'+rel)
            if path==curse:
                z.write(setup,'overrides/'+setup.name)
                z.writestr('overrides/START-HERE.txt','Перед первым запуском откройте Iron-Horizon-Setup.jar с Java 21 и выберите эту папку. Закройте игру на время установки.\n')
    kit=build_server_kit(output_dir/f'{brand}-Server-Kit.zip')
    paths=[setup,mrpack,curse,kit]
    allowed_jars={
        setup:{'profile/'+local_rel:local_sha},
        mrpack:{'overrides/'+local_rel:local_sha},
        curse:{'overrides/'+local_rel:local_sha, 'overrides/'+setup.name:hashed(setup)},
        kit:{mod.relative_to(ROOT).as_posix():local_sha},
    }
    for path in paths:
        with ZipFile(path) as z:
            names=z.namelist()
            if z.testzip() or len(names)!=len(set(names)):
                raise ValueError(f'{path.name}: corrupt or duplicate archive entries')
            if {n for n in names if n.lower().endswith('.jar')}!=set(allowed_jars[path]):
                raise ValueError(f'{path.name}: JAR entries do not match the first-party allowlist')
            for n,sha in allowed_jars[path].items():
                if hashlib.sha512(z.read(n)).hexdigest()!=sha:
                    raise ValueError(f'{path.name}: embedded JAR SHA-512 mismatch: {n}')
            if path==kit and json.loads(z.read(receipt.relative_to(ROOT).as_posix()))!=dict(filename=mod.name,sha512=local_sha):
                raise ValueError(f'{path.name}: bundled Chepukha manifest changed')
        print(path.name,path.stat().st_size)
    (output_dir/'SHA256SUMS').write_text(''.join(f'{hashed(p,"sha256")}  {p.name}\n' for p in paths))

if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--server-only',action='store_true',help='Build only the server kit; no client files or Java required')
    parser.add_argument('--output',type=Path,help='Server Kit ZIP path (with --server-only)')
    parser.add_argument('--output-dir',type=Path,default=DIST,help='Archive directory (default: dist)')
    parser.add_argument('--from-mrpack',type=Path,help='Previous official MRPack with the identical remote client lock')
    parser.add_argument('--mrpack-sha256',help='Published SHA-256 of --from-mrpack')
    args=parser.parse_args()
    if (args.from_mrpack is None)!=(args.mrpack_sha256 is None):
        parser.error('--from-mrpack and --mrpack-sha256 must be used together')
    if args.server_only:
        if args.from_mrpack is not None:
            parser.error('--server-only does not read client metadata')
        kit=build_server_kit(args.output or args.output_dir/f'{brand}-Server-Kit.zip')
        print(kit,kit.stat().st_size)
    elif args.output is not None:
        parser.error('--output requires --server-only')
    else:
        build(args.from_mrpack,args.mrpack_sha256,args.output_dir)
