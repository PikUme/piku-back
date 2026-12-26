#!/bin/sh
# CI와 개발자가 임시 값으로 Compose 네트워크·볼륨·포트를 검증한다.
# 컨테이너를 시작하지 않고 compose.sh가 전달하는 명령도 확인한다.

set -eu

# Non-sensitive fixtures for rendering the production configuration only.
export APP_IMAGE="example.invalid/piku-back@sha256:$(printf '%064d' 0)"
export MINIO_ROOT_USER=fixture MINIO_ROOT_PASSWORD=fixture

REPOSITORY_ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$REPOSITORY_ROOT"

normalize_lines() {
  sed '/^$/d' | LC_ALL=C sort | paste -sd ' ' -
}

compose_config() {
  output_option=$1
  shift

  DB_PORT="" \
    GOOGLE_APPLICATION_CREDENTIALS=validation-credentials.json \
    docker compose --env-file /dev/null "$@" config --no-env-resolution "$output_option"
}

compose_service_json_with_db_port() {
  db_port=$1
  service=$2
  shift 2

  DB_PORT="$db_port" \
    GOOGLE_APPLICATION_CREDENTIALS=validation-credentials.json \
    docker compose --env-file /dev/null "$@" \
      config --no-env-resolution --format json "$service"
}

compose_dev_service_json() {
  service=$1
  shift

  MAILPIT_SMTP_PORT=11025 \
    MAILPIT_UI_PORT=18025 \
    GOOGLE_APPLICATION_CREDENTIALS=validation-credentials.json \
    docker compose --env-file /dev/null "$@" \
      config --no-env-resolution --format json "$service"
}

assert_service_set() {
  label=$1
  expected_services=$2
  shift 2

  actual=$(compose_config --services "$@" | normalize_lines)
  expected=$(printf '%s\n' $expected_services | normalize_lines)

  if [ "$actual" != "$expected" ]; then
    printf '%s services mismatch\nexpected: %s\nactual:   %s\n' \
      "$label" "$expected" "$actual" >&2
    exit 1
  fi
}

assert_no_profiles() {
  label=$1
  shift

  profiles=$(compose_config --profiles "$@" | normalize_lines)
  if [ -n "$profiles" ]; then
    printf '%s must not declare profiles: %s\n' "$label" "$profiles" >&2
    exit 1
  fi
}

assert_profile_set() {
  label=$1
  expected_profiles=$2
  shift 2

  actual=$(compose_config --profiles "$@" | normalize_lines)
  expected=$(printf '%s\n' $expected_profiles | normalize_lines)

  if [ "$actual" != "$expected" ]; then
    printf '%s profiles mismatch\nexpected: %s\nactual:   %s\n' \
      "$label" "$expected" "$actual" >&2
    exit 1
  fi
}

assert_db_port() {
  label=$1
  db_port=$2
  expected_published_port=$3
  service=$4
  shift 4

  rendered=$(compose_service_json_with_db_port "$db_port" "$service" "$@")

  if ! printf '%s\n' "$rendered" | grep -F "\"target\": 3306" >/dev/null; then
    printf '%s must keep the MySQL container port at 3306\n' "$label" >&2
    exit 1
  fi

  if ! printf '%s\n' "$rendered" |
    grep -F "\"published\": \"$expected_published_port\"" >/dev/null; then
    printf '%s published port mismatch: expected %s\n' \
      "$label" "$expected_published_port" >&2
    exit 1
  fi
}

assert_prod_server_port() (
  setting=$1
  expected=$2
  case "$setting" in
    unset) unset SERVER_PORT ;;
    empty) export SERVER_PORT= ;;
    custom) export SERVER_PORT=18080 ;;
    *) exit 2 ;;
  esac
  compose_config --format=json -f docker-compose.prod.yml | python3 -c '
import json, sys
app = json.load(sys.stdin)["services"]["app"]
port = sys.argv[1]
assert str(app["environment"]["SERVER_PORT"]) == port
ports = app["ports"]
assert len(ports) == 1
assert ports[0]["host_ip"] == "127.0.0.1"
assert str(ports[0]["published"]) == port and str(ports[0]["target"]) == port
probe = app["healthcheck"]["test"][1]
assert probe.count("SERVER_PORT:-8080") == 1
assert probe.count("/actuator/health") == 1 and "/actuator/health/readiness" not in probe
assert app["environment"]["MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED"] == "true"
' "$expected"
)

