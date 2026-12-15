#!/usr/bin/env python3
"""Offline first-party pack integration; run: python3 -B tools/test_chepukha_pack.py.

Requires Python 3.11+ and a JDK (Java/Javac 21 for this pack). Runs in a temporary
checkout against the genuine pinned Chepukha JAR. All third-party mod JARs are
tiny synthetic fixtures; the NeoForge installer and Minecraft do not run.
"""

import hashlib
import io
import json
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
FILENAME = "ironhorizon_titi-0.1.0.jar"
FIRST_PARTY = Path("first-party")
MOD = f"mods/{FILENAME}"
JAR_ENTRY = (Path("sborka") / FIRST_PARTY / FILENAME).as_posix()
RECEIPT_ENTRY = (Path("sborka") / FIRST_PARTY / "chepukha.json").as_posix()
SETUP = "Iron-Horizon-Setup.jar"


def require(condition, explanation):
    if not condition:
        raise AssertionError(explanation)


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


def sha512(payload):
    return hashlib.sha512(payload).hexdigest()


def offline_environment(work):
    home = work / "test-home"
    home.mkdir()
    guard = work / "no-network"
    guard.mkdir()
    (guard / "sitecustomize.py").write_text("""
import socket

def forbidden(*args, **kwargs):
    raise AssertionError("Network requested by the offline release fixture")

socket.create_connection = forbidden
socket.socket.connect = forbidden
socket.socket.connect_ex = forbidden
""", encoding="utf-8")
    # Java's actual public Setup CLI is tested with all remote entries prefilled.
    # check.py additionally runs its own variant whose dependency URLs are file: URIs.
    proxy = " ".join(
        f"-D{protocol}.proxyHost=127.0.0.1 -D{protocol}.proxyPort=1"
        for protocol in ("http", "https")
    )
    return {
        "PATH": os.environ.get("PATH", os.defpath),
        "HOME": str(home),
        "LC_ALL": "C.UTF-8",
        "PYTHONPATH": str(guard),
        "PYTHONDONTWRITEBYTECODE": "1",
        "JAVA_TOOL_OPTIONS": proxy + " -Djava.awt.headless=true -Duser.home=" + str(home),
    }


def run(args, cwd, env, reject=None):
    result = subprocess.run(args, cwd=cwd, env=env, text=True, capture_output=True, timeout=60)
    output = result.stdout + result.stderr
    if reject is None:
        require(result.returncode == 0, f"{args} failed:\n{output}")
    else:
        require(result.returncode != 0 and reject in output,
                f"{args} did not refuse as expected ({reject}):\n{output}")
    return output


def dependency_bytes(filename):
    payload = io.BytesIO()
    with ZipFile(payload, "w") as archive:
        archive.writestr("fixture-only.txt", "Not a mod; offline fixture for " + filename)
    return payload.getvalue()


