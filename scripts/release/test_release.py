"""정식 버전의 숫자 비교와 마이그레이션 체크섬·순서를 검증한다.
중복·지원하지 않는 마이그레이션과 잘못된 명세 식별자는 거부한다."""

import tempfile
from pathlib import Path
import unittest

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
                {"version": "2", "checksum": -873187034},
                {"version": "10", "checksum": -873187034},
            ])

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

    def test_only_unchanged_or_appended_migrations_are_automatic(self):
        first = {"version": "1", "checksum": 1}
        second = {"version": "2", "checksum": 2}
        third = {"version": "3", "checksum": 3}
        previous = {"migrations": [first, third]}
        self.assertEqual(release.deployment_mode(previous, [first, third]), "AUTO")
        self.assertEqual(release.deployment_mode(previous, [first, third, {"version": "4", "checksum": 4}]), "AUTO")
        for current in ([first], [first, second, third], [first, {"version": "3", "checksum": 4}]):
            with self.subTest(current=current):
                self.assertEqual(release.deployment_mode(previous, current), "MAINTENANCE")
        self.assertEqual(release.deployment_mode(None, [first]), "MAINTENANCE")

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
