# 스크립트 목록

## Compose

- [compose.sh](compose.sh) — 개발·모니터링 서비스를 지원한다.
- [validate-docker-compose.sh](validate-docker-compose.sh) — 네트워크·볼륨·포트와 실행 명령을 검증한다.

## 릴리스

- [release.py](release/release.py) — 수동 발행 버전과 태그·커밋 이력을 확인하고 deployment.json을 생성한다.
- [smoke.sh](release/smoke.sh) — 이미지의 앱 상태가 정상인지 확인한다.

### 테스트

- [test_release.py](release/test_release.py) — 버전 비교와 배포 명세 및 릴리스 이력을 검증한다.

## 문서 검사

- [docs-lint.sh](docs-lint.sh) — 문서 구조와 색인 규칙을 검사한다.
