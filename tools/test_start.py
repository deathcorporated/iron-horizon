"""Exercise the Linux server start script with a disposable fake JVM."""

import fcntl
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


START = Path(__file__).resolve().parents[1] / "sborka" / "start.sh"
ARGS = Path("libraries/net/neoforged/neoforge/21.1.268/unix_args.txt")
SERVER_JAR = ARGS.with_name("neoforge-21.1.268-server.jar")


class ServerStartTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name) / "profile with spaces"
        self.root.mkdir()
        self.server = self.root / "server"
        self.start = self.root / "start.sh"
        shutil.copyfile(START, self.start)
        self.java = self.root / "fake java"
        self.java.write_text('#!/bin/bash\nflock -n 9 || exit 72\nprintf "%s\\n" "$PWD" "$@"\n')
        self.java.chmod(0o755)

    def launch(self):
        return subprocess.run(
            ["bash", str(self.start), "extra arg"], cwd=self.root.parent,
            env={**os.environ, "JAVA_BIN": str(self.java), "MC_XMS": "1G", "MC_XMX": "2G"},
            capture_output=True, text=True, timeout=5,
        )

    def prepare(self):
        (self.server / ARGS).parent.mkdir(parents=True)
        (self.server / ARGS).touch()
        (self.server / SERVER_JAR).write_bytes(b"not a JVM, just a launch fixture")
        (self.server / ".pack-ready").write_text("21.1.268\n")

    def test_missing_installation_reports_next_step(self):
        for absent in ("directory", "marker"):
            with self.subTest(absent=absent):
                result = self.launch()
                self.assertEqual(result.returncode, 1)
                self.assertIn("python3 build.py install", result.stderr)
            if absent == "directory":
                self.server.mkdir()

    def test_does_not_launch_without_explicit_eula(self):
        self.prepare()
        for text in (None, "eula=false\n", "#eula=true\n"):
            with self.subTest(text=text):
                if text is not None:
                    (self.server / "eula.txt").write_text(text)
                result = self.launch()
                self.assertEqual(result.returncode, 1)
                self.assertIn("https://aka.ms/MinecraftEULA", result.stderr)
                self.assertEqual(result.stdout, "")

    def test_launches_from_another_directory_and_accepts_crlf(self):
        self.prepare()
        (self.server / "eula.txt").write_bytes(b"# comment\r\neula=true\r\n")
        result = self.launch()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout.splitlines(), [
            str(self.server), "-Xms1G", "-Xmx2G", "-XX:+UseG1GC",
            f"@{ARGS.as_posix()}", "nogui", "extra arg",
        ])

    def test_busy_lock_refuses_to_launch(self):
        with (self.root / ".install.lock").open("a") as lock:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            result = self.launch()
        self.assertEqual(result.returncode, 1)
        self.assertIn("Сервер уже запущен или идёт установка", result.stderr)

    def test_bad_marker_or_missing_neo_files_fails_before_java(self):
        self.prepare()
        (self.server / "eula.txt").write_text("eula=true\n")
        (self.server / ARGS).unlink()
        result = self.launch()
        self.assertIn("Не найдены аргументы запуска NeoForge", result.stderr)
        self.assertEqual(result.returncode, 1)
        (self.server / ARGS).touch()
        (self.server / SERVER_JAR).unlink()
        result = self.launch()
        self.assertIn("Серверный JAR NeoForge не установлен", result.stderr)
        self.assertEqual(result.returncode, 1)
        (self.server / ".pack-ready").write_text("")
        result = self.launch()
        self.assertIn("Не удалось прочитать версию NeoForge", result.stderr)
        self.assertEqual(result.returncode, 1)


if __name__ == "__main__":
    unittest.main()
