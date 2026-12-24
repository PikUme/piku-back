#!/usr/bin/env bash
# 릴리스 이미지의 Flyway 실행기와 앱을 임시 MySQL·Redis·MinIO에서 검증한다.
# 앱의 준비·상태 응답을 확인하고 임시 자원을 정리한다.

set -euo pipefail
image="${1:?Pass the image to test}"
prefix="piku-release-${RANDOM}-${RANDOM}"
temp="$(mktemp -d)"
network_id=
app_id=
db_id=
redis_id=
minio_id=
cleanup() {
  for container_id in "$app_id" "$db_id" "$redis_id" "$minio_id"; do
    if [[ -n "$container_id" ]]; then
      docker rm -fv "$container_id" >/dev/null 2>&1 || true
    fi
  done
  if [[ -n "$network_id" ]]; then
    docker network rm "$network_id" >/dev/null 2>&1 || true
  fi
  rm -rf "$temp"
}
trap cleanup EXIT
# All containers, storage and credentials are temporary and local to this run.
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$temp/key.pem" 2>/dev/null
python3 - "$temp" <<'PY'
import json
from pathlib import Path
import sys
directory = Path(sys.argv[1])
(directory / "firebase.json").write_text(json.dumps({
    "type": "service_account", "project_id": "fixture-project",
    "private_key_id": "fixture", "private_key": (directory / "key.pem").read_text(),
    "client_email": "fixture@fixture-project.iam.gserviceaccount.com",
    "client_id": "123456789", "token_uri": "https://oauth2.googleapis.com/token"
}))
PY
network_id="$(docker network create --internal "$prefix")"
db_id="$(docker run -d --name "$prefix-db" --network "$prefix" --network-alias db \
  -e MYSQL_ROOT_PASSWORD=fixturepass -e MYSQL_DATABASE=piku_prod mysql:8.0)"
redis_id="$(docker run -d --name "$prefix-redis" --network "$prefix" --network-alias redis redis:7)"
minio_id="$(docker run -d --name "$prefix-minio" --network "$prefix" --network-alias minio \
  -e MINIO_ROOT_USER=fixtureuser -e MINIO_ROOT_PASSWORD=fixturepass \
  --entrypoint minio docker.io/bitnamilegacy/minio@sha256:451fe6858cb770cc9d0e77ba811ce287420f781c7c1b806a386f6896471a349c server /tmp/fixture-data)"
ready=false
for _ in $(seq 1 90); do
  if docker exec "$prefix-db" mysqladmin ping -h 127.0.0.1 -pfixturepass --silent >/dev/null 2>&1 &&
     docker exec "$prefix-redis" redis-cli ping | grep -q PONG &&
     docker exec "$prefix-minio" curl -fsS http://127.0.0.1:9000/minio/health/ready >/dev/null 2>&1; then
    ready=true
    break
  fi
  sleep 2
done
"$ready" || { echo "Fixture services did not become ready" >&2; exit 1; }
docker exec "$prefix-minio" mc --config-dir /tmp/mc alias set fixture http://127.0.0.1:9000 fixtureuser fixturepass >/dev/null
docker exec "$prefix-minio" mc --config-dir /tmp/mc mb fixture/piku >/dev/null
# 같은 이미지의 일회성 실행기로 SQL을 적용하고 재실행도 확인한다.
migrate() {
  docker run --rm --pull never --network "$prefix" --entrypoint /app/migrate \
    -e PROD_DB_URL='jdbc:mysql://db:3306/piku_prod' -e PROD_DB_USERNAME=root \
    -e "PROD_DB_PASSWORD=$1" "$image"
}
migrate fixturepass
migrate fixturepass

if migrate wrong-fixture-password; then
  echo "Flyway accepted an invalid connection" >&2
  exit 1
else
  status=$?
  test "$status" -eq 42
fi
if docker run --rm --pull never --network "$prefix" --entrypoint /app/migrate "$image"; then
  echo "Flyway accepted missing input" >&2
  exit 1
else
  status=$?
  test "$status" -eq 2
fi

app_id="$(docker run -d --name "$prefix-app" --network "$prefix" \
  -v "$temp/firebase.json:/app/firebase-credentials.json:ro" \
  -e PROFILE=prod -e PROD_DB_URL='jdbc:mysql://db:3306/piku_prod' \
  -e SPRING_FLYWAY_ENABLED=false \
  -e PROD_DB_USERNAME=root -e PROD_DB_PASSWORD=fixturepass \
  -e REDIS_URL=redis://redis:6379 -e SERVER_TO_S3_URL=http://minio:9000 \
  -e CLIENT_TO_S3_URL=http://localhost:9000 -e STORAGE_ACCESS_KEY=fixtureuser \
  -e STORAGE_SECRET_KEY=fixturepass -e GOOGLE_APPLICATION_CREDENTIALS=/app/firebase-credentials.json \
  -e DISCORD_WEBHOOK_URL=https://127.0.0.1:9443/test -e OUTBOUNDEMAIL_APIKEY=fixture -e MAIL_FROM_ADDRESS=fixture@example.com \
  -e FEEDBACK_RECIPIENT=fixture@example.com -e ADMIN_ALLOWED_ORIGINS=https://example.com \
  -e ADMIN_SESSION_COOKIE_NAME=__Secure-sid -e ADMIN_CSRF_COOKIE_NAME=__Secure-token \
  -e ADMIN_CSRF_HEADER_NAME=x-token -e ADMIN_CSRF_COOKIE_DOMAIN=example.com \
  -e "ADMIN_OTP_ENCRYPTION_KEY=$(openssl rand -base64 32)" -e "JWT_KEY=$(openssl rand -base64 48)" \
  -e MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED=true "$image")"
for _ in $(seq 1 120); do
  if docker exec "$prefix-app" curl -fsS http://127.0.0.1:8080/actuator/health/readiness 2>/dev/null |
     python3 -c 'import json,sys; sys.exit(0 if json.load(sys.stdin).get("status") == "UP" else 1)' 2>/dev/null; then
    docker exec "$prefix-app" curl -fsS http://127.0.0.1:8080/actuator/health |
      python3 -c 'import json,sys; sys.exit(0 if json.load(sys.stdin).get("status") == "UP" else 1)'
    echo "Production image is ready"
    exit 0
  fi
  if [[ "$(docker inspect "$prefix-app" --format '{{.State.Running}}')" != true ]]; then
    break
  fi
  sleep 2
done
docker logs "$prefix-app" >&2
echo "Production image did not become ready" >&2
exit 1