validate_core() {
  env_file_reset=$(mktemp)
  trap 'rm -f "$env_file_reset"' EXIT HUP INT TERM
  printf 'services:\n  app:\n    env_file: !reset []\n' > "$env_file_reset"

  dev_files="-f docker-compose.dev.yml -f docker-compose.infra.yml -f $env_file_reset"
  prod_files="-f docker-compose.prod.yml"

  # Word splitting is intentional so each Compose flag is passed separately.
  # shellcheck disable=SC2086
  compose_config --quiet $dev_files
  # shellcheck disable=SC2086
  assert_service_set "dev + infra" "app db mailpit minio redis" $dev_files
  # shellcheck disable=SC2086
  assert_service_set \
    "dev + infra provision" \
    "app db mailpit minio minio-provision redis" \
    --profile provision $dev_files
  # shellcheck disable=SC2086
  assert_profile_set "dev + infra" "provision" $dev_files
  # shellcheck disable=SC2086
  assert_db_port "dev default DB port" "" "9915" "db" $dev_files
  # shellcheck disable=SC2086
  assert_db_port "dev custom DB port" "13306" "13306" "db" $dev_files

  # Development storage must remain independent of production storage.
  # shellcheck disable=SC2086
  compose_config --format=json $dev_files | python3 -c '
import json
import sys

config = json.load(sys.stdin)
services = config["services"]
assert services["redis"]["volumes"][0]["source"] == "dev-redis-data"
data = services["minio"]["volumes"][0]
assert data["type"] == "bind" and data["source"].endswith("/dev-minio-data")
'

  # A custom MinIO port also changes the default client URL.
  # shellcheck disable=SC2086
  MINIO_API_PORT=19000 CLIENT_TO_S3_URL= compose_config --format=json $dev_files | python3 -c '
import json
import sys

services = json.load(sys.stdin)["services"]
assert services["app"]["environment"]["CLIENT_TO_S3_URL"] == "http://localhost:19000"
assert any(str(port["published"]) == "19000" and port["target"] == 9000 for port in services["minio"]["ports"])
'
  # shellcheck disable=SC2086
  MINIO_API_PORT=19000 CLIENT_TO_S3_URL=https://storage.example.invalid compose_config --format=json $dev_files | python3 -c '
import json
import sys

services = json.load(sys.stdin)["services"]
assert services["app"]["environment"]["CLIENT_TO_S3_URL"] == "https://storage.example.invalid"
'

  # shellcheck disable=SC2086
  mailpit_service=$(compose_dev_service_json mailpit $dev_files)
  printf '%s\n' "$mailpit_service" | python3 -c '
import json
import sys

config = json.load(sys.stdin)
mailpit = config.get("services", {}).get("mailpit", config.get("mailpit", config))
assert mailpit["image"] == "axllent/mailpit:v1.31.4"
ports = {(item["target"], item["published"], item["host_ip"]) for item in mailpit["ports"]}
assert (1025, "11025", "127.0.0.1") in ports
assert (8025, "18025", "127.0.0.1") in ports
'

  # shellcheck disable=SC2086
  dev_app_service=$(compose_dev_service_json app $dev_files)
  printf '%s\n' "$dev_app_service" | python3 -c '
import json
import sys

config = json.load(sys.stdin)
app = config.get("services", {}).get("app", config.get("app", config))
environment = app["environment"]
assert "mailpit" in app["depends_on"]
assert environment["MAILPIT_API_URL"] == "http://mailpit:8025/api/v1/send"
'

  # shellcheck disable=SC2086
  compose_config --quiet $prod_files
  # shellcheck disable=SC2086
  assert_service_set "prod" "app minio prod-db redis" $prod_files
  # shellcheck disable=SC2086
  assert_no_profiles "prod" $prod_files
  # shellcheck disable=SC2086
  compose_config --format=json $prod_files | python3 -c '
import json
import sys
from pathlib import Path

config = json.load(sys.stdin)
assert config["name"] == "pikume-prod"
assert set(config["networks"]) == {"default"}
services = config["services"]
assert all(set(service["networks"]) == {"default"} for service in services.values())
app = services["app"]
assert app["image"].startswith("example.invalid/piku-back@sha256:")
for service, image in (("prod-db", "mysql:8.0"), ("redis", "redis:latest"), ("minio", "minio/minio:latest")):
    assert services[service]["image"] == image
assert app["environment"]["JAVA_TOOL_OPTIONS"] == "-Duser.timezone=Asia/Seoul -XX:-UseBASE64Intrinsics"
assert app["environment"]["PROD_DB_URL"] == "jdbc:mysql://prod-db:3306/piku_prod"
assert "SPRING_FLYWAY_ENABLED" not in app["environment"]
assert app["environment"]["REDIS_URL"] == "redis://redis:6379"
assert app["environment"]["SERVER_TO_S3_URL"] == "http://minio:9000"
assert "healthcheck" in app
for service, source, target in (("prod-db", "mysql-data", "/var/lib/mysql"), ("redis", "redis-data", "/data")):
    mount = services[service]["volumes"][0]
    assert mount["type"] == "volume" and mount["source"] == source and mount["target"] == target
for name, volume in (("mysql-data", "piku-back_piku-data"), ("redis-data", "piku-back_redis-data")):
    assert config["volumes"][name]["external"] is True
    assert config["volumes"][name]["name"] == volume
data = services["minio"]["volumes"][0]
assert data["type"] == "bind" and data["source"] == str(Path(sys.argv[1]) / "minio-data")
assert data["target"] == "/data" and not data.get("bind", {}).get("create_host_path", False)
firebase = next(volume for volume in app["volumes"] if volume["target"] == "/app/firebase-credentials.json")
assert firebase["type"] == "bind" and firebase["source"] == str(Path(sys.argv[1]) / "validation-credentials.json")
assert firebase["read_only"] is True and not firebase.get("bind", {}).get("create_host_path", False)
assert app["environment"]["GOOGLE_APPLICATION_CREDENTIALS"] == "/app/firebase-credentials.json"
assert "MYSQL_ROOT_PASSWORD" not in services["prod-db"]["environment"]
assert "PROD_DB_USERNAME" not in app["environment"]
assert "JWT_KEY" not in app["environment"]
assert "GEMINI_API_KEY" not in app["environment"]
assert any(p["host_ip"] == "127.0.0.1" and str(p["published"]) == "9000" for p in services["minio"]["ports"])
' "$REPOSITORY_ROOT"

  # 앱 설정은 표준 입력의 추가 설정으로만 전달하며 특수문자를 보존한다.
  python3 -c 'import json; value = "한글 " + chr(36)*2 + "value " + chr(34) + "quoted" + chr(34) + chr(10) + "next"; print(json.dumps({"services":{"app":{"environment":{"NEW_APP_SETTING":value,"GEMINI_API_KEY":"fixture-gemini"}}}}, ensure_ascii=False))' |
    compose_config --format=json $prod_files -f - | python3 -c '
import json, sys
services = json.load(sys.stdin)["services"]
# Compose는 다시 읽을 수 있도록 달러 기호를 이중으로 출력한다.
expected = "한글 " + chr(36)*2 + "value " + chr(34) + "quoted" + chr(34) + chr(10) + "next"
assert services["app"]["environment"]["NEW_APP_SETTING"] == expected
assert services["app"]["environment"]["GEMINI_API_KEY"] == "fixture-gemini"
assert all(not {"NEW_APP_SETTING", "GEMINI_API_KEY"}.intersection(service.get("environment", {}))
           for name, service in services.items() if name != "app")
'

  assert_prod_server_port unset 8080
  assert_prod_server_port empty 8080
  assert_prod_server_port custom 18080

  rm -f "$env_file_reset"
  trap - EXIT HUP INT TERM
}

