#!/usr/bin/env python3
"""Build a Minecraft server and its matching client files from pack.toml."""

import argparse
from concurrent.futures import ThreadPoolExecutor
from contextlib import contextmanager
import fcntl
from functools import cache
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
import tomllib
from urllib.error import HTTPError, URLError
from urllib.parse import quote, urlencode
from urllib.request import Request, urlopen
from zipfile import BadZipFile, ZipFile, is_zipfile

ROOT = Path(__file__).resolve().parent
PACK = tomllib.loads((ROOT / "pack.toml").read_text())
API = "https://api.modrinth.com/v2"
MAVEN = "https://maven.neoforged.net/releases/net/neoforged/neoforge"
AGENT = "IndustrialMinecraftPack/1.0 (local modpack installer)"
SIDES = {"both": {"server", "client"}, "server": {"server"}, "client": {"client"}}
TITI_MOD_ID = "ironhorizon_titi"
TITI_FILENAME = re.compile(r"ironhorizon_titi-[0-9]+\.[0-9]+\.[0-9]+(?:[-.][A-Za-z0-9.-]+)?\.jar\Z")


def request(url):
    for attempt in range(3):
        try:
            return urlopen(Request(url, headers={"User-Agent": AGENT}), timeout=30)
        except HTTPError as error:
            if error.code not in {429, 502, 503, 504} or attempt == 2:
                raise
        except URLError as error:
            if attempt == 2:
                raise OSError(f"{url}: {error.reason}") from error


@cache
def api(path):
    with request(API + path) as response:
        return json.load(response)


def matches(version, loader):
    return PACK["minecraft"] in version["game_versions"] and loader in version["loaders"]


def find_version(project, loader, pin=None):
    query = urlencode({
        "game_versions": json.dumps([PACK["minecraft"]]),
        "loaders": json.dumps([loader]),
    })
    versions = api(f"/project/{quote(project, safe='')}/version?{query}")
    versions = [v for v in versions if matches(v, loader)]
    if pin:
        return next((v for v in versions if pin in (v["id"], v["version_number"], v["name"])), None)
    return max(versions, key=lambda v: (
        {"release": 2, "beta": 1, "alpha": 0}.get(v["version_type"], -1),
        v["date_published"],
    ), default=None)


def cf_page(mod):
    slug, _, file_id, _ = mod["cf"]
    return f"https://www.curseforge.com/minecraft/mc-mods/{slug}/files/{file_id}"


