#!/usr/bin/env python3
"""Offline tests for opting in to the same Chepukha JAR on both sides."""
from importlib.util import module_from_spec, spec_from_file_location
from pathlib import Path
import json
import tempfile
import unittest
from zipfile import ZipFile

BUILDER = Path(__file__).resolve().parents[2] / "build.py"
SPEC = spec_from_file_location("iron_horizon_builder", BUILDER)
builder = module_from_spec(SPEC)
SPEC.loader.exec_module(builder)


class LocalJarTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.old_root = builder.ROOT
        self.addCleanup(setattr, builder, "ROOT", self.old_root)
        builder.ROOT = self.root
        self.jar = self.root / "ironhorizon_titi-0.1.0.jar"
        self.write_jar()

    def write_jar(self, title="ironhorizon_titi", version=None):
        with ZipFile(self.jar, "w") as archive:
            archive.writestr("META-INF/neoforge.mods.toml", f"""
modLoader = "javafml"
[[mods]]
modId = "{title}"
[[dependencies.ironhorizon_titi]]
modId = "minecraft"
type = "required"
side = "BOTH"
versionRange = "[{version or builder.PACK['minecraft']}]"
[[dependencies.ironhorizon_titi]]
modId = "neoforge"
type = "required"
side = "BOTH"
versionRange = "[{builder.PACK['neoforge']}]"
""")

    def test_pins_same_jar_for_both_sides_and_reopens(self):
        entry = builder.inspect_titi_jar(self.jar)
        dirs = {side: set() for side in ("server", "client")}
        builder.copy_titi(self.jar, entry, dirs)
        for side in dirs:
            copy = self.root / side / "mods" / self.jar.name
            self.assertEqual(copy.read_bytes(), self.jar.read_bytes())
            self.assertEqual(dirs[side], {("mods", self.jar.name)})
        builder.copy_titi(None, entry, {side: set() for side in dirs})

    def test_never_overwrite_an_existing_different_jar(self):
        entry = builder.inspect_titi_jar(self.jar)
        old = self.root / "server/mods" / self.jar.name
        old.parent.mkdir(parents=True)
        old.write_bytes(b"existing")
        with self.assertRaises(ValueError):
            builder.copy_titi(self.jar, entry, {side: set() for side in ("server", "client")})
        self.assertEqual(old.read_bytes(), b"existing")
        self.assertFalse((self.root / "client").exists())

    def test_reject_other_mod_wrong_minecraft_and_symlinks(self):
        for title, version in (("elsewhere", None), ("ironhorizon_titi", "1.20.1")):
            self.write_jar(title, version)
            with self.assertRaises(ValueError):
                builder.inspect_titi_jar(self.jar)
        link = self.root / "ironhorizon_titi-0.2.0.jar"
        link.symlink_to(self.jar)
        with self.assertRaises(ValueError):
            builder.inspect_titi_jar(link)

    def test_stock_bundle_is_required_and_pinned(self):
        first_party = self.root / "first-party"
        first_party.mkdir()
        jar = self.jar.rename(first_party / self.jar.name)
        record = builder.inspect_titi_jar(jar)
        receipt = first_party / "chepukha.json"
        receipt.write_text(json.dumps(record), encoding="utf-8")
        self.assertEqual(builder.bundled_titi(), (jar, record))
        receipt.write_text(json.dumps({**record, "sha512": "a" * 128}), encoding="utf-8")
        with self.assertRaises(ValueError):
            builder.bundled_titi()
        receipt.unlink()
        with self.assertRaises(ValueError):
            builder.bundled_titi()

    def test_reject_modified_locked_filename(self):
        with self.assertRaises(ValueError):
            builder.copy_titi(None, {"filename": "../elsewhere.jar", "sha512": "a" * 128},
                             {"server": set(), "client": set()})


if __name__ == "__main__":
    unittest.main()
