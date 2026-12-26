#!/usr/bin/env python3
"""CI에서 실행 JAR에 인증 파일이 포함됐는지 검사한다.
파일 이름이 검사 대상과 일치하면 빌드를 실패시킨다."""

from pathlib import PurePosixPath
import re
import sys
from zipfile import ZipFile


def credential_name(name):
    filename = PurePosixPath(name).name.lower()
    return bool(re.fullmatch(r".*(firebase|adminsdk|service[-_]?account|credential).*\.json", filename))


def verify_jar(path):
    with ZipFile(path) as jar:
        if any(credential_name(name) for name in jar.namelist()):
            raise ValueError("Executable JAR contains a credential file")


if __name__ == "__main__":
    try:
        verify_jar(sys.argv[1])
    except (ValueError, OSError) as exc:
        raise SystemExit(str(exc)) from exc