def resolve():
    selected = {}
    files = {}
    dependency_overrides = {}

    def add(entry):
        name = entry["filename"]
        suffix = ".zip" if entry["dest"] == "shaderpacks" else ".jar"
        if Path(name).name != name or not name.endswith(suffix):
            raise ValueError(f"Недопустимое имя файла: {name}")
        old = files.get(name)
        if old is not None:
            if old["url"] != entry["url"] or old["dest"] != entry["dest"]:
                raise ValueError(f"Два разных источника для {name}")
            old["sides"] = sorted(set(old["sides"]) | set(entry["sides"]))
        else:
            files[name] = entry

    def add_modrinth(version, sides, dest, name=None):
        project_id = version["project_id"]
        project = api(f"/project/{project_id}")
        name = name or project["title"]
        active_sides = {
            side for side in sides
            if dest == "resourcepacks" or project.get(f"{side}_side") != "unsupported"
        }
        if not active_sides:
            raise ValueError(f"{name} не поддерживает запрошенную сторону: {sorted(sides)}")

        old = selected.get(project_id)
        if old and old["id"] != version["id"]:
            raise ValueError(
                f"Конфликт версий {name}: {old['version_number']} и {version['version_number']}"
            )
        selected[project_id] = version

        suffix = ".zip" if dest == "shaderpacks" else ".jar"
        jars = [f for f in version["files"] if f["filename"].endswith(suffix)]
        if not jars:
            raise ValueError(f"{name}: в релизе отсутствует {suffix}")
        jar = next((f for f in jars if f["primary"]), jars[0])
        add({
            "name": name, "filename": jar["filename"], "url": jar["url"],
            "sha512": jar["hashes"]["sha512"], "sides": sorted(active_sides), "dest": dest,
        })
        return active_sides

    pending = []
    for mod in PACK["mods"]:
        name = mod["name"]
        sides = SIDES[mod.get("side", "both")]
        dest = mod.get("dest", "mods")
        if "url" in mod:
            add({
                "name": name, "filename": mod["url"].rsplit("/", 1)[-1],
                "url": mod["url"], "sha512": mod["sha512"],
                "dest": dest, "sides": sorted(sides),
            })
            continue
        version = None
        if mod.get("mr"):
            try:
                version = find_version(mod["mr"], mod.get("loader", "neoforge"), mod.get("version"))
            except HTTPError as error:
                if error.code != 404 or not mod.get("cf"):
                    raise
        if version:
            active = add_modrinth(version, sides, dest, name)
            if dest == "mods":
                pending.append((version, active))
                dependency_overrides[version["id"]] = set(mod.get("use_pack_dependency", ()))
            continue
        if not mod.get("cf"):
            raise ValueError(f"{name}: не найден релиз для {PACK['minecraft']}")
        slug, project_id, file_id, filename = mod["cf"]
        artifact = f"{slug}-{project_id}"
        print(f"CurseForge: {name}", flush=True)
        add({
            "name": name, "filename": filename, "page": cf_page(mod), "dest": dest,
            "sides": sorted(sides), "sha512": None,
            "url": f"https://cursemaven.com/curse/maven/{artifact}/{file_id}/{artifact}-{file_id}.jar",
            "fallback": f"https://www.curseforge.com/minecraft/mc-mods/{slug}/download/{file_id}/file",
        })

    processed = set()
    for version, sides in pending:
        for side in sides:
            key = (version["id"], side)
            if key in processed:
                continue
            processed.add(key)
            for dep in version.get("dependencies", []):
                if dep["dependency_type"] != "required":
                    continue
                project_id, version_id = dep.get("project_id"), dep.get("version_id")
                if project_id in dependency_overrides.get(version["id"], ()):
                    dependency = selected.get(project_id)
                elif version_id:
                    dependency = api(f"/version/{version_id}")
                else:
                    dependency = selected.get(project_id) or (
                        find_version(project_id, "neoforge") if project_id else None
                    )
                if not dependency or not matches(dependency, "neoforge"):
                    raise ValueError(
                        f"{version['name']}: недоступна обязательная зависимость "
                        f"{version_id or project_id or dep.get('file_name')}"
                    )
                active = add_modrinth(dependency, {side}, "mods")
                pending.append((dependency, active))

    for version in selected.values():
        for dep in version.get("dependencies", []):
            if dep["dependency_type"] != "incompatible":
                continue
            other = selected.get(dep.get("project_id"))
            if other and dep.get("version_id") in (None, other["id"]):
                raise ValueError(f"Несовместимые моды: {version['name']} и {other['name']}")
    return sorted(files.values(), key=lambda entry: entry["filename"])


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha512").hexdigest()


def validate(path, expected=None):
    if not is_zipfile(path):
        raise ValueError("получен файл, который не является JAR")
    checksum = digest(path)
    if expected and checksum != expected:
        raise ValueError("SHA-512 не совпадает с манифестом")
    return checksum


def download(entry):
    filename = entry["filename"]
    cached = ROOT / ".downloads" / filename
    manual = ROOT / "curseforge" / filename
    expected = entry["sha512"]
    if cached.is_file():
        try:
            return cached, validate(cached, expected)
        except ValueError:
            cached.unlink()
    if entry.get("page") and manual.is_file():
        return manual, validate(manual, expected)

    errors = []
    for url in filter(None, [entry["url"], entry.get("fallback")]):
        try:
            with tempfile.NamedTemporaryFile(dir=cached.parent, delete=False) as temp:
                temporary = Path(temp.name)
            try:
                with request(url) as response, temporary.open("wb") as target:
                    shutil.copyfileobj(response, target)
                checksum = validate(temporary, expected)
                temporary.replace(cached)
                return cached, checksum
            finally:
                temporary.unlink(missing_ok=True)
        except (OSError, ValueError) as error:
            errors.append(str(error))
    message = f"{entry['name']}: " + " / ".join(errors)
    if entry.get("page"):
        message += f". Скачайте с {entry['page']} и положите в curseforge/{filename}"
    raise ValueError(message)


