"""Simulate imports in a clean folder and validate every installed byte against the reference profile."""
from release import *
import shutil, sys

def compare(base):
    for e in client:
        assert hashed(base/e['dest']/e['filename'])==e['sha512']
    for rel,src in overrides.items():
        assert hashed(base/rel)==hashed(src),rel

with tempfile.TemporaryDirectory() as tmp:
    profile=Path(tmp)/'Modrinth'
    with ZipFile(DIST/'Iron-Horizon.mrpack') as z:
        idx=json.loads(z.read('modrinth.index.json'))
        assert idx['dependencies']==dict(minecraft=mc,neoforge=neo)
        for f in idx['files']:
            src=PACK/'client'/f['path']
            assert f['hashes']['sha1']==hashed(src,'sha1') and f['fileSize']==src.stat().st_size
            dest=profile/f['path']
            dest.parent.mkdir(parents=True,exist_ok=True)
            shutil.copyfile(src,dest)
        for rel in overrides:
            assert z.read('overrides/'+rel)==overrides[rel].read_bytes()
            (profile/rel).parent.mkdir(exist_ok=True,parents=True)
            (profile/rel).write_bytes(z.read('overrides/'+rel))
    compare(profile)
    print('Modrinth OK',flush=True)
    with ZipFile(DIST/'Iron-Horizon-CurseForge.zip') as z:
        meta=json.loads(z.read('manifest.json'))
        assert meta['minecraft']['modLoaders'][0]['id']=='neoforge-'+neo
        pairs={(m['cf'][1],m['cf'][2]) for m in conf['mods'] if 'cf' in m}
        assert {(f['projectID'],f['fileID']) for f in meta['files']} <= pairs
        z.extractall(tmp)
    root=Path(tmp)/'overrides'
    for e in client:
        f=profile/e['dest']/e['filename']
        out=root/e['dest']/e['filename']
        out.parent.mkdir(exist_ok=True)
        if e['name']=='Entangled' and '--online' in sys.argv:continue
        if e['name']=='FTB Chunks':out=out.with_name('renamed-ftb.jar')
        shutil.copyfile(f,out)
    (root/'kubejs/config/client.json').unlink()
    cmd=['java','-Djava.awt.headless=true','-jar',str(root/setup.name),'--install',str(root)]
    subprocess.run(cmd,check=True)
    (root/'mods/renamed-ftb.jar').rename(root/'mods'/next(e['filename'] for e in client if e['name']=='FTB Chunks'))
    compare(root)
    subprocess.run(cmd,check=True)
    opt=root/'options.txt'
    opt.write_bytes(b'local settings')
    subprocess.run(cmd,check=True)
    assert opt.read_bytes()==b'local settings'
    wrong=root/'mods/unknown.jar'
    wrong.write_bytes(b'unknown')
    assert subprocess.run(cmd,stderr=subprocess.PIPE).returncode!=0 and wrong.read_bytes()==b'unknown'
    print('CurseForge and installer OK')
