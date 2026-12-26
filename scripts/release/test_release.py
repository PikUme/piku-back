# 릴리스 버전과 명세 및 이력 검증을 테스트한다.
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


COMMIT = "a" * 40
PREVIOUS = "b" * 40
INTRO = "c" * 40


class HistoryTests(unittest.TestCase):
    def setUp(self):
        self.previous = dict(schemaVersion=2, version="1.0.0", image=release.IMAGE, commit=PREVIOUS,
                             digest="sha256:" + "d" * 64)
        self.releases = [[dict(tag_name="v1.0.0", draft=False, prerelease=False, immutable=True)]]
        self.remote = COMMIT
        self.previous_tag = PREVIOUS
        self.previous_remote = PREVIOUS
        self.annotated = False
        self.divergent = False

    def command(self, *args):
        if args[:2] == ("git", "rev-parse"):
            return self.previous_tag if "v1.0.0" in args[2] else COMMIT
        if args[:2] == ("git", "ls-remote"):
            tag = "v1.0.0" if "v1.0.0" in args[3] else "v1.1.0"
            commit = self.previous_remote if tag == "v1.0.0" else self.remote
            if not commit:
                return ""
            if self.annotated:
                return f"{'f' * 40}\trefs/tags/{tag}\n{commit}\trefs/tags/{tag}^{{}}"
            return f"{commit}\trefs/tags/{tag}"
        if args[:2] == ("git", "log"):
            return INTRO
        if args[:2] == ("gh", "api"):
            return json.dumps(self.releases)
        raise AssertionError(args)

    def download(self, args, **kwargs):
        self.assertEqual(args[:3], ["gh", "release", "download"])
        directory = Path(args[args.index("--dir") + 1])
        (directory / "deployment.json").write_text(json.dumps(self.previous))

    def check(self, *, new=False):
        with patch.object(release, "run", side_effect=self.command), \
             patch.object(release, "ancestor", side_effect=lambda a, b: not (self.divergent and a == PREVIOUS)), \
             patch.object(release.subprocess, "run", side_effect=self.download):
            return release.history("v1.1.0", COMMIT, new=new)

    def test_valid_history(self):
        self.assertEqual(self.check(), self.previous)

    def test_new_version_requires_unused_tag(self):
        with self.assertRaisesRegex(ValueError, "Tag already exists"):
            self.check(new=True)
        self.remote = None
        self.assertEqual(self.check(new=True), self.previous)

    def test_new_version_rejects_existing_draft(self):
        self.remote = None
        self.releases[0].append(dict(tag_name="v1.1.0", draft=True, prerelease=False))
        with self.assertRaisesRegex(ValueError, "Release or draft already exists"):
            self.check(new=True)

    def test_new_version_rejects_older_version(self):
        self.remote = None
        self.releases[0][0]["tag_name"] = "v2.0.0"
        with self.assertRaisesRegex(ValueError, "Version is already published or older"):
            self.check(new=True)

    def test_changed_remote_tag_is_rejected(self):
        self.remote = "e" * 40
        with self.assertRaisesRegex(ValueError, "Remote tag changed"):
            self.check()

    def test_previous_tag_mismatch_is_rejected(self):
        self.previous_tag = "e" * 40
        with self.assertRaisesRegex(ValueError, "tag and manifest disagree"):
            self.check()

    def test_previous_remote_tag_mismatch_is_rejected(self):
        self.previous_remote = "e" * 40
        with self.assertRaisesRegex(ValueError, "Previous remote tag"):
            self.check()

    def test_annotated_tags_use_peeled_commits(self):
        self.annotated = True
        self.assertEqual(self.check(), self.previous)

    def test_divergent_release_is_rejected(self):
        self.divergent = True
        with self.assertRaisesRegex(ValueError, "does not descend"):
            self.check()

    def test_mutable_previous_release_is_rejected(self):
        self.releases[0][0]["immutable"] = False
        with self.assertRaisesRegex(ValueError, "not immutable"):
            self.check()

if __name__ == "__main__":
    unittest.main()
