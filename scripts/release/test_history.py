"""릴리스 이력 검사에서 태그 변경과 갈라진 커밋을 거부하는지 검증한다.
이전 태그와 명세가 일치하고 이력이 이어지는 경우를 확인한다."""

import json
from pathlib import Path
import unittest
from unittest.mock import patch

import release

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
        self.divergent = False

    def command(self, *args):
        if args[:2] == ("git", "rev-parse"):
            return self.previous_tag if "v1.0.0" in args[2] else COMMIT
        if args[:2] == ("git", "ls-remote"):
            return f"{self.remote}\trefs/tags/v1.1.0" if self.remote else ""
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
