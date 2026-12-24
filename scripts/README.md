# 스크립트 목록

## Compose

- [compose.sh](compose.sh) — 개발·모니터링 서비스와 운영 상태·로그 조회를 지원한다.
- [validate-docker-compose.sh](validate-docker-compose.sh) — 네트워크·볼륨·포트와 실행 명령을 검증한다.

## 릴리스

- [release.py](release/release.py) — 태그·커밋 이력을 확인하고 deployment.json을 생성한다.
- [build-migrate.sh](release/build-migrate.sh) — 실행 JAR의 Flyway 라이브러리로 일회성 실행기를 컴파일한다.
- [Migrate.java](release/Migrate.java) — 기존 DB 환경변수와 JAR의 SQL로 Flyway를 실행한다.
- [migrate.sh](release/migrate.sh) — 실행 결과를 종료 코드로 전달하고 상세 출력을 차단한다.
- [verify_jar.py](release/verify_jar.py) — 실행 JAR에서 인증 파일 이름을 탐지한다.
- [smoke.sh](release/smoke.sh) — 임시 서비스에서 Flyway 실행과 앱의 준비·상태 응답을 검사한다.

### 테스트

- [test_history.py](release/test_history.py) — 변경된 태그와 갈라진 커밋의 거부 여부를 검증한다.
- [test_release.py](release/test_release.py) — 버전 비교와 마이그레이션·명세 오류 거부를 검증한다.
- [test_verify_jar.py](release/test_verify_jar.py) — 인증 파일 거부와 일반 파일 통과를 검증한다.

## Windows 배포

- [Deploy.ps1](windows/Deploy.ps1) — 요청한 배포·복구 작업을 실행한다.
- [Deploy.Common.ps1](windows/Deploy.Common.ps1) — 이미지와 DB 이력·스키마 및 Redis·MinIO 상태를 검사한다.
- [Deploy.Run.ps1](windows/Deploy.Run.ps1) — 앱 교체를 실행하고 Flyway 실패 시에만 이전 앱을 재시작한다.
- [Register-DeployTask.ps1](windows/Register-DeployTask.ps1) — 중복 실행을 막는 배포 작업을 등록한다.
- [Deploy.Tests.ps1](windows/tests/Deploy.Tests.ps1) — 새 SQL 적용, Flyway 실패 시 복구와 그 밖의 자동 복구 차단을 검증한다.
- 보조 파일 [compose-variables.txt](windows/compose-variables.txt) — Compose가 기본 환경 파일을 자동으로 읽지 않도록 지정하는 빈 파일이다.

## 문서 검사

- [docs-lint.sh](docs-lint.sh) — 문서 구조와 색인 규칙을 검사한다.
