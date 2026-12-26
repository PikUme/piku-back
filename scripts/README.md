# 스크립트 목록

## Compose

- [compose.sh](compose.sh) — 개발·모니터링 서비스와 운영 상태·로그 조회를 지원한다.
- [validate-docker-compose.sh](validate-docker-compose.sh) — 네트워크·볼륨·포트와 실행 명령을 검증한다.

## 릴리스

- [release.py](release/release.py) — 수동 발행 버전과 태그·커밋 이력을 확인하고 deployment.json을 생성한다.
- [verify_jar.py](release/verify_jar.py) — 실행 JAR에서 인증 파일 이름을 탐지한다.
- [smoke.sh](release/smoke.sh) — 앱의 Flyway 초기 적용과 재시작 시 상태를 검사한다.

### 테스트

- [test_history.py](release/test_history.py) — 변경된 태그와 갈라진 커밋의 거부 여부를 검증한다.
- [test_release.py](release/test_release.py) — 버전 비교와 배포 명세를 검증한다.
- [test_verify_jar.py](release/test_verify_jar.py) — 인증 파일 거부와 일반 파일 통과를 검증한다.

## Windows 배포

- [Deploy.ps1](windows/Deploy.ps1) — 정식 이미지로 앱을 배포하고 상태를 확인한다.
- [Deploy.Common.ps1](windows/Deploy.Common.ps1) — 배포에 필요한 이미지·앱 설정·인프라 상태 확인 함수를 제공한다.
- [Register-DeployTask.ps1](windows/Register-DeployTask.ps1) — 중복 실행을 막는 배포 작업을 등록한다.
- [Deploy.Tests.ps1](windows/tests/Deploy.Tests.ps1) — 앱 교체와 실패 시 종료 동작을 검증한다.
- 보조 파일 [compose-variables.txt](windows/compose-variables.txt) — Compose가 기본 환경 파일을 자동으로 읽지 않도록 지정하는 빈 파일이다.

## 문서 검사

- [docs-lint.sh](docs-lint.sh) — 문서 구조와 색인 규칙을 검사한다.