def copy_file(source, destination):
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.NamedTemporaryFile(dir=destination.parent, delete=False) as temp:
        temporary = Path(temp.name)
    try:
        shutil.copyfile(source, temporary)
        temporary.replace(destination)
    finally:
        temporary.unlink(missing_ok=True)


def save_text(path, contents):
    with tempfile.NamedTemporaryFile(
        dir=path.parent, encoding="utf-8", mode="w", delete=False
    ) as stream:
        stream.write(contents)
        temporary = Path(stream.name)
    temporary.replace(path)


def normalized_config(path):
    text = path.read_text(encoding="utf-8")
    if path.suffix == ".json5":
        return text.replace("\r\n", "\n").replace("\r", "\n").encode("utf-8")
    elif path.suffix == ".json":
        value = json.loads(text)
    elif path.suffix == ".toml":
        value = tomllib.loads(text)
    else:
        return text.encode("utf-8")
    return json.dumps(value, sort_keys=True, separators=(",", ":"), ensure_ascii=False).encode("utf-8")


@contextmanager
def install_lock():
    with (ROOT / ".install.lock").open("a") as stream:
        fcntl.flock(stream, fcntl.LOCK_EX | fcntl.LOCK_NB)
        yield


def inspect_titi_jar(path):
    if (path.is_symlink() or not path.is_file() or not TITI_FILENAME.fullmatch(path.name)
            or path.stat().st_size > 16 * 1024 * 1024):
        raise ValueError("Укажите обычный JAR Чепухи из build/libs (до 16 МиБ).")
    try:
        with ZipFile(path) as archive:
            name = "META-INF/neoforge.mods.toml"
            member = archive.getinfo(name)
            if archive.namelist().count(name) != 1 or member.file_size > 16 * 1024:
                raise ValueError("Недопустимый размер или дубликат метаданных мода.")
            modinfo = tomllib.loads(archive.read(member).decode("utf-8"))
    except (BadZipFile, KeyError, UnicodeError) as error:
        raise ValueError("В JAR Чепухи отсутствуют метаданные NeoForge.") from error
    entries = modinfo.get("mods", [])
    if modinfo.get("modLoader") != "javafml" or [entry.get("modId") for entry in entries] != [TITI_MOD_ID]:
        raise ValueError("Указанный JAR не является модом Чепухи.")
    deps = modinfo.get("dependencies", {}).get(TITI_MOD_ID, [])
    required = {dep.get("modId"): dep.get("versionRange") for dep in deps
                if dep.get("type") == "required" and dep.get("side") == "BOTH"}
    if required.get("minecraft") != f"[{PACK['minecraft']}]" or required.get("neoforge") != f"[{PACK['neoforge']}]":
        raise ValueError("JAR Чепухи не подходит к версиям Minecraft и NeoForge сборки.")
    return {"filename": path.name, "sha512": digest(path)}


def copy_titi(path, expected, wanted):
    if (not isinstance(expected, dict) or not isinstance(expected.get("filename"), str)
            or not TITI_FILENAME.fullmatch(expected["filename"])
            or not isinstance(expected.get("sha512"), str)
            or not re.fullmatch(r"[a-f0-9]{128}", expected["sha512"])):
        raise ValueError("Повреждена запись Чепухи в pack.lock.json.")
    filename, checksum = expected["filename"], expected["sha512"]
    targets = [ROOT / side / "mods" / filename for side in sorted(wanted)]
    for target in targets:
        if target.is_symlink():
            raise ValueError(f"Отказываюсь устанавливать мод через ссылку: {target}")
        if target.exists() and (not target.is_file() or digest(target) != checksum):
            raise ValueError(f"JAR Чепухи уже существует с другой SHA-512: {target}")
        if not target.exists() and path is None:
            raise ValueError("Не хватает записанного JAR Чепухи. Передайте этот же JAR через --titi-jar.")
    for side, target in zip(sorted(wanted), targets):
        if not target.exists():
            copy_file(path, target)
            if digest(target) != checksum:
                target.unlink(missing_ok=True)
                raise ValueError("Исходный JAR изменился во время копирования.")
        wanted[side].add(("mods", filename))