assert_rendered_target() {
  target=$1
  rendered_config=$(mktemp)
  trap 'rm -f "$rendered_config"' EXIT HUP INT TERM

  MONITORING_TARGET="$target" \
    PROMETHEUS_CONFIG_TEMPLATE=monitoring/prometheus/prometheus.yml \
    PROMETHEUS_CONFIG_OUTPUT="$rendered_config" \
    PROMETHEUS_BIN=/usr/bin/true \
    /bin/sh monitoring/prometheus/render-config.sh

  if ! grep -F -- "$target" "$rendered_config" >/dev/null; then
    printf 'rendered Prometheus config does not contain target: %s\n' "$target" >&2
    exit 1
  fi

  if grep -F -- "__MONITORING_TARGET__" "$rendered_config" >/dev/null; then
    printf 'rendered Prometheus config still contains the target placeholder\n' >&2
    exit 1
  fi

  rm -f "$rendered_config"
  trap - EXIT HUP INT TERM
}

validate_monitor() {
  monitor_files="-f docker-compose.monitor.yml"

  # shellcheck disable=SC2086
  compose_config --quiet $monitor_files
  # shellcheck disable=SC2086
  assert_service_set "monitor" "grafana prometheus" $monitor_files
  # shellcheck disable=SC2086
  assert_no_profiles "monitor" $monitor_files

  # shellcheck disable=SC2086
  networks=$(compose_config --networks $monitor_files | normalize_lines)
  if [ "$networks" != "default" ]; then
    printf 'monitor must use only its default network: %s\n' "$networks" >&2
    exit 1
  fi

  assert_rendered_target "host.docker.internal:8080"
  assert_rendered_target "192.168.0.10:18080"
}

