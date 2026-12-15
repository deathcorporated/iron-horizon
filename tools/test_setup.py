"""Offline smoke tests for java -jar ... --install. Run: python3 tools/test_setup.py."""
import hashlib
from pathlib import Path
import subprocess
import tempfile
import unittest
from zipfile import ZipFile


class SetupTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        base = Path(tmp.name)
        source = Path(__file__).with_name('Setup.java')
        subprocess.run(['javac', '-encoding', 'UTF-8', '--release', '17', '-d', str(base),
                        str(source)], check=True)
        mod = base / 'sample.jar'
        mod.write_bytes(b'local sample')
        cls.jar = base / 'Iron-Horizon-Setup.jar'
        with ZipFile(cls.jar, 'w') as archive:
            archive.writestr('META-INF/MANIFEST.MF', 'Manifest-Version: 1.0\r\nMain-Class: Setup\r\n\r\n')
            for compiled in base.glob('Setup*.class'):
                archive.write(compiled, compiled.name)
            rows = []
            for name, data, url in [('mods/sample.jar', mod.read_bytes(), mod.as_uri()),
                                    ('config/example/client.json', b'{}', ''),
                                    ('options.txt', b'pack defaults', '')]:
                rows.append(f'{name}\t{hashlib.sha512(data).hexdigest()}\t{url}\n')
                if not url:
                    archive.writestr('profile/' + name, data)
            archive.writestr('files.tsv', ''.join(rows))

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.cwd = Path(tmp.name)

    def install(self, profile, *, success):
        result = subprocess.run(['java', '-Djava.awt.headless=true', '-jar', str(self.jar),
                                 '--install', str(profile)], cwd=self.cwd, capture_output=True,
                                timeout=30)
        self.assertEqual(result.returncode == 0, success, result.stderr or result.stdout)

    def test_blank_profile_does_not_install_into_working_directory(self):
        self.install('', success=False)
        self.assertEqual(list(self.cwd.iterdir()), [])

    def test_directory_conflict_stops_before_downloading(self):
        (self.cwd / 'config').mkdir()
        blocked = self.cwd / 'config/example'
        blocked.write_bytes(b'keep me')
        self.install(self.cwd, success=False)
        self.assertEqual(blocked.read_bytes(), b'keep me')
        self.assertFalse((self.cwd / 'mods').exists())

    def test_instance_container_is_not_the_game_directory(self):
        instance = self.cwd / 'instances/Тест профиля'
        profile = instance / '.minecraft'
        profile.mkdir(parents=True)
        (instance / 'instance.cfg').touch()
        self.install(instance, success=False)
        self.assertFalse((instance / 'mods').exists())
        self.install(profile, success=True)
        self.assertEqual((profile / 'config/example/client.json').read_bytes(), b'{}')
        renamed = profile / 'mods/renamed.jar'
        (profile / 'mods/sample.jar').rename(renamed)
        (profile / 'options.txt').write_bytes(b'local options')
        self.install(profile, success=True)
        self.assertEqual(list((profile / 'mods').iterdir()), [renamed])
        self.assertEqual((profile / 'options.txt').read_bytes(), b'local options')


if __name__ == '__main__':
    unittest.main()
