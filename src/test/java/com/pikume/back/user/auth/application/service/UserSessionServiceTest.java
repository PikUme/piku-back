package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import com.pikume.back.user.auth.application.port.out.RevokeDevicePushTokenPort;
import com.pikume.back.user.auth.application.exception.RefreshSessionStoreUnavailableException;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.*;

class UserSessionServiceTest {
	private final AuthenticationTokenPort tokens = mock(AuthenticationTokenPort.class);
	private final RefreshSessionPort sessions = mock(RefreshSessionPort.class);
	private final RevokeDevicePushTokenPort push = mock(RevokeDevicePushTokenPort.class);
	private final QueryUserIdentityUseCase users = mock(QueryUserIdentityUseCase.class);
	private final UserSessionService service = new UserSessionService(tokens, sessions, push, users);

	@Test
	void rotatesOnlyForExistingUsers() {
		given(tokens.generateRefreshToken()).willReturn("next");
		given(sessions.rotate("old", "next")).willReturn(Optional.of(new RefreshSessionPort.Rotation("user", "sid", 42)));
		given(users.queryUserIdentityById("user")).willReturn(Optional.of(new UserIdentityView("user", "hash", "name", null)));
		given(tokens.generateAccessToken("user", "sid")).willReturn("access");
		given(tokens.accessTokenExpiresInSeconds()).willReturn(1800L);

		var result = service.reissueSession("old");

		assertThat(result.accessToken()).isEqualTo("access");
		assertThat(result.refreshToken()).isEqualTo("next");
		assertThat(result.refreshTokenExpiresIn()).isEqualTo(42);
	}

	@Test
	void deletedUserCannotReceiveTokens() {
		given(tokens.generateRefreshToken()).willReturn("next");
		given(sessions.rotate("old", "next")).willReturn(Optional.of(new RefreshSessionPort.Rotation("user", "sid", 42)));

		assertThat(service.reissueSession("old")).isNull();
		then(tokens).should(never()).generateAccessToken("user", "sid");
	}

	@Test
	void invalidTokenDoesNotIssueAccess() {
		given(tokens.generateRefreshToken()).willReturn("next");
		assertThat(service.reissueSession("invalid")).isNull();
		then(tokens).should(never()).generateAccessToken(any(), any());
	}

	@Test
	void cleanupFailureDoesNotUndoLogout() {
		given(sessions.revokeByToken("old", null)).willReturn(Optional.of(new RefreshSessionPort.RevokedSession("user", "phone")));
		given(push.findDevicePushRegistrations("user", "phone")).willReturn(List.of(1L));
		doThrow(new IllegalStateException()).when(push).revokeDevicePushRegistrations(List.of(1L));

		service.logoutWithRefreshToken("old", null);

		then(push).should().revokeDevicePushRegistrations(List.of(1L));
	}

	@Test
	void mismatchedTokenDoesNotCleanPush() {
		service.logoutWithRefreshToken("old", "other");
		verifyNoInteractions(push);
	}
	@Test
	void redisFailureDuringPushCleanupPropagatesAfterRevocation() {
		given(sessions.revokeByToken("old", "phone")).willReturn(Optional.of(new RefreshSessionPort.RevokedSession("user", "phone")));
		given(push.findDevicePushRegistrations("user", "phone")).willReturn(List.of(1L));
		doThrow(new RefreshSessionStoreUnavailableException()).when(sessions).hasActiveSession("user", "phone");

		org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.logoutWithRefreshToken("old", "phone"))
				.isInstanceOf(RefreshSessionStoreUnavailableException.class);
		then(sessions).should().revokeByToken("old", "phone");
		then(push).should(never()).revokeDevicePushRegistrations(anyList());
	}

	@Test
	void reloginSkipsPushRevocation() {
		given(sessions.revokeByToken("old", "phone")).willReturn(Optional.of(new RefreshSessionPort.RevokedSession("user", "phone")));
		given(push.findDevicePushRegistrations("user", "phone")).willReturn(List.of(1L));
		given(sessions.hasActiveSession("user", "phone")).willReturn(true);

		service.logoutWithRefreshToken("old", "phone");

		then(push).should(never()).revokeDevicePushRegistrations(anyList());
	}

}