def bundled_titi():
    base = ROOT / "first-party"
    receipt = base / "chepukha.json"
    if base.is_symlink() or receipt.is_symlink() or not receipt.is_file():
        raise ValueError("Штатный файл first-party/chepukha.json отсутствует.")
    entry = json.loads(receipt.read_text(encoding="utf-8"))
    if (not isinstance(entry, dict) or set(entry) != {"filename", "sha512"}
            or not isinstance(entry["filename"], str)
            or not TITI_FILENAME.fullmatch(entry["filename"])):
        raise ValueError("Некорректный манифест штатного JAR Чепухи.")
    jar = base / entry["filename"]
    if inspect_titi_jar(jar) != entry:
        raise ValueError("Штатный JAR Чепухи не совпадает с манифестом SHA-512.")
    return jar, entry


def install(java, titi_jar=None):
    bundled_jar, local_titi = bundled_titi()
    if titi_jar is None:
        titi_jar = bundled_jar
    elif inspect_titi_jar(titi_jar) != local_titi:
        raise ValueError("Через --titi-jar можно указать только точную копию штатного JAR.")
    ready = ROOT / "server" / ".pack-ready"
    ready.unlink(missing_ok=True)
    fingerprint = hashlib.sha256((ROOT / "pack.toml").read_bytes()).hexdigest()
    lock_path = ROOT / "pack.lock.json"
    if lock_path.exists():
        lock = json.loads(lock_path.read_text())
        if lock["manifest_sha256"] != fingerprint:
            raise ValueError("pack.toml изменён. Для нового состава используйте отдельную копию папки.")
        files = lock["files"]
        locked_titi = lock.get("local_titi")
        if locked_titi is not None:
            if local_titi is not None and local_titi != locked_titi:
                raise ValueError("Чепуха уже закреплена в профиле. Для другой версии используйте отдельную копию.")
            local_titi = locked_titi
    else:
        files = resolve()

    server = ROOT / "server"
    neo = PACK["neoforge"]
    installer = f"neoforge-{neo}-installer.jar"
    args = server / f"libraries/net/neoforged/neoforge/{neo}/unix_args.txt"
    if not args.is_file():
        result = subprocess.run([java, "-version"], capture_output=True, text=True, check=True)
        if not re.search(r'version "21(?:\.|")', result.stderr + result.stdout):
            raise ValueError("Укажите Java 21 через --java.")
        with request(f"{MAVEN}/{neo}/{installer}.sha512") as response:
            installer_sha = response.read().decode().split()[0].lower()
        if not re.fullmatch(r"[a-f0-9]{128}", installer_sha):
            raise ValueError("NeoForge Maven вернул неверную SHA-512 установщика.")
        files_for_install = files + [{
            "name": "NeoForge installer", "filename": installer,
            "url": f"{MAVEN}/{neo}/{installer}", "sha512": installer_sha,
        }]
    else:
        files_for_install = files

    (ROOT / ".downloads").mkdir(exist_ok=True)
    (ROOT / "curseforge").mkdir(exist_ok=True)
    downloads = {}
    errors = []
    with ThreadPoolExecutor(max_workers=6) as pool:
        futures = {pool.submit(download, entry): entry for entry in files_for_install}
        for future, entry in futures.items():
            try:
                downloads[entry["filename"]] = future.result()
            except (OSError, ValueError) as error:
                errors.append(str(error))
    if errors:
        raise ValueError("\n".join(errors))

    wanted = {"server": set(), "client": set()}
    for entry in files:
        filename = entry["filename"]
        entry["sha512"] = downloads[filename][1]
        for side in entry["sides"]:
            wanted[side].add((entry["dest"], filename))
    for side in wanted:
        existing = {p.name for p in (ROOT / side / "mods").glob("*.jar")}
        allowed = {name for dest, name in wanted[side] if dest == "mods"}
        if isinstance(local_titi, dict) and isinstance(local_titi.get("filename"), str):
            allowed.add(local_titi["filename"])
        extra = sorted(existing - allowed)
        if extra:
            raise ValueError(f"{side}/mods содержит сторонние JAR: {', '.join(extra)}")

    if installer in downloads:
        server.mkdir(exist_ok=True)
        subprocess.run(
            [java, "-jar", str(downloads[installer][0]), "--installServer"],
            cwd=server, check=True,
        )
        if not args.is_file():
            raise ValueError("Установщик NeoForge не создал unix_args.txt.")

    for entry in files:
        filename = entry["filename"]
        source, checksum = downloads[filename]
        for side in entry["sides"]:
            destination = ROOT / side / entry["dest"] / filename
            if destination.exists() and digest(destination) != checksum:
                raise ValueError(f"Файл уже существует с другой SHA-512: {destination}")
            if not destination.exists():
                copy_file(source, destination)

    if local_titi is not None:
        copy_titi(titi_jar, local_titi, wanted)

    for folder, sides in [("kubejs", wanted), ("client-overrides", ["client"]), ("common", wanted)]:
        base = ROOT / folder
        for source in base.rglob("*"):
            if not source.is_file():
                continue
            critical_config = folder == "common" and source.is_relative_to(base / "config") and source.suffix in {".json", ".json5", ".toml"}
            if critical_config:
                normalized_config(source)
            elif source.suffix == ".json":
                json.loads(source.read_text())
            relative = source.relative_to(ROOT if folder == "kubejs" else base)
            for side in sides:
                target = ROOT / side / relative
                if target.exists():
                    if critical_config:
                        try:
                            same = normalized_config(target) == normalized_config(source)
                        except (OSError, ValueError, json.JSONDecodeError) as error:
                            raise ValueError(f"Конфиг повреждён или изменён локально: {target}. Сохраните резервную копию и восстановите его вручную ({error}).") from error
                        if not same:
                            raise ValueError(f"Критичный конфиг изменён: {target}. Сохраните резервную копию и восстановите его вручную; файл не перезаписан.")
                    if folder == "kubejs" and digest(target) != digest(source):
                        raise ValueError(f"Файл KubeJS изменён локально: {target}")
                    continue
                copy_file(source, target)

    properties = server / "server.properties"
    if not properties.exists():
        copy_file(ROOT / "server.properties", properties)
    eula = server / "eula.txt"
    if not eula.exists():
        save_text(eula, "# https://aka.ms/MinecraftEULA\neula=false\n")
    payload = {"manifest_sha256": fingerprint, "files": files}
    if local_titi is not None:
        payload["local_titi"] = local_titi
    save_text(lock_path, json.dumps(payload, ensure_ascii=False, indent=2) + "\n")
    save_text(ready, neo + "\n")
    print(f"Готово: {len(wanted['server'])} серверных и {len(wanted['client'])} клиентских файлов.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=["plan", "install"])
    parser.add_argument("--java", default="java", help="путь к Java 21")
    parser.add_argument("--titi-jar", type=Path, help="точная локальная копия штатного JAR Чепухи")
    args = parser.parse_args()
    if args.command == "plan":
        if args.titi_jar is not None:
            parser.error("--titi-jar используется только с install.")
        print(f"Minecraft {PACK['minecraft']} / NeoForge {PACK['neoforge']}")
        jar, _ = bundled_titi()
        print(f"both    Чепуха  {jar.relative_to(ROOT)}")
        for mod in PACK["mods"]:
            source = mod.get("url") or (f"https://modrinth.com/project/{mod['mr']}" if mod.get("mr") else cf_page(mod))
            print(f"{mod.get('side', 'both'):6}  {mod['name']}  {source}")
        return
    try:
        with install_lock():
            install(args.java, args.titi_jar)
    except (OSError, ValueError, subprocess.SubprocessError) as error:
        sys.exit(f"Сборка остановлена: {error}")


if __name__ == "__main__":
    main()
