# 회원 동의 이력 배포와 복구

- Status: Active
- Audience: Engineers, Operators
- Source of Truth: Yes
- Last Reviewed: 2026-12-31

## 적용 조건

이 절차는 이메일 가입 동의 필수 검증과 `user_agreements` 백필의 전환에 적용한다. 구버전 서버는 동의 없이 회원을 만들 수 있다. 가입 차단과 구·신 서버의 DB 동시 사용 방지가 확인되지 않으면 전환을 시작하지 않는다.

V15.1은 원본과 체크섬을 유지한다. V15까지 적용된 DB에는 PIK-64를 단독 배포해 V15.1을 적용할 수 있다. 이후에도 적용한 마이그레이션 원본을 포함한다. PIK-76 등 후속 변경을 통합할 때는 실제 배포본과 DB의 적용 이력을 대조하고 미적용 마이그레이션 버전을 담당 이슈에서 조율한다. 이미 적용한 버전보다 낮은 미적용 버전이 발견되면 배포를 중단한다. 적용 이력 변경과 순서 검증 우회는 하지 않는다.

웹과 모바일에서 두 동의값을 실제로 전송하는지 확인한다. 구버전 앱과 기존 웹 세션의 전환 방안이 확인되지 않으면 배포를 보류한다. 서버는 누락된 동의를 채우지 않는다. PIK-74 통합 시에는 웹과 모바일 가입 경로의 미동의 거절 및 두 이력 저장을 다시 확인한다.

## 점검 시간 절차

1. 배포본의 마이그레이션 목록과 DB의 Flyway 이력을 대조한다. PIK-76이 통합되거나 세션 스키마가 전환된 환경에서는 세션 스키마와 코드가 일치하는지 확인한다. 이 경우 세션 전환 SQL만 먼저 실행하면 구버전의 `refresh_tokens` 접근이 실패한다.
2. 외부 가입 요청을 차단하고 차단이 실제 적용됐는지 확인한다. 처리 중인 가입 요청을 배출하고 모든 구버전 인스턴스와 가입 쓰기를 수행하는 작업을 중지한다. 라우팅 차단을 확인할 수 없으면 서비스 전체의 외부 쓰기를 중단한 상태로 유지한다. 구·신 서버가 전환 중인 DB를 동시에 사용하지 않도록 한다.
3. DB와 Flyway 이력을 백업하고 복구 가능 여부를 확인한다. 제한된 운영 권한의 MySQL 점검 세션에서 아래 이력을 확인한다. 출력과 백업은 접근을 제한해 보관한다.

   ```sql
   SELECT installed_rank, version, script, checksum, success
   FROM flyway_schema_history ORDER BY installed_rank;
   ```

4. V15.1 최초 적용 전에 같은 MySQL 세션에서 `SOURCE scripts/agreements/capture-users.sql`을 실행한다. 이 임시 테이블은 연결이 끊기면 사라진다. 기존 이력 테이블이 이미 있다면 이 시점에 `capture-history.sql`도 실행해 최초 시각을 보존한다. 최초 적용 때는 테이블 생성 뒤에 이력을 캡처한다. 점검 세션과 제한된 증빙을 유지할 수 없으면 전환을 중단한다. 세션이 끊기면 자동으로 새 스냅샷을 만들지 않는다. 최초 스냅샷의 사용자 ID·시각과 이력의 키·시각을 제한된 암호화 증빙에 보관하고, 복구 시 검증된 증빙으로만 점검 테이블을 재구성한다.
5. 구버전이 모두 중지된 상태에서 대상 배포본을 기동해 Flyway를 적용한다. 가입 차단은 유지한다. 처음 적용했다면 같은 점검 세션에서 `SOURCE scripts/agreements/verify-backfill.sql`을 실행한다. 결과가 0행이어야 한다. 최초 적용 뒤 `SOURCE scripts/agreements/capture-history.sql`을 실행한다.
6. `SOURCE scripts/agreements/verify-history.sql`의 결과가 0행인지 확인한다. `SOURCE scripts/agreements/history-counts.sql`에서 captured_rows, preserved_keys, preserved_timestamps가 같아야 한다. 최초 캡처 직후에는 current_rows도 같아야 한다. 이후 신규 이력이 추가되면 current_rows의 증가와 가입 건수를 대조한다. 최초 스냅샷에 있던 생성일 없는 회원과 현재 탈퇴 회원은 누락 검사에서 제외된다. 이후 생성일 없이 생긴 회원도 탐지한다.
7. 외부 가입 요청은 계속 차단하고, 일반 외부 네트워크에서 가입 요청이 점검 응답으로 거절되는지 확인한다. 차단 규칙과 응답, 구버전 인스턴스 중지 상태를 기록한다. 통제된 점검 경로에서 유효한 이메일 인증으로 동의 누락·거절 요청이 400 Problem Details와 해당 fieldErrors를 반환하고 회원을 생성하지 않는지 확인한다. 동일 인증으로 두 동의를 보내 201을 받은 뒤 해당 회원의 TERMS·PRIVACY 버전과 같은 서버 UTC 시각이 두 행에 저장됐는지 확인한다. 점검 경로와 인증 정보는 외부에 공개하지 않는다.
8. 통제된 점검 가입이 끝나면 쓰기를 다시 배출한다. `SOURCE scripts/agreements/capture-restart-history.sql`을 한 번 실행해 점검 가입을 포함한 전체 이력과 최초 시각을 캡처한다. `SOURCE scripts/agreements/restart-counts.sql`의 네 건수가 같음을 기록한다. 서버 재기동 뒤 `SOURCE scripts/agreements/verify-restart-history.sql`과 `verify-history.sql`이 모두 0행이고 restart-counts의 네 건수가 같은지 확인한다. 점검 세션과 증빙을 잃으면 새로 캡처하지 않고 제한된 사전 증빙으로 대조한다.
9. 검증을 통과한 서버만 트래픽을 받도록 확인한 뒤 가입 차단을 해제한다. 확인 시각, 배포본, 차단·배출 확인과 점검 결과를 운영 기록에 남긴다. 점검 자료에 비밀번호, 토큰이나 사용자 이메일을 넣지 않는다.

