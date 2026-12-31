# 사용자 인증 세션 연동

- Status: Active
- Audience: Frontend, Mobile, Backend Engineers
- Source of Truth: Yes
- Last Reviewed: 2026-12-27

## 로그인과 갱신

기존 이메일 로그인 URL과 응답 형식을 유지한다. 로그인 요청에는 기기별로 안정적인 `Device-Id` 헤더가 필요하다. 같은 계정과 기기의 재로그인은 이전 계열을 폐기한다. 계열은 최초 로그인부터 7일 후 만료되며 갱신으로 연장되지 않는다.

웹은 `POST /api/auth/reissue`에 `rn` 쿠키를 보낸다. 성공 응답의 Authorization 헤더에는 30분 Access JWT가, Set-Cookie에는 새 `rn`이 담긴다. 쿠키는 HttpOnly, Secure, SameSite=Lax, Path=/이며 Max-Age는 계열의 남은 초다. 응답 본문에는 토큰이 없다.

모바일은 `POST /api/mobile/auth/reissue`에 JSON `refreshToken`을 보낸다. 성공 응답의 `tokens`에는 `tokenType`, `accessToken`, `refreshToken`, `accessTokenExpiresIn`, `refreshTokenExpiresIn`이 담긴다. 수명 단위는 초다.

갱신 토큰은 한 번만 사용할 수 있다. 사용한 토큰을 다시 보내면 같은 계열이 폐기된다. 무효·만료·폐기·재사용·구형 JWT는 401 Problem Details로 응답하며 웹은 쿠키를 만료시킨다. 일시적인 서버 오류는 인증 거절과 구분한다. 갱신 응답을 잃으면 이전 토큰을 자동 재전송하지 않는다. 이후 인증 거절 시 다시 로그인한다.

## 로그아웃과 전환

기존 로그아웃 URL은 해당 기기의 세션과 푸시 연결을 정리한다. 모바일은 갱신 경합으로 이미 소비된 토큰을 보내도 해당 활성 계열만 폐기한다. Device-Id 헤더가 없으면 토큰에 연결된 기기를 사용한다. 헤더가 있으면 저장된 기기와 일치해야 한다. 폐기되거나 만료된 계열의 토큰도 이력이 남아 있으면 푸시 정리를 요청한다. 정리 시 같은 기기의 활성 계열을 다시 확인하므로 지연 로그아웃은 후속 로그인 계열과 푸시 연결에 영향을 주지 않는다. 푸시 정리 실패는 로그아웃에 영향을 주지 않는다. 다른 기기는 유지한다.

새 클라이언트를 먼저 준비하고 구 서버와 신 서버가 같은 DB를 동시에 사용하지 않도록 전환한다. 마이그레이션은 기존 갱신 토큰 저장소를 폐기한다. 기존 사용자는 다음 갱신 시 다시 로그인해야 한다. 롤백할 때 이전 토큰을 복원하지 않는다.
