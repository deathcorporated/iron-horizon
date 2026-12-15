"""Check release artifacts. --static skips all JVM-based installation tests."""
from release import *
import argparse, shutil


def check(condition, message):
    if not condition:
        raise AssertionError(message)

def archive(path):
    z=ZipFile(path)
    check(z.testzip() is None, f'{path.name}: corrupt zip member')
    names=z.namelist()
    check(len(names)==len(set(names)), f'{path.name}: duplicate archive paths')
    return z

def jar_allowlist(z, *names):
    found={n for n in z.namelist() if n.lower().endswith('.jar')}
    check(found==set(names),f'Unexpected JAR entries: {found ^ set(names)}')


def run_static(reference=None, reference_sha256=None, output_dir=DIST):
    verify_pack_lock()
    mod,receipt,local_sha=first_party_chepukha()
    local_rel='mods/'+mod.name
    client_overrides={**overrides,local_rel:mod}
    artifacts=[output_dir/'Iron-Horizon-Setup.jar',output_dir/'Iron-Horizon.mrpack',
               output_dir/'Iron-Horizon-CurseForge.zip',output_dir/'Iron-Horizon-Server-Kit.zip']
    sums={line.split('  ',1)[1]:line.split('  ',1)[0] for line in (output_dir/'SHA256SUMS').read_text().splitlines()}
    check(set(sums)=={p.name for p in artifacts}, 'SHA256SUMS file list mismatch')
    for p in artifacts: check(hashed(p,'sha256')==sums[p.name],f'{p.name}: SHA-256 mismatch')
    expected={f['path']:f for f in client_file_entries(reference,reference_sha256)}
    check(local_rel not in expected and local_rel not in overrides,'Chepukha path collides with remote or override input')
    with archive(artifacts[0]) as z:
        jar_allowlist(z,'profile/'+local_rel)
        check('files.tsv' in z.namelist(),'Setup JAR missing files.tsv')
        rows=[line.decode().split('\t') for line in z.read('files.tsv').splitlines()]
        expected_rows={rel:(f['hashes']['sha512'],f['downloads'][0]) for rel,f in expected.items()}
        for rel,p in overrides.items(): expected_rows[rel]=(hashed(p),'')
        expected_rows[local_rel]=(local_sha,'')
        check(len(rows)==len(expected_rows),'files.tsv row count mismatch')
        actual_rows={r[0]:(r[1],r[2]) for r in rows}
        check(actual_rows==expected_rows,'files.tsv path/hash/URL mismatch: '+str([(k,actual_rows.get(k),v) for k,v in expected_rows.items() if actual_rows.get(k)!=v][:2]))
        profile={n[len('profile/'):]:z.read(n) for n in z.namelist() if n.startswith('profile/')}
        check(profile=={k:p.read_bytes() for k,p in client_overrides.items()},'Setup embedded profile content mismatch')
        check(hashlib.sha512(profile[local_rel]).hexdigest()==local_sha,'Setup Chepukha SHA-512 mismatch')
    with archive(artifacts[1]) as z:
        jar_allowlist(z,'overrides/'+local_rel)
        idx=json.loads(z.read('modrinth.index.json'))
        check(idx['dependencies']==dict(minecraft=mc,neoforge=neo),'Modrinth dependencies mismatch')
        check(idx['versionId']==VERSION and idx['formatVersion']==1 and idx['game']=='minecraft','Modrinth version or format mismatch')
        check(len(idx['files'])==127,'Modrinth file count is not 127')
        idxfiles={f['path']:f for f in idx['files']}
        check(set(idxfiles)==set(expected),'Modrinth path set mismatch')
        for rel,f in expected.items():
            check(idxfiles[rel]==f,f'{rel}: Modrinth URL, digest, environment or length mismatch')
        embedded={n[len('overrides/'):]:z.read(n) for n in z.namelist() if n.startswith('overrides/')}
        check(embedded=={k:p.read_bytes() for k,p in client_overrides.items()},'Modrinth override contents mismatch')
        check(hashlib.sha512(embedded[local_rel]).hexdigest()==local_sha,'Modrinth Chepukha SHA-512 mismatch')
    with archive(artifacts[2]) as z:
        jar_allowlist(z,'overrides/'+local_rel,'overrides/'+setup.name)
        meta=json.loads(z.read('manifest.json'))
        check(meta['minecraft']['version']==mc and meta['minecraft']['modLoaders']==[dict(id='neoforge-'+neo,primary=True)],'CurseForge loader mismatch')
        check(meta['version']==VERSION and meta['manifestVersion']==1,'CurseForge version or format mismatch')
        wanted={(int(m[1]),int(m[2])) for e in client if (m:=re.search(r'/curse/maven/[^/]+-(\d+)/(\d+)/',e['url']))}
        found={(f['projectID'],f['fileID']) for f in meta['files']}
        check(len(wanted)==len(meta["files"])==12 and found==wanted and all(f["required"] is True for f in meta["files"]),'CurseForge project/file pairs mismatch')
        embedded={n[len('overrides/'):]:z.read(n) for n in z.namelist() if n.startswith('overrides/') and n not in {'overrides/Iron-Horizon-Setup.jar','overrides/START-HERE.txt'}}
        check(embedded=={k:p.read_bytes() for k,p in client_overrides.items()},'CurseForge override contents mismatch')
        check(hashlib.sha512(embedded[local_rel]).hexdigest()==local_sha,'CurseForge Chepukha SHA-512 mismatch')
        check(z.read('overrides/Iron-Horizon-Setup.jar')==artifacts[0].read_bytes(),'CurseForge embedded Setup JAR mismatch')
    with archive(artifacts[3]) as z:
        kit_mod=mod.relative_to(ROOT).as_posix()
        kit_receipt=receipt.relative_to(ROOT).as_posix()
        jar_allowlist(z,kit_mod)
        sources=list(overrides.values())+[PACK/a for a in (
            'pack.toml','pack.lock.json','README.md','start.sh','build.py','server.properties')]+[mod,receipt]
        kit={p.relative_to(ROOT).as_posix():p for p in sources}
        kit['Iron-Horizon-roadmap.html']=ROOT/'docs/roadmap.html'
        check(set(z.namelist())==set(kit),'Server Kit file list mismatch')
        for rel,p in kit.items():
            check(z.read(rel)==p.read_bytes(),f'Server Kit content mismatch: {rel}')
        check(hashlib.sha512(z.read(kit_mod)).hexdigest()==local_sha,'Server Kit Chepukha SHA-512 mismatch')
        check(json.loads(z.read(kit_receipt))==dict(filename=mod.name,sha512=local_sha),'Server Kit Chepukha manifest mismatch')
    print('Static artifact checks OK',flush=True)