def stage_source(work):
    source = work / "fixture"
    for folder in ("tools", "docs", "sborka"):
        (source / folder).mkdir(parents=True)
    for path in [*ROOT.joinpath("tools").glob("*.py"), ROOT / "tools/Setup.java",
                 ROOT / "docs/roadmap.html"]:
        if path.resolve() != Path(__file__).resolve():
            shutil.copyfile(path, source / path.relative_to(ROOT))
    pack = source / "sborka"
    for name in ("common", "kubejs", "client-overrides", FIRST_PARTY):
        shutil.copytree(ROOT / "sborka" / name, pack / name)
    for name in ("pack.toml", "README.md", "build.py", "start.sh", "server.properties"):
        shutil.copyfile(ROOT / "sborka" / name, pack / name)

    receipt = json.loads((source / RECEIPT_ENTRY).read_text(encoding="utf-8"))
    mod = (source / JAR_ENTRY).read_bytes()
    require(receipt == {"filename": FILENAME, "sha512": sha512(mod)},
            "The shipped receipt does not pin the genuine Chepukha bytes")
    modules = "sborka/titi-helper/src/main/resources/data/ironhorizon_titi"
    with ZipFile(io.BytesIO(mod)) as archive:
        require(not archive.testzip(), "Broken first-party mod archive")
        metadata = tomllib.loads(archive.read("META-INF/neoforge.mods.toml").decode())
        require([entry["modId"] for entry in metadata["mods"]] == ["ironhorizon_titi"],
                "Unexpected mod identity")
        pack_cfg = tomllib.loads((pack / "pack.toml").read_text(encoding="utf-8"))
        dependencies = metadata["dependencies"]["ironhorizon_titi"]
        require({(d["modId"], d["versionRange"], d["side"]) for d in dependencies} ==
                {(key, f"[{pack_cfg[key]}]", "BOTH") for key in ("minecraft", "neoforge")},
                "Shipped mod dependency versions or side assignment differ from the pack")
        for name in ("titi_rag.json", "titi_guide.json"):
            require(archive.read(f"data/ironhorizon_titi/{name}") ==
                    (ROOT / modules / name).read_bytes(), f"Stale bundled data: {name}")

    lock = json.loads((ROOT / "sborka/pack.lock.json").read_text(encoding="utf-8"))
    require(lock["local_titi"] == receipt, "Production lock does not pin this Chepukha")
    files = lock["files"]
    (pack / ".downloads").mkdir()
    for entry in files:
        filename = entry["filename"]
        require(Path(filename).name == filename and filename.endswith(".jar") and
                filename != FILENAME and entry["dest"] in {"mods", "resourcepacks"},
                f"Invalid or duplicated mod filename: {filename}")
        payload = dependency_bytes(filename)
        cached = pack / ".downloads" / filename
        require(not cached.exists(), f"Duplicate dependency {filename}")
        cached.write_bytes(payload)
        entry["sha512"] = sha512(payload)
        if "client" in entry["sides"]:
            dest = pack / "client" / entry["dest"] / filename
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(payload)
    write_json(pack / "pack.lock.json", lock)
    return source, pack_cfg, lock, mod


def check_members(archive, expected_jars):
    names = archive.namelist()
    require(len(names) == len(set(names)) and not archive.testzip(), "Broken or duplicate zip entries")
    require(all(not PurePosixPath(n).is_absolute() and ".." not in PurePosixPath(n).parts
                and "\\" not in n for n in names), "Unsafe zip entry")
    require({n for n in names if n.lower().endswith(".jar")} == expected_jars,
            "Missing Chepukha or unexpected bundled third-party JAR")


def check_archives(dist, lock, mod, kit):
    with ZipFile(dist / SETUP) as z:
        check_members(z, {f"profile/{MOD}"})
        lines = [line.split("\t") for line in z.read("files.tsv").decode().splitlines()]
        require([row for row in lines if row[0] == MOD] == [[MOD, sha512(mod), ""]],
                "Chepukha absent, duplicated, hashed wrongly or download-based in Setup")
        require(sum(bool(row[2]) for row in lines) == 127, "Setup dependency count changed")
        require(z.read(f"profile/{MOD}") == mod, "Setup changed the embedded binary")
    with ZipFile(dist / "Iron-Horizon.mrpack") as z:
        check_members(z, {f"overrides/{MOD}"})
        index = json.loads(z.read("modrinth.index.json"))
        require(len(index["files"]) == 127 and all(e["path"] != MOD for e in index["files"]),
                "Modrinth should retain 127 downloads with Chepukha in overrides only")
        require(z.read(f"overrides/{MOD}") == mod, "Modrinth changed the binary")
    with ZipFile(dist / "Iron-Horizon-CurseForge.zip") as z:
        check_members(z, {f"overrides/{MOD}", f"overrides/{SETUP}"})
        manifest = json.loads(z.read("manifest.json"))
        require(len(manifest["files"]) == 12, "CurseForge dependency count changed")
        require(z.read(f"overrides/{MOD}") == mod, "CurseForge changed the binary")
        require(z.read(f"overrides/{SETUP}") == (dist / SETUP).read_bytes(),
                "CurseForge does not contain the same Setup")
    with ZipFile(dist / "Iron-Horizon-Server-Kit.zip") as z:
        check_members(z, {JAR_ENTRY})
        require(z.read(JAR_ENTRY) == mod and json.loads(z.read(RECEIPT_ENTRY)) == lock["local_titi"],
                "Server kit does not carry the same binary and receipt")
        require(json.loads(z.read("sborka/pack.lock.json")) == lock, "Kit dependency lock changed")
        z.extractall(kit)


