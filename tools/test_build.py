"""Offline regression checks for the Linux installer; run python3 tools/test_build.py."""
from hashlib import sha256, sha512
from http.client import IncompleteRead
from io import BytesIO
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile

PACK = Path(__file__).resolve().parents[1] / "sborka"
sys.path.insert(0, str(PACK))
import build


class InstallerTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        for name in ("build.py", "pack.toml", "server.properties"):
            shutil.copyfile(PACK / name, self.root / name)
        for name in ("common", "kubejs", "client-overrides"):
            shutil.copytree(PACK / name, self.root / name)
        self.neo = build.PACK["neoforge"]
        self.args = self.root / f"server/libraries/net/neoforged/neoforge/{self.neo}/unix_args.txt"
        self.args.parent.mkdir(parents=True)
        self.args.write_text("test")
        self.patched = self.args.parent / f"neoforge-{self.neo}-server.jar"
        self.mod = self.root / "sample.jar"
        with ZipFile(self.mod, "w") as archive:
            archive.writestr("sample", "test")
        shutil.copyfile(self.mod, self.patched)
        self.entry = dict(name="Test", filename=self.mod.name, dest="mods",
                          sides=["client", "server"], url=self.mod.as_uri(),
                          sha512=sha512(self.mod.read_bytes()).hexdigest())
        self.fingerprint = sha256((self.root / "pack.toml").read_bytes()).hexdigest()
        self.lock = self.root / "pack.lock.json"
        self.lock.write_text(json.dumps(dict(manifest_sha256=self.fingerprint, files=[self.entry])))

    def install(self, success=True):
        result = subprocess.run([sys.executable, "build.py", "install"], cwd=self.root,
                                capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode == 0, success, result.stdout + result.stderr)
        self.assertEqual((self.root / "server/.pack-ready").exists(), success)
        self.assertNotIn("Traceback", result.stderr)
        return result.stderr

    def test_real_lock(self):
        lock = json.loads((PACK / "pack.lock.json").read_text())
        files = build.locked_files(lock, self.fingerprint)
        self.assertTrue({m["name"] for m in build.PACK["mods"]} <= {e["name"] for e in files})

    def test_offline_repair_and_local_settings(self):
        self.install()
        shutil.rmtree(self.root / ".downloads")
        self.mod.unlink()
        dest = self.root / "server/mods/sample.jar"
        dest.unlink()
        options = self.root / "client/options.txt"
        options.write_text("local")
        self.install()
        self.assertEqual(build.digest(dest), self.entry["sha512"])
        self.assertEqual(options.read_text(), "local")
        dest.write_text("modified")
        self.assertIn("sample.jar", self.install(success=False))
        self.assertEqual(dest.read_text(), "modified")

    def test_bad_cache_is_replaced_from_verified_source(self):
        cache = self.root / ".downloads" / self.mod.name
        cache.parent.mkdir()
        cache.write_bytes(b"interrupted")
        self.install()
        self.assertEqual(build.digest(cache), self.entry["sha512"])
        self.assertEqual(build.digest(self.root / "client/mods/sample.jar"), self.entry["sha512"])
        cache.write_bytes(b"interrupted")
        self.mod.unlink()
        (self.root / "client/mods/sample.jar").unlink()
        self.install()
        self.assertFalse(cache.exists())
        self.assertEqual(build.digest(self.root / "client/mods/sample.jar"), self.entry["sha512"])

    def test_changed_quest_is_not_silently_kept(self):
        self.install()
        quest = next((self.root / "server/config/ftbquests/quests/chapters").glob("*.snbt"))
        quest.write_text("{ local: true }")
        self.assertIn(quest.name, self.install(success=False))
        self.assertEqual(quest.read_text(), "{ local: true }")

    def test_invalid_lock(self):
        for files in ([], [self.entry, self.entry], [dict(self.entry, sha512=None)],
                      [dict(self.entry, sides=["unknown"])]):
            self.lock.write_text(json.dumps(dict(manifest_sha256=self.fingerprint, files=files)))
            self.assertIn("pack.lock.json", self.install(success=False))

    def test_truncated_response_uses_fallback(self):
        (self.root / ".downloads").mkdir()
        with patch.object(build, "ROOT", self.root), patch.object(
            build, "request", side_effect=[IncompleteRead(b""), BytesIO(self.mod.read_bytes())]
        ) as request:
            path, checksum = build.download(dict(self.entry, fallback="second"))
        self.assertEqual(request.call_count, 2)
        self.assertEqual(checksum, self.entry["sha512"])
        self.assertEqual(path.read_bytes(), self.mod.read_bytes())

    def test_partial_neoforge_install_is_retried(self):
        self.patched.unlink()
        self.assertTrue(self.args.exists())
        with patch.object(build, "ROOT", self.root), patch.object(
            build, "request", return_value=BytesIO(self.entry["sha512"].encode())
        ), patch.object(
            build, "download", return_value=(self.mod, self.entry["sha512"])
        ), patch.object(build.subprocess, "run") as java:
            java.return_value.stderr = 'openjdk version "21.0.1"'
            java.return_value.stdout = ""
            # NeoForge leaves its launcher arguments even if patching fails.
            with self.assertRaisesRegex(ValueError, "серверный JAR"):
                build.install("java")
            self.assertTrue(self.args.exists())
            self.assertFalse((self.root / "server/.pack-ready").exists())
            java.assert_called_with(
                ["java", "-jar", str(self.mod), "--installServer"],
                cwd=self.root / "server", check=True,
            )

    def test_relative_java_and_empty_checksum(self):
        self.args.unlink()
        with patch.object(build, "ROOT", self.root), patch.object(
            build, "request", return_value=BytesIO(b"")
        ), patch.object(build.subprocess, "run") as run:
            run.return_value.stderr = 'openjdk version "21.0.1"'
            run.return_value.stdout = ""
            with self.assertRaisesRegex(ValueError, "SHA-512"):
                build.install("./bin/java")
        self.assertEqual(run.call_args.args[0][0], str(Path("bin/java").absolute()))


if __name__ == "__main__":
    unittest.main()
