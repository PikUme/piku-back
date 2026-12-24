"""정식 버전 비교와 배포 명세의 식별 정보 및 형식을 검증한다."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

import release


class ReleaseTests(unittest.TestCase):
    def test_stable_versions_are_numeric(self):
        self.assertGreater(release.version("v1.10.0"), release.version("v1.9.99"))
        self.assertEqual(release.version("v2147483647.0.2147483647"), (2147483647, 0, 2147483647))
        for tag in ("v01.2.3", "v1.2.3-rc.1", "backend-20260101-abcd", "v1.2",
                    "v1.2.3\n", "v2147483648.0.0", "v1.0.2147483648"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.version(tag)

    def test_manifest_contains_only_release_identity(self):
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "deployment.json"
            args = ["release.py", "manifest", "--tag", "v1.2.3", "--commit", "a" * 40,
                    "--digest", "sha256:" + "b" * 64, "--output", str(output)]
            with patch("sys.argv", args), patch.object(release, "history", return_value=None):
                release.main()
            manifest = json.loads(output.read_text())
            self.assertEqual(manifest, dict(schemaVersion=2, version="1.2.3", image=release.IMAGE,
                                            commit="a" * 40, digest="sha256:" + "b" * 64))
            release.check_manifest(manifest, "v1.2.3")
            with self.assertRaises(ValueError):
                release.check_manifest(manifest, "v1.2.4")
            with self.assertRaises(ValueError):
                release.check_manifest(dict(manifest, extra="unexpected"), "v1.2.3")

    def test_legacy_manifest_identity_remains_usable_for_history(self):
        manifest = dict(schemaVersion=1, version="1.2.3", image=release.IMAGE, commit="a" * 40,
                        digest="sha256:" + "b" * 64, deploymentMode="AUTO", migrations=[])
        release.check_manifest(manifest, "v1.2.3")
        for field, value in (("commit", "bad"), ("digest", "bad"), ("image", "other"),
                             ("schemaVersion", 3), ("schemaVersion", True),
                             ("schemaVersion", 2.0), ("schemaVersion", "2")):
            with self.subTest(field=field), self.assertRaises(ValueError):
                release.check_manifest(dict(manifest, **{field: value}), "v1.2.3")

    def test_invalid_digest_is_rejected(self):
        args = ["release.py", "manifest", "--tag", "v1.2.3", "--commit", "a" * 40, "--digest", "bad"]
        with patch("sys.argv", args), patch.object(release, "history", return_value=None):
            with self.assertRaisesRegex(ValueError, "Invalid image digest"):
                release.main()


if __name__ == "__main__":
    unittest.main()
