#!/usr/bin/env bash
# 격리된 임시 서비스에서 운영 이미지의 기동 입력과 재시작을 검증한다.
# 임시 인증정보는 메모리와 표준 입력으로만 전달하고 결과에 출력하지 않는다.
set -euo pipefail
exec python3 - "$@" <<'PY'
import base64
import json
import secrets
import subprocess
import sys
import time

image = sys.argv[1] if len(sys.argv) == 2 else None
if not image:
    sys.exit("Pass the image to test")
prefix = "piku-input-" + secrets.token_hex(6)
network = prefix
db, redis, storage, app = [prefix + "-" + name for name in ("db", "redis", "storage", "app")]
containers = []
attached = None
stage = "fixture setup"

def run(args, data=None, timeout=180, required=True):
    result = subprocess.run(args, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    if required and result.returncode:
        raise RuntimeError()
    return result

def docker(*args, **kwargs):
    return run(["docker", *args], **kwargs)

def wait_until(test, seconds=180):
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        if test():
            return
        time.sleep(1)
    raise RuntimeError()

def running():
    result = docker("inspect", "--format", "{{.State.Running}}", app, required=False)
    if result.returncode != 0 or result.stdout.strip() != b"true":
        raise RuntimeError()

def status():
    running()
    result = docker("exec", app, "/app/runtime-input", "status", timeout=20, required=False)
    return result.stdout.decode("ascii", errors="replace") if result.returncode == 0 else "NOT_READY"

def send(data, command="send", required=True):
    return docker("exec", "-i", app, "/app/runtime-input", command, data=data, timeout=30, required=required)

def healthy():
    running()
    for path in ("/actuator/health", "/actuator/health/readiness"):
        response = docker("exec", app, "curl", "-fsS", "http://127.0.0.1:8080" + path, required=False)
        if response.returncode != 0:
            return False
        try:
            if json.loads(response.stdout).get("status") != "UP":
                return False
        except ValueError:
            return False
    return True

def probe(nonce):
    url = "http://127.0.0.1:8080/api/characters/fixed"
    ordinary = docker("exec", app, "curl", "-fsS", "-D", "-", url).stdout
    response = docker("exec", app, "curl", "-fsS", "-D", "-", url + "?deploymentProbe=" + nonce).stdout

    def parts(data):
        head, body = data.split(b"\r\n\r\n", 1)
        headers = {}
        for line in head.split(b"\r\n")[1:]:
            if b":" in line:
                name, value = line.split(b":", 1)
                headers[name.lower()] = value.strip()
        return headers, json.loads(body)

    normal_headers, normal_body = parts(ordinary)
    probe_headers, probe_body = parts(response)
    assert b"x-deployment-probe" not in normal_headers
    assert isinstance(normal_body, list) and probe_body == normal_body
    value = probe_headers[b"x-deployment-probe"]
    assert len(value) == 64 and all(c in b"0123456789abcdef" for c in value)
    assert b"no-store" in probe_headers[b"cache-control"].lower()
    return value

def encoded(values):
    return json.dumps(values, ensure_ascii=False, separators=(",", ":")).encode("utf-8")

def make_bucket(user, password):
    # 임시 별칭은 클라이언트 프로세스에서만 사용하고 설정 파일에 저장하지 않는다.
    command = ('IFS= read -r user; IFS= read -r password; '
               'export MC_HOST_fixture="http://$user:$password@127.0.0.1:9000"; '
               'exec mc --config-dir /tmp/runtime-mc mb --ignore-existing fixture/piku')
    return docker("exec", "-i", storage, "sh", "-c", command,
                  data=(user + "\n" + password + "\n").encode(), required=False).returncode == 0

try:
    stage = "network"
    docker("network", "create", "--internal", network)
    stage = "database fixture"
    docker("run", "-d", "--name", db, "--network", network, "--network-alias", "prod-db",
           "-e", "MYSQL_ALLOW_EMPTY_PASSWORD=yes", "-e", "MYSQL_DATABASE=piku_prod", "mysql:8.0")
    containers.append(db)
    stage = "redis fixture"
    docker("run", "-d", "--name", redis, "--network", network, "--network-alias", "redis", "redis:7")
    containers.append(redis)
    db_user, db_password = "app_" + secrets.token_hex(8), secrets.token_hex(24)
    storage_user, storage_password = "app_" + secrets.token_hex(8), secrets.token_hex(24)
    stage = "storage fixture"
    docker("create", "-i", "--name", storage, "--network", network, "--network-alias", "minio",
           "--entrypoint", "sh", "docker.io/bitnamilegacy/minio@sha256:451fe6858cb770cc9d0e77ba811ce287420f781c7c1b806a386f6896471a349c",
           "-c", 'IFS= read -r MINIO_ROOT_USER; IFS= read -r MINIO_ROOT_PASSWORD; export MINIO_ROOT_USER MINIO_ROOT_PASSWORD; exec minio server /tmp/fixture-data')
    containers.append(storage)
    attached = subprocess.Popen(["docker", "start", "-ai", storage], stdin=subprocess.PIPE,
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    attached.stdin.write((storage_user + "\n" + storage_password + "\n").encode())
    attached.stdin.close()
    stage = "database provisioning"
    wait_until(lambda: docker("exec", db, "mysqladmin", "ping", "-h", "127.0.0.1", "-uroot", "--silent", required=False).returncode == 0)
    sql = ("CREATE USER '" + db_user + "'@'%' IDENTIFIED BY '" + db_password + "';\n"
           "GRANT ALL PRIVILEGES ON piku_prod.* TO '" + db_user + "'@'%';\n")
    docker("exec", "-i", db, "mysql", "-uroot", data=sql.encode())
    stage = "storage provisioning"
    wait_until(lambda: make_bucket(storage_user, storage_password))
    private_key = run(["openssl", "genpkey", "-algorithm", "RSA", "-pkeyopt", "rsa_keygen_bits:2048"]).stdout.decode()
    account = json.dumps({"type": "service_account", "project_id": "fixture-project",
                          "private_key_id": "fixture-key", "private_key": private_key,
                          "client_email": "fixture@fixture-project.iam.gserviceaccount.com",
                          "client_id": "123456789", "token_uri": "https://oauth2.googleapis.com/token"})
    values = {"RUNTIME_REVISION": secrets.token_hex(32), "PROD_DB_USERNAME": db_user,
              "PROD_DB_PASSWORD": db_password, "STORAGE_ACCESS_KEY": storage_user,
              "STORAGE_SECRET_KEY": storage_password, "JWT_KEY": secrets.token_urlsafe(48),
              "ADMIN_OTP_ENCRYPTION_KEY": base64.b64encode(secrets.token_bytes(32)).decode(),
              "DISCORD_WEBHOOK_URL": "https://example.invalid/" + secrets.token_hex(16),
              "OUTBOUNDEMAIL_APIKEY": secrets.token_hex(24), "FIREBASE_CREDENTIALS_JSON": account,
              "GEMINI_API_KEY": "fixture " + secrets.token_hex(16) + chr(36) + "{literal}" + chr(92)}
    stage = "waiting"
    docker("run", "-d", "--platform", "linux/amd64", "--name", app, "--network", network,
           "-e", "PROFILE=prod", "-e", "PROD_DB_URL=jdbc:mysql://prod-db:3306/piku_prod",
           "-e", "REDIS_URL=redis://redis:6379", "-e", "SERVER_TO_S3_URL=http://minio:9000",
           "-e", "CLIENT_TO_S3_URL=http://localhost:9000", "-e", "STORAGE_BUCKET=piku",
           "-e", "MAIL_FROM_ADDRESS=fixture@example.invalid", "-e", "FEEDBACK_RECIPIENT=fixture@example.invalid",
           "-e", "ADMIN_ALLOWED_ORIGINS=https://example.invalid",
           "-e", "ADMIN_SESSION_COOKIE_NAME=__Secure-sid", "-e", "ADMIN_CSRF_COOKIE_NAME=__Secure-token",
           "-e", "ADMIN_CSRF_HEADER_NAME=x-token", "-e", "ADMIN_CSRF_COOKIE_DOMAIN=example.invalid",
           "-e", "MANAGEMENT_ENDPOINT_HEALTH_PROBES_ENABLED=true", image)
    containers.append(app)
    wait_until(lambda: status() == "WAITING", 60)
    stage = "invalid input"
    bad = dict(values, UNKNOWN="invalid")
    assert send(encoded(bad), required=False).returncode != 0
    assert status() == "WAITING"
    stage = "startup"
    send(encoded(values))
    wait_until(lambda: status() == values["RUNTIME_REVISION"], 60)
    assert send(encoded(values), required=False).returncode != 0
    wait_until(healthy, 240)
    stage = "deployment probe"
    nonce = secrets.token_hex(16)
    previous_probe = probe(nonce)
    stage = "database check"
    send(encoded(values), "check")
    denied = dict(values, PROD_DB_USERNAME="missing_" + secrets.token_hex(8))
    assert send(encoded(denied), "check", required=False).returncode != 0
    stage = "restart"
    docker("restart", app)
    wait_until(lambda: status() == "WAITING", 60)
    old_revision = values["RUNTIME_REVISION"]
    values["RUNTIME_REVISION"] = secrets.token_hex(32)
    assert values["RUNTIME_REVISION"] != old_revision
    send(encoded(values))
    wait_until(healthy, 240)
    assert status() == values["RUNTIME_REVISION"]
    stage = "restarted deployment probe"
    assert probe(nonce) != previous_probe
    stage = "disclosure checks"
    inspect = docker("inspect", app).stdout
    log_result = docker("logs", app)
    logs = log_result.stdout + log_result.stderr
    logs += docker("exec", app, "cat", "/app/logs/application.log").stdout
    for key, value in values.items():
        if key == "RUNTIME_REVISION":
            continue
        for candidate in (value, json.dumps(value, ensure_ascii=False)[1:-1]):
            assert candidate.encode() not in inspect
            assert candidate.encode() not in logs
    assert private_key.encode() not in logs
    print("Production runtime input smoke passed")
except Exception:
    sys.exit("Runtime smoke failed at " + stage)
finally:
    for name in reversed(containers):
        try:
            docker("rm", "-fv", name, required=False, timeout=30)
        except Exception:
            pass
    if attached:
        try:
            attached.wait(timeout=10)
        except Exception:
            attached.kill()
    try:
        docker("network", "rm", network, required=False, timeout=30)
    except Exception:
        pass
PY
