# 스크립트 목록

## Compose

- [compose.sh](compose.sh) — 개발·모니터링 서비스와 운영 상태·로그 조회를 지원한다.
- [validate-docker-compose.sh](validate-docker-compose.sh) — 네트워크·볼륨·포트와 실행 명령을 검증한다.

## 릴리스

- [release.py](release/release.py) — 수동 발행 버전과 태그·커밋 이력을 확인하고 deployment.json을 생성한다.
- [smoke.sh](release/smoke.sh) — 이미지의 앱 상태가 정상인지 확인한다.

### 테스트

- [test_release.py](release/test_release.py) — 버전 비교와 배포 명세 및 릴리스 이력을 검증한다.

## Windows 배포

- [Deploy.ps1](windows/Deploy.ps1) — 정식 이미지로 앱을 배포하고 상태를 확인한다.
- [Deploy.Common.ps1](windows/Deploy.Common.ps1) — 앱 설정을 검증하고 메모리에서 Compose에 전달하며 이미지·인프라 상태를 확인한다.
- [Deploy.Tests.ps1](windows/tests/Deploy.Tests.ps1) — 앱 교체와 실패 시 종료 동작을 검증한다.
- 보조 파일 [compose-variables.txt](windows/compose-variables.txt) — Compose가 기본 환경 파일을 자동으로 읽지 않도록 지정하는 빈 파일이다.

## 문서 검사

- [docs-lint.sh](docs-lint.sh) — 문서 구조와 색인 규칙을 검사한다.
