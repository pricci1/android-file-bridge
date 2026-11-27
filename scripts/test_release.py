import base64
import hashlib
from pathlib import Path
import stat
import tempfile
import unittest
import zipfile

import release


class ReleaseTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.versions = self.root / "version.properties"
        self.versions.write_text("versionName=1.0.0\nversionCode=2\n")

    def test_tag_must_exactly_match_the_version(self):
        self.assertEqual(("1.0.0", 2), release.check_tag("v1.0.0", self.root))
        for tag in ["1.0.0", "v1.0", "v1.0.1", "v1.0.0-rc.1", "v1.0.0;echo unsafe"]:
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.check_tag(tag, self.root)

    def test_invalid_versions_fail_before_a_release_can_be_built(self):
        for value in ["versionName=01.0.0\nversionCode=2", "versionName=1.0.0\nversionCode=0",
                      "versionName=1.0.0\nversionCode=2100000001", "versionName=1.0.0\nversionCode=2\nversionCode=3"]:
            self.versions.write_text(value)
            with self.subTest(value=value), self.assertRaises(ValueError):
                release.read_version(self.root)

    def test_signing_key_is_private_and_cannot_be_accidentally_overwritten(self):
        path = self.root / "release.jks"
        release.write_keystore(path, base64.b64encode(b"test fixture").decode())
        self.assertEqual(b"test fixture", path.read_bytes())
        self.assertEqual(0o600, stat.S_IMODE(path.stat().st_mode))
        with self.assertRaises(FileExistsError):
            release.write_keystore(path, "eA==")
        for encoded in [None, "", "not base64!!"]:
            with self.subTest(encoded=encoded), self.assertRaises(ValueError):
                release.write_keystore(self.root / "bad.jks", encoded)

    def test_release_assets_have_a_verifiable_checksum(self):
        apk = self.root / "fixture.apk"
        with zipfile.ZipFile(apk, "w") as archive:
            archive.writestr("AndroidManifest.xml", "fixture")
            archive.writestr("classes.dex", b"fixture")
        target = release.package_apk(apk, self.root / "dist", self.root)
        self.assertEqual("file-bridge-1.0.0.apk", target.name)
        expected = hashlib.sha256(target.read_bytes()).hexdigest() + "  " + target.name + "\n"
        self.assertEqual(expected, (target.parent / "SHA256SUMS").read_text())
        with self.assertRaises(ValueError):
            release.package_apk(apk, target.parent, self.root)

    def test_a_non_apk_is_not_published(self):
        apk = self.root / "fixture.zip"
        with zipfile.ZipFile(apk, "w") as archive:
            archive.writestr("hello.txt", "hello")
        with self.assertRaises(ValueError):
            release.package_apk(apk, self.root / "dist", self.root)


if __name__ == "__main__":
    unittest.main()
