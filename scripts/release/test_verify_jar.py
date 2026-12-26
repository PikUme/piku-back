"""JAR 검사에서 인증 파일 이름을 탐지하는지 검증한다.
일반 파일만 있는 JAR은 통과하고 검사 대상이 있으면 거부하는지 확인한다."""

import tempfile
from pathlib import Path
import unittest
from zipfile import ZipFile

from verify_jar import credential_name, verify_jar


class JarTests(unittest.TestCase):
    def test_credential_names(self):
        for name in ("BOOT-INF/classes/firebase-json-key.json", "nested/service_account.json",
                     "nested/example-credentials.json", "example-adminsdk.json"):
            with self.subTest(name=name):
                self.assertTrue(credential_name(name))
        self.assertFalse(credential_name("BOOT-INF/classes/application.json"))

    def test_jar_rejects_credential_entry(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "fixture.jar"
            with ZipFile(path, "w") as jar:
                jar.writestr("BOOT-INF/classes/firebase-json-key.json", "{}")
            with self.assertRaises(ValueError):
                verify_jar(path)

    def test_jar_accepts_normal_entry(self):
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "fixture.jar"
            with ZipFile(path, "w") as jar:
                jar.writestr("BOOT-INF/classes/application.yml", "fixture")
            verify_jar(path)


if __name__ == "__main__":
    unittest.main()