## 롤백과 재개

* 장애가 발생하면 가입을 즉시 차단하고 진행 중 요청을 배출한다. 동의 테이블이나 Flyway 이력을 삭제하지 않고, 이미 수집한 동의 시각을 덮어쓰지 않는다.
* 대상 DB의 현재 스키마와 호환되는 복구본만 기동한다. PIK-76이 통합되거나 세션 스키마가 전환된 환경에서는 세션 호환성도 확인한다. 가입 검증·저장이 없는 구버전은 가입 차단을 유지한 상태에서만 사용할 수 있다. 차단을 보장할 수 없거나 호환 복구본이 없으면 점검 상태에서 수정본을 준비한다.
* 복구본을 기동하기 전에 유지한 점검 세션에서 `verify-history.sql`과 `history-counts.sql`로 기존 이력의 보존을 확인한다. 재기동 전 캡처가 있다면 `SOURCE scripts/agreements/verify-restart-history.sql`도 0행이어야 한다. `SOURCE scripts/agreements/restart-counts.sql`의 captured_rows, preserved_keys, preserved_timestamps가 재기동 당시 기록과 일치하는지 확인한다. current_rows 증가는 그 뒤 정상 가입으로 추가된 이력과 별도로 대조한다. 보관된 기준과 다르거나 필요한 증빙이 없으면 중단하고 조사한다. 기존 기준을 새 캡처로 대체하지 않는다.
* 기존 점검을 통과한 뒤 `SOURCE scripts/agreements/capture-rollback-history.sql`을 한 번 실행해 재개 이후 수집된 이력까지 포함한 복구 직전 상태를 캡처하고 제한된 증빙을 보관한다. `SOURCE scripts/agreements/rollback-counts.sql`의 네 건수를 기록한다.
* 복구본 기동 후 같은 세션에서 `SOURCE scripts/agreements/verify-rollback-history.sql`과 `SOURCE scripts/agreements/verify-history.sql`이 모두 0행인지 확인한다. 재기동 전 캡처가 있다면 `verify-restart-history.sql`과 `restart-counts.sql`의 앞 세 건수도 기존 기준과 다시 대조한다. `rollback-counts.sql`의 네 건수는 복구 전 기록과 같아야 한다. 세션을 잃으면 자동 재캡처하지 않는다. 제한된 사전 증빙으로 점검 테이블을 복구해 대조할 때까지 차단을 유지한다. 신뢰할 증빙이 없으면 복구를 중단하고 DB 백업·변경 이력을 조사한다. 누락을 발견하면 가입 차단을 유지하고 원인을 조사한다. 사후에 동의를 추정해 채우지 않는다.
* 재개는 호환 서버 단독 기동, 기존 재기동·롤백 이력 보존과 누락 점검, 신규 가입의 검증 및 원자적 저장 확인을 모두 통과한 뒤에만 한다. 점검 가입으로 늘어난 이력도 별도로 대조한다. 백업 복구로 새로 수집한 이력이 유실될 수 있으므로 자동으로 과거 DB를 복원하지 않는다.
