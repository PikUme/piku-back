"""정식 버전의 숫자 비교와 마이그레이션 체크섬·순서를 검증한다.
중복·지원하지 않는 마이그레이션과 잘못된 명세 식별자는 거부한다."""

import json
import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch

import release


class ReleaseTests(unittest.TestCase):
    def test_stable_versions_are_numeric(self):
        self.assertGreater(release.version("v1.10.0"), release.version("v1.9.99"))
        for tag in ("v01.2.3", "v1.2.3-rc.1", "backend-20260101-abcd", "v1.2", "v1.2.3\n"):
            with self.subTest(tag=tag), self.assertRaises(ValueError):
                release.version(tag)

    def test_flyway_checksum_and_order(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            (directory / "V10__second.sql").write_bytes(b"1234\r\n56789\r\n")
            (directory / "V2__first.sql").write_bytes(b"\xef\xbb\xbf123456789\n")
            self.assertEqual(release.migrations(directory), [
                {"version": "2", "checksum": -873187034, "script": "V2__first.sql",
                 "sha256": "3239019e6fdca1498ce4e5a57df2c3e5d8497188cdb0369c2a90111ec45e478b"},
                {"version": "10", "checksum": -873187034, "script": "V10__second.sql",
                 "sha256": "8d34e8f614f6c412255ca481d9ecacbd36e32e5400cec9709ede1249a688a455"},
            ])

    def test_sha256_normalizes_line_endings_and_preserves_line_positions(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            script = directory / "V1__baseline.sql"
            script.write_bytes(b"-- note\r\nSELECT 1;\r\n")
            windows = release.migrations(directory)[0]
            script.write_bytes(b"-- note\nSELECT 1;\n")
            unix = release.migrations(directory)[0]
            self.assertEqual(windows, unix)
            script.write_bytes(b"-- noteSELECT 1;\n")
            commented = release.migrations(directory)[0]
            self.assertEqual(unix["checksum"], commented["checksum"])
            self.assertNotEqual(unix["sha256"], commented["sha256"])
            script.write_bytes(b"\xef\xbb\xbf-- note\nSELECT 1;\n")
            bom = release.migrations(directory)[0]
            self.assertEqual(unix["checksum"], bom["checksum"])
            self.assertNotEqual(unix["sha256"], bom["sha256"])

    def test_renamed_migration_keeps_checksum_but_changes_script(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            original = directory / "V1__baseline.sql"
            original.write_text("SELECT 1;")
            before = release.migrations(directory)[0]
            original.rename(directory / "V1__renamed.sql")
            after = release.migrations(directory)[0]
            self.assertEqual(before["checksum"], after["checksum"])
            self.assertNotEqual(before["script"], after["script"])
            self.assertEqual(after["script"], "V1__renamed.sql")

    def test_duplicate_and_unsupported_migrations_fail(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            (directory / "V1__one.sql").write_text("one")
            (directory / "V01__two.sql").write_text("two")
            with self.assertRaises(ValueError):
                release.migrations(directory)
            (directory / "V01__two.sql").unlink()
            (directory / "R__repeat.sql").write_text("repeat")
            with self.assertRaises(ValueError):
                release.migrations(directory)

    def test_nested_migrations_are_included_and_unsupported_forms_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            nested = directory / "nested"
            nested.mkdir()
            (directory / "V1__first.sql").write_text("first")
            (nested / "V2__second.sql").write_text("second")
            self.assertEqual([item["version"] for item in release.migrations(directory)], ["1", "2"])
            self.assertEqual(release.migrations(directory)[1]["script"], "nested/V2__second.sql")
            (nested / "R__repeat.sql").write_text("repeat")
            with self.assertRaises(ValueError):
                release.migrations(directory)

    def test_migration_symlinks_are_rejected(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            (directory / "V1__first.sql").write_text("first")
            (directory / "linked").symlink_to(directory, target_is_directory=True)
            with self.assertRaisesRegex(ValueError, "symlinks"):
                release.migrations(directory)

    def test_release_mode_is_automatic_after_first_release_even_if_unapplied_sql_changed(self):
        first = {"version": "1", "checksum": 1}
        published = {"migrations": [first, {"version": "2", "checksum": 2}]}
        candidate = [first, {"version": "2", "checksum": 3}]
        with tempfile.TemporaryDirectory() as temp:
            output = Path(temp) / "deployment.json"
            args = ["release.py", "manifest", "--tag", "v1.2.3", "--commit", "a" * 40,
                    "--digest", "sha256:" + "b" * 64, "--output", str(output)]
            for previous, expected in ((None, "MAINTENANCE"), (published, "AUTO")):
                with self.subTest(previous=previous), patch("sys.argv", args), \
                        patch.object(release, "history", return_value=previous), \
                        patch.object(release, "migrations", return_value=candidate):
                    release.main()
                    manifest = json.loads(output.read_text())
                    self.assertEqual(manifest["deploymentMode"], expected)
                    self.assertEqual(manifest["minimumDeployerVersion"], "2.0.0")
                    self.assertEqual(manifest["migrations"], candidate)

    def test_check_validates_migrations_before_publishing(self):
        args = ["release.py", "check", "--tag", "v1.2.3", "--commit", "a" * 40]
        with patch("sys.argv", args), patch.object(release, "history", return_value=None), \
                patch.object(release, "migrations", side_effect=ValueError("Invalid migration")):
            with self.assertRaisesRegex(ValueError, "Invalid migration"):
                release.main()

    def test_manifest_accepts_previous_and_current_deployer_versions(self):
        data = dict(schemaVersion=1, version="1.2.3", image=release.IMAGE, commit="a" * 40,
                    digest="sha256:" + "b" * 64, minimumDeployerVersion="1.0.0",
                    deploymentMode="AUTO", migrations=[{"version": "1", "checksum": 1}])
        release.check_manifest(data, "v1.2.3")
        data["minimumDeployerVersion"] = "2.0.0"
        release.check_manifest(data, "v1.2.3")
        data["minimumDeployerVersion"] = "3.0.0"
        with self.assertRaises(ValueError):
            release.check_manifest(data, "v1.2.3")

    def test_manifest_rejects_wrong_identity(self):
        data = dict(schemaVersion=1, version="1.2.3", image=release.IMAGE, commit="a" * 40,
                    digest="sha256:" + "b" * 64, minimumDeployerVersion="1.0.0",
                    deploymentMode="AUTO", migrations=[{"version": "1", "checksum": 1}])
        release.check_manifest(data, "v1.2.3")
        with self.assertRaises(ValueError):
            release.check_manifest(data, "v1.2.4")


if __name__ == "__main__":
    unittest.main()
