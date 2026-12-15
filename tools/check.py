"""Check a full release or the standalone installer without changing any profiles."""
from release import *
import argparse, shutil


def archive(path):
    z=ZipFile(path)
    check(z.testzip() is None, f'{path.name}: corrupt zip member')
    names=z.namelist()
    check(len(names)==len(set(names)), f'{path.name}: duplicate archive paths')
    return z

def check_sums(artifacts):
    sums={}
    for line in (artifacts[0].parent/'SHA256SUMS').read_text().splitlines():
        digest, sep, filename = line.partition('  ')
        check(sep and re.fullmatch(r'[0-9a-f]{64}', digest), 'Malformed SHA256SUMS line')
        check(filename not in sums, f'Duplicate SHA256SUMS entry: {filename}')
        sums[filename] = digest
    check(set(sums)=={p.name for p in artifacts}, 'SHA256SUMS file list mismatch')
    for p in artifacts: check(hashed(p,'sha256')==sums[p.name],f'{p.name}: SHA-256 mismatch')


def check_setup(path, entries):
    with archive(path) as z:
        check('Setup.class' in z.namelist() and 'META-INF/MANIFEST.MF' in z.namelist()
              and b'Main-Class: Setup' in z.read('META-INF/MANIFEST.MF').splitlines(),
              'Missing Setup JAR entry point')
        check('files.tsv' in z.namelist(),'Setup JAR missing files.tsv')
        rows=[line.decode().split('\t') for line in z.read('files.tsv').splitlines()]
        expected_rows={rel:(sha,url) for rel,sha,url in entries}
        for rel,p in overrides.items(): expected_rows[rel]=(hashed(p),'')
        check(len(rows)==len(expected_rows),'files.tsv row count mismatch')
        check(all(len(row)==3 for row in rows),'files.tsv column count mismatch')
        actual_rows={r[0]:(r[1],r[2]) for r in rows}
        check(actual_rows==expected_rows,'files.tsv path/hash/URL mismatch: '+str([(k,actual_rows.get(k),v) for k,v in expected_rows.items() if actual_rows.get(k)!=v][:2]))
        profile={n[len('profile/'):]:z.read(n) for n in z.namelist() if n.startswith('profile/')}
        check(profile=={k:p.read_bytes() for k,p in overrides.items()},'Setup embedded profile content mismatch')


def run_static(setup_only=False):
    entries = installer_entries()
    if setup_only:
        standalone = DIST/'standalone'/setup.name
        check_sums([standalone])
        check_setup(standalone, entries)
        print('Standalone installer checks OK', flush=True)
        return
    artifacts=[setup,DIST/'Iron-Horizon.mrpack',
               DIST/'Iron-Horizon-CurseForge.zip',DIST/'Iron-Horizon-Server-Kit.zip']
    check_sums(artifacts)
    check_setup(setup, entries)
    expected={}
    for rel,sha,url in entries:
        p=PACK/'client'/rel
        expected[rel]=(sha,url,p)
        check(hashed(p)==sha,f"lock hash mismatch: {rel}")
    with archive(artifacts[1]) as z:
        idx=json.loads(z.read('modrinth.index.json'))
        check(idx['formatVersion']==1 and idx['game']=='minecraft' and idx['versionId']==VERSION
              and idx['name']==name, 'Modrinth pack metadata mismatch')
        check(idx['dependencies']==dict(minecraft=mc,neoforge=neo),'Modrinth dependencies mismatch')
        check(len(idx['files'])==127,'Modrinth file count is not 127')
        idxfiles={f['path']:f for f in idx['files']}
        check(set(idxfiles)==set(expected),'Modrinth path set mismatch')
        for rel,(sha,url,src) in expected.items():
            f=idxfiles[rel]
            check(f['env']==dict(client='required',server='unsupported'), f'{rel}: Modrinth environment mismatch')
            check(f['downloads']==[url],f'{rel}: Modrinth URL mismatch')
            check(f['hashes']=={'sha1':hashed(src,'sha1'),'sha512':sha},f'{rel}: Modrinth hashes mismatch')
            check(f['fileSize']==src.stat().st_size,f'{rel}: Modrinth size mismatch')
        embedded={n[len('overrides/'):]:z.read(n) for n in z.namelist() if n.startswith('overrides/')}
        check(embedded=={k:p.read_bytes() for k,p in overrides.items()},'Modrinth override contents mismatch')
    with archive(artifacts[2]) as z:
        meta=json.loads(z.read('manifest.json'))
        check(meta['manifestType']=='minecraftModpack' and meta['manifestVersion']==1
              and meta['name']==name and meta['version']==VERSION and meta['overrides']=='overrides',
              'CurseForge pack metadata mismatch')
        check('overrides/START-HERE.txt' in z.namelist() and setup.name.encode() in z.read('overrides/START-HERE.txt'),
              'CurseForge installation instructions missing')
        check(meta['minecraft']['version']==mc and meta['minecraft']['modLoaders']==[dict(id='neoforge-'+neo,primary=True)],'CurseForge loader mismatch')
        wanted={(int(m[1]),int(m[2])) for e in client if (m:=re.search(r'/curse/maven/[^/]+-(\d+)/(\d+)/',e['url']))}
        found={(f['projectID'],f['fileID']) for f in meta['files']}
        check(len(wanted)==len(meta["files"])==12 and found==wanted and all(f["required"] is True for f in meta["files"]),'CurseForge project/file pairs mismatch')
        embedded={n[len('overrides/'):]:z.read(n) for n in z.namelist() if n.startswith('overrides/') and n not in {'overrides/Iron-Horizon-Setup.jar','overrides/START-HERE.txt'}}
        check(embedded=={k:p.read_bytes() for k,p in overrides.items()},'CurseForge override contents mismatch')
        check(z.read('overrides/Iron-Horizon-Setup.jar')==artifacts[0].read_bytes(),'CurseForge embedded Setup JAR mismatch')
    with archive(artifacts[3]) as z:
        sources=list(overrides.values())+[PACK/a for a in (
            'pack.toml','pack.lock.json','README.md','start.sh','build.py','server.properties')]
        kit={p.relative_to(ROOT).as_posix():p for p in sources}
        kit['Iron-Horizon-roadmap.html']=ROOT/'docs/roadmap.html'
        check(set(z.namelist())==set(kit),'Server Kit file list mismatch')
        for rel,p in kit.items():
            check(z.read(rel)==p.read_bytes(),f'Server Kit content mismatch: {rel}')
    print('Static artifact checks OK',flush=True)


