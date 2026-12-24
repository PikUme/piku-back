#!/usr/bin/env bash
# 실행 JAR에 포함된 Flyway 버전으로 일회성 실행기를 컴파일한다.
set -euo pipefail
jar="${1:?Pass the executable JAR}"
context="${2:?Pass the image build context}"
temp="$(mktemp -d)"
trap 'rm -rf "$temp"' EXIT
library="$(unzip -Z1 "$jar" 'BOOT-INF/lib/flyway-core-*.jar')"
case "$library" in
  ""|*$'\n'*) echo "Flyway 라이브러리를 하나만 지정해야 합니다." >&2; exit 1 ;;
esac
unzip -p "$jar" "$library" > "$temp/flyway-core.jar"
mkdir -p "$context/migration"
javac --release 17 -cp "$temp/flyway-core.jar" -d "$context/migration" "$(dirname "$0")/Migrate.java"
cp "$(dirname "$0")/migrate.sh" "$context/migrate.sh"
