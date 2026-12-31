package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;

class UserSessionServiceTest {
	private final AuthenticationTokenPort tokens = mock(AuthenticationTokenPort.class);
	private final RefreshSessionPort sessions = mock(RefreshSessionPort.class);
	private final DevicePushTokenCleanupService pushCleanup = mock(DevicePushTokenCleanupService.class);
	private final UserSessionService service = new UserSessionService(tokens, sessions, pushCleanup);

	@Test
	@DisplayName("회전한 토큰과 계열 잔여 수명을 반환한다")
	void rotatesSession() {
		given(tokens.generateRefreshToken()).willReturn("next");
		given(sessions.rotate("old", "next")).willReturn(Optional.of(new RefreshSessionPort.Rotation("user-1", 42)));
		given(tokens.generateAccessToken("user-1")).willReturn("access");
		given(tokens.accessTokenExpiresInSeconds()).willReturn(1800L);

		var result = service.reissueSession("old");

		assertThat(result.accessToken()).isEqualTo("access");
		assertThat(result.refreshToken()).isEqualTo("next");
		assertThat(result.refreshTokenExpiresIn()).isEqualTo(42);
	}

	@Test
	@DisplayName("무효 토큰은 Access Token을 발급하지 않는다")
	void rejectsInvalidRefreshToken() {
		given(tokens.generateRefreshToken()).willReturn("next");

		assertThat(service.reissueSession("invalid")).isNull();
		then(tokens).should(never()).generateAccessToken(anyString());
	}

	@Test
	@DisplayName("모바일 로그아웃은 일치하는 계열의 푸시 연결을 해제한다")
	void revokesMatchingDevicePushToken() {
		given(sessions.revokeByToken("old", "device-a")).willReturn(Optional.of(new RefreshSessionPort.RevokedSession("user-1", "device-a")));

		service.logoutWithRefreshToken("old", "device-a");

		then(pushCleanup).should().clean("user-1", "device-a");
	}

	@Test
	@DisplayName("기기 헤더가 없는 앱 로그아웃은 저장된 기기의 푸시 연결을 해제한다")
	void revokesDeviceFromSessionWhenHeaderIsMissing() {
		given(sessions.revokeByToken("old", null)).willReturn(Optional.of(
				new RefreshSessionPort.RevokedSession("user-1", "device-a")));

		service.logoutWithRefreshToken("old", null);

		then(pushCleanup).should().clean("user-1", "device-a");
	}

	@Test
	@DisplayName("푸시 정리가 실패해도 로그아웃을 완료한다")
	void toleratesPushCleanupFailure() {
		doThrow(new IllegalStateException()).when(pushCleanup).clean("user-1", "device-a");

		service.logout("user-1", "device-a");

		then(sessions).should().revokeDevice("user-1", "device-a");
	}

	@Test
	@DisplayName("기기가 불일치하면 푸시 연결을 유지한다")
	void preservesOtherDevicePushToken() {
		service.logoutWithRefreshToken("old", "device-b");

		verifyNoInteractions(pushCleanup);
	}
}