def exercise_installer(tmp, online, output_dir=DIST):
    mod,_,local_sha=first_party_chepukha()
    local_rel='mods/'+mod.name
    with ZipFile(output_dir/'Iron-Horizon-CurseForge.zip') as z:
        z.extractall(tmp)
    root=tmp/'instances/Test/.minecraft'
    root.parent.mkdir(parents=True)
    (tmp/'overrides').rename(root)
    installed_mod=root/local_rel
    check(hashed(installed_mod)==local_sha,'CurseForge preloaded Chepukha hash mismatch')
    installed_mod.unlink()  # Exercise Setup's embedded copy rather than only the imported override.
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
    def install(folder=root,fail=False,installer=test_jar):
        result=subprocess.run(['java','-Xmx128m','-Djava.awt.headless=true','-jar',str(installer),
                               '--install',str(folder)],capture_output=True,timeout=480)
        check((result.returncode!=0)==fail, result.stderr.decode(errors='replace') or 'Installer result unexpected')
    install()
    check(hashed(installed_mod)==local_sha,'Setup did not restore the embedded Chepukha JAR')
    if not renamed.exists():
        alias.rename(renamed)
    install()
    renamed.rename(alias)
    for e in client:
        check(hashed(root/e['dest']/e['filename'])==e['sha512'],e['filename'])
    for rel,src in overrides.items():
        check(hashed(root/rel)==hashed(src),rel)
    opt=root/'options.txt'
    opt.write_bytes(b'local settings')
    install()
    check(opt.read_bytes()==b'local settings','options.txt overwritten')
    for rel in ('config/powah.json5','mods/unknown.jar',local_rel):
        bad=root/rel
        original=bad.read_bytes() if bad.exists() else None
        bad.write_bytes(b'broken')
        install(fail=True)
        check(bad.read_bytes()==b'broken',rel+' overwritten')
        if original is None:
            bad.unlink()
        else:
            bad.write_bytes(original)
    installed_mod.unlink()
    bad_setup=tmp/'bad-embedded-chepukha.jar'
    with ZipFile(test_jar) as src, ZipFile(bad_setup,'w',ZIP_DEFLATED) as out:
        for member in src.namelist():
            out.writestr(member,b'invalid locally bundled JAR' if member=='profile/'+local_rel else src.read(member))
    install(fail=True,installer=bad_setup)
    check(not installed_mod.exists(),'Setup installed mismatched embedded Chepukha bytes')
    install()
    check(hashed(installed_mod)==local_sha,'Setup failed to restore exact Chepukha after bad embedded payload')
    link=root/'mods/link.jar'
    link.symlink_to(alias)
    install(fail=True)
    link.unlink()
    shared=tmp/'.minecraft'
    shared.mkdir()
    (tmp/'alias').symlink_to(shared,target_is_directory=True)
    install(tmp/'alias',fail=True)
    check(not list(shared.iterdir()),'Shared profile modified')
    print('CurseForge 12 + 115, bundled Chepukha and installer checks OK')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    mode=parser.add_mutually_exclusive_group()
    mode.add_argument('--static',action='store_true',help='Only inspect files, without Java')
    mode.add_argument('--online',action='store_true',help='Download Entangled instead of using the cache')
    parser.add_argument('--output-dir',type=Path,default=DIST,help='Archive directory (default: dist)')
    parser.add_argument('--from-mrpack',type=Path,help='Previous official MRPack used for release metadata')
    parser.add_argument('--mrpack-sha256',help='Published SHA-256 of --from-mrpack')
    args=parser.parse_args()
    if (args.from_mrpack is None)!=(args.mrpack_sha256 is None):
        parser.error('--from-mrpack and --mrpack-sha256 must be used together')
    if args.from_mrpack is not None and not args.static:
        parser.error('--from-mrpack requires --static; installer checks require cached client files')
    run_static(args.from_mrpack,args.mrpack_sha256,args.output_dir)
    if not args.static:
        with tempfile.TemporaryDirectory() as tmp:
            exercise_installer(Path(tmp),args.online,args.output_dir)
