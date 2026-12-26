#!/bin/sh
# 개발·모니터링 서비스를 시작하거나 종료할 때 실행한다.
# 운영 서비스는 상태와 로그만 조회하고 개발 앱은 다시 빌드한다.

set -eu

REPOSITORY_ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$REPOSITORY_ROOT"

usage() {
  cat >&2 <<'EOF'
usage: scripts/compose.sh <dev|prod|monitor> <up|down|rebuild-app|ps|logs> [options]
EOF
}

if [ "$#" -lt 2 ]; then
  usage
  exit 2
fi

environment=$1
action=$2
shift 2

case "$environment" in
  dev | prod | monitor)
    ;;
  *)
    usage
    exit 2
    ;;
esac

run_compose() {
  case "$environment" in
    dev)
      docker compose \
        -f docker-compose.dev.yml \
        -f docker-compose.infra.yml \
        "$@"
      ;;
    prod)
      case "${1:-}" in
        ps | logs)
          # 조회 전용 보간값은 Compose 자식 프로세스에만 전달한다.
          MYSQL_ROOT_PASSWORD=unused-compose-readonly \
            MINIO_ROOT_USER=unused-compose-readonly \
            MINIO_ROOT_PASSWORD=unused-compose-readonly \
            PROD_DB_USERNAME=unused-compose-readonly \
            PROD_DB_PASSWORD=unused-compose-readonly \
            STORAGE_ACCESS_KEY=unused-compose-readonly \
            STORAGE_SECRET_KEY=unused-compose-readonly \
            JWT_KEY=unused-compose-readonly \
            ADMIN_OTP_ENCRYPTION_KEY=unused-compose-readonly \
            DISCORD_WEBHOOK_URL=unused-compose-readonly \
            OUTBOUNDEMAIL_APIKEY=unused-compose-readonly \
            FIREBASE_CREDENTIALS_PATH=/unused-compose-readonly/firebase.json \
            APP_IMAGE="${APP_IMAGE:-example.invalid/piku-back@sha256:0000000000000000000000000000000000000000000000000000000000000000}" \
            docker compose --env-file scripts/windows/compose-variables.txt \
              -f docker-compose.prod.yml "$@"
          ;;
        *)
          printf 'Production operation is disabled in this helper.\n' >&2
          return 2
          ;;
      esac
      ;;
    monitor)
      docker compose \
        -f docker-compose.monitor.yml \
        "$@"
      ;;
  esac
}

case "$action" in
  up)
    if [ "$environment" = "prod" ]; then
      printf 'Production up is disabled in this helper.\n' >&2
      exit 2
    fi
    if [ "$environment" = "monitor" ]; then
      run_compose up -d "$@"
    else
      minio_container_id=$(run_compose ps -a -q minio)
      if [ -z "$minio_container_id" ]; then
        run_compose up -d minio
        run_compose \
          --profile provision \
          run --rm -T --interactive=false minio-provision
      fi
      run_compose up -d --build "$@"
    fi
    ;;
  down)
    if [ "$environment" = "prod" ]; then
      printf 'Production down is disabled in this helper.\n' >&2
      exit 2
    fi
    run_compose down "$@"
    ;;
  rebuild-app)
    if [ "$environment" = "monitor" ]; then
      printf 'rebuild-app is only available for dev\n' >&2
      exit 2
    fi
    if [ "$environment" = "prod" ]; then
      printf 'Production rebuild-app is disabled in this helper.\n' >&2
      exit 2
    fi
    run_compose up -d --build --no-deps "$@" app
    ;;
  ps)
    run_compose ps "$@"
    ;;
  logs)
    run_compose logs -f "$@"
    ;;
  *)
    usage
    exit 2
    ;;
esac