def assert_installed(profile, mod):
    matches = sorted((profile / "mods").glob("ironhorizon_titi-*.jar"))
    require([p.name for p in matches] == [FILENAME] and not matches[0].is_symlink()
            and matches[0].read_bytes() == mod, f"Wrong Chepukha payload or duplicate in {profile}")


def altered_jar(mod):
    # Keep a valid NeoForge JAR with original metadata, but invalidate the pinned hash.
    changed = io.BytesIO(mod)
    with ZipFile(changed, "a") as z:
        z.writestr("unexpected-fixture-member.txt", "Only the hash should reject these bytes.")
    return changed.getvalue()


def test_setup(work, source, env, mod):
    profile = work / "desktop-test-profile"
    shutil.copytree(source / "sborka/client", profile)
    setup = ["java", "-Xmx128m", "-jar", str(source / "dist" / SETUP), "--install", str(profile)]
    target = profile / MOD
    require(not target.exists(), "Desktop test must start without Chepukha")
    run(setup, work, env)
    assert_installed(profile, mod)
    settings = profile / "options.txt"
    settings.write_text("test custom settings\n", encoding="utf-8")
    run(setup, work, env)
    assert_installed(profile, mod)
    require(settings.read_text(encoding="utf-8") == "test custom settings\n", "Setup reset settings")
    other = altered_jar(mod)
    target.write_bytes(other)
    run(setup, work, env, reject=FILENAME)
    require(target.read_bytes() == other, "Setup overwrote an unrelated installation")


def test_server(source, kit, conf, lock, mod, env):
    pack = kit / "sborka"
    shutil.copytree(source / "sborka/.downloads", pack / ".downloads")
    server = pack / "server"
    args = server / f"libraries/net/neoforged/neoforge/{conf['neoforge']}/unix_args.txt"
    args.parent.mkdir(parents=True)
    args.write_text("# Fixture: NeoForge already staged, not launched.\n", encoding="utf-8")
    install = [sys.executable, "-B", "build.py", "install"]
    ready = server / ".pack-ready"
    candidate = kit / JAR_ENTRY
    candidate.write_bytes(altered_jar(mod))
    run(install, pack, env, reject="SHA-512")
    require(not ready.exists() and not (server / "mods").exists() and
            not (pack / "client/mods").exists(), "Hash mismatch allowed a partial install")
    candidate.write_bytes(mod)

    output = run(install, pack, env)
    require("115 серверных и 128 клиентских" in output, "Standard installation count changed")
    for side in ("client", "server"):
        assert_installed(pack / side, mod)
        for e in lock["files"]:
            p = pack / side / e["dest"] / e["filename"]
            if side in e["sides"]:
                require(p.is_file() and sha512(p.read_bytes()) == e["sha512"],
                        f"Third-party fixture missing or changed: {p}")
            else:
                require(not p.exists(), f"Dependency installed on unintended side: {p}")
    require(json.loads((pack / "pack.lock.json").read_text(encoding="utf-8")) == lock, "Lock mutated")
    require(ready.read_text(encoding="utf-8").strip() == conf["neoforge"], "Kit not marked ready")

    # A default rerun repairs a missing package copy without a CLI override.
    (server / MOD).unlink()
    run(install, pack, env)
    assert_installed(server, mod)
    assert_installed(pack / "client", mod)
    bad = server / MOD
    other = altered_jar(mod)
    bad.write_bytes(other)
    run(install, pack, env, reject="SHA-512")
    require(not ready.exists() and bad.read_bytes() == other, "Conflict overwritten or marked ready")


def main():
    with tempfile.TemporaryDirectory(prefix="ih-chepukha-integration-") as tmp:
        work = Path(tmp)
        env = offline_environment(work)
        source, conf, lock, mod = stage_source(work)
        run([sys.executable, "-B", "tools/release.py"], source, env)
        run([sys.executable, "-B", "tools/check.py"], source, env)
        kit = work / "kit"
        check_archives(source / "dist", lock, mod, kit)
        test_setup(work, source, env, mod)
        test_server(source, kit, conf, lock, mod, env)
        print("PASS: verified the pinned Chepukha in 4 archives, Setup and default kit installation.")
        print("PASS: 127 Modrinth / 12 CurseForge downloads; exact client/server bytes; conflict detection.")
        print("Offline third-party fixtures only; neither NeoForge installation nor Minecraft was run.")


if __name__ == "__main__":
    main()