def exercise_installer(tmp, online):
    with ZipFile(DIST/'Iron-Horizon-CurseForge.zip') as z:
        z.extractall(tmp)
    root=tmp/'instances/Test/.minecraft'
    root.parent.mkdir(parents=True)
    (tmp/'overrides').rename(root)
    test_jar=tmp/'local-test.jar'
    initial=0
    with ZipFile(root/setup.name) as src, ZipFile(test_jar,'w',ZIP_DEFLATED) as out:
        rows=[]
        for line in src.read('files.tsv').decode().splitlines():
            rel,sha,url=line.split('\t')
            if url:
                local=PACK/'client'/rel
                if '/curse/maven/' in url:
                    dest=root/rel
                    dest.parent.mkdir(parents=True,exist_ok=True)
                    shutil.copyfile(local,dest)
                    initial+=1
                if not (online and any(e['name']=='Entangled' and e['filename']==local.name for e in client)):
                    url=local.as_uri()
            rows.append('\t'.join((rel,sha,url)))
        for name in src.namelist():
            out.writestr(name, ('\n'.join(rows)+'\n').encode() if name=='files.tsv' else src.read(name))
    check(initial==12,'Expected 12 CurseForge downloads')
    alias=next(root/e['dest']/e['filename'] for e in client if e['name']=='FTB Chunks')
    renamed=alias.with_name('renamed-ftb.jar')
    if alias.exists():
        alias.rename(renamed)
    (root/'kubejs/config/client.json').unlink()
    def install(folder=root,fail=False):
        result=subprocess.run(['java','-Xmx128m','-Djava.awt.headless=true','-jar',str(test_jar),
                               '--install',str(folder)],capture_output=True,timeout=480)
        check((result.returncode!=0)==fail, result.stderr.decode(errors='replace') or 'Installer result unexpected')
    install()
    if not renamed.exists():
        alias.rename(renamed)
    install()
    check(renamed.is_file() and not alias.exists(), 'Renamed mod was duplicated by the installer')
    renamed.rename(alias)
    for e in client:
        check(hashed(root/e['dest']/e['filename'])==e['sha512'],e['filename'])
    for rel,src in overrides.items():
        check(hashed(root/rel)==hashed(src),rel)
    opt=root/'options.txt'
    opt.write_bytes(b'local settings')
    install()
    check(opt.read_bytes()==b'local settings','options.txt overwritten')
    for rel in ('config/powah.json5','mods/unknown.jar'):
        bad=root/rel
        original=bad.read_bytes() if bad.exists() else None
        bad.write_bytes(b'broken')
        install(fail=True)
        check(bad.read_bytes()==b'broken',rel+' overwritten')
        if original is None:
            bad.unlink()
        else:
            bad.write_bytes(original)
    link=root/'mods/link.jar'
    link.symlink_to(alias)
    install(fail=True)
    link.unlink()
    shared=tmp/'.minecraft'
    shared.mkdir()
    (tmp/'alias').symlink_to(shared,target_is_directory=True)
    install(tmp/'alias',fail=True)
    check(not list(shared.iterdir()),'Shared profile modified')
    print('CurseForge 12 + 115 and installer checks OK')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    mode=parser.add_mutually_exclusive_group()
    mode.add_argument('--setup-only',action='store_true',help='Check the standalone installer against the lock and overrides without Java or cached mods')
    mode.add_argument('--static',action='store_true',help='Only inspect files, without Java')
    mode.add_argument('--online',action='store_true',help='Download Entangled instead of using the cache')
    args=parser.parse_args()
    run_static(setup_only=args.setup_only)
    if not (args.static or args.setup_only):
        with tempfile.TemporaryDirectory() as tmp:
            exercise_installer(Path(tmp),args.online)