assert_compose_runner_command() {
  label=$1
  expected=$2
  shift 2

  : > "$compose_runner_output"
  PATH="$compose_runner_bin_dir:$PATH" \
    COMPOSE_RUNNER_OUTPUT="$compose_runner_output" \
    COMPOSE_RUNNER_MINIO_ID="${compose_runner_minio_id:-}" \
    scripts/compose.sh "$@"

  actual=$(cat "$compose_runner_output")
  if [ "$actual" != "$expected" ]; then
    printf '%s command mismatch\nexpected: %s\nactual:   %s\n' \
      "$label" "$expected" "$actual" >&2
    exit 1
  fi
}

assert_compose_runner_failure() {
  label=$1
  expected_message=$2
  shift 2

  if PATH="$compose_runner_bin_dir:$PATH" \
    COMPOSE_RUNNER_OUTPUT="$compose_runner_output" \
    scripts/compose.sh "$@" > /dev/null 2> "$compose_runner_error"; then
    printf '%s must fail\n' "$label" >&2
    exit 1
  fi

  if ! grep -F "$expected_message" "$compose_runner_error" > /dev/null; then
    printf '%s error mismatch: expected message containing %s\n' \
      "$label" "$expected_message" >&2
    exit 1
  fi
}

validate_compose_runner() {
  compose_runner_temp_dir=$(mktemp -d)
  compose_runner_bin_dir="$compose_runner_temp_dir/bin"
  compose_runner_output="$compose_runner_temp_dir/output"
  compose_runner_error="$compose_runner_temp_dir/error"
  mkdir "$compose_runner_bin_dir"
  trap 'rm -rf "$compose_runner_temp_dir"' EXIT HUP INT TERM

  cat > "$compose_runner_bin_dir/docker" <<'EOF'
#!/bin/sh
printf '%s\n' "$*" >> "$COMPOSE_RUNNER_OUTPUT"

case "$*" in
  *" ps -a -q minio")
    if [ -n "${COMPOSE_RUNNER_MINIO_ID:-}" ]; then
      printf '%s\n' "$COMPOSE_RUNNER_MINIO_ID"
    fi
    ;;
esac
EOF
  chmod +x "$compose_runner_bin_dir/docker"

  compose_runner_minio_id=
  assert_compose_runner_command \
    "dev first up" \
    "compose -f docker-compose.dev.yml -f docker-compose.infra.yml ps -a -q minio
compose -f docker-compose.dev.yml -f docker-compose.infra.yml up -d minio
compose -f docker-compose.dev.yml -f docker-compose.infra.yml --profile provision run --rm -T --interactive=false minio-provision
compose -f docker-compose.dev.yml -f docker-compose.infra.yml up -d --build" \
    dev up
  assert_compose_runner_command \
    "prod ps" \
    "compose --env-file scripts/windows/compose-variables.txt -f docker-compose.prod.yml ps" \
    prod ps
  assert_compose_runner_command \
    "prod logs" \
    "compose --env-file scripts/windows/compose-variables.txt -f docker-compose.prod.yml logs -f app" \
    prod logs app
  assert_compose_runner_failure \
    "prod up" \
    "Production up is disabled" \
    prod up
  assert_compose_runner_failure \
    "prod down" \
    "Production down is disabled" \
    prod down
  assert_compose_runner_failure \
    "prod rebuild-app" \
    "Production rebuild-app is disabled" \
    prod rebuild-app
  assert_compose_runner_command \
    "monitor up" \
    "compose -f docker-compose.monitor.yml up -d" \
    monitor up
  assert_compose_runner_command \
    "dev ps" \
    "compose -f docker-compose.dev.yml -f docker-compose.infra.yml ps" \
    dev ps
  assert_compose_runner_command \
    "monitor logs" \
    "compose -f docker-compose.monitor.yml logs -f" \
    monitor logs
  assert_compose_runner_failure \
    "monitor rebuild-app" \
    "rebuild-app is only available for dev" \
    monitor rebuild-app
  assert_compose_runner_failure \
    "unknown environment" \
    "usage:" \
    staging up
  assert_compose_runner_failure \
    "unknown action" \
    "usage:" \
    dev start
  rm -rf "$compose_runner_temp_dir"
  trap - EXIT HUP INT TERM
}

case "${1:-all}" in
  core)
    validate_core
    ;;
  monitor)
    validate_monitor
    ;;
  all)
    validate_core
    validate_monitor
    validate_compose_runner
    ;;
  *)
    printf 'usage: %s [core|monitor|all]\n' "$0" >&2
    exit 2
    ;;
esac

printf 'Docker Compose validation passed (%s)\n' "${1:-all}"
