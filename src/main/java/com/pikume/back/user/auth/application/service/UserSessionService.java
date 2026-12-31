package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.user.auth.application.dto.ReissueSessionResult;
import com.pikume.back.user.auth.application.exception.RefreshSessionStoreUnavailableException;
import com.pikume.back.user.auth.application.port.in.LogoutUseCase;
import com.pikume.back.user.auth.application.port.in.ReissueSessionUseCase;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
class UserSessionService implements ReissueSessionUseCase, LogoutUseCase {
	private final AuthenticationTokenPort authenticationTokenPort;
	private final RefreshSessionPort refreshSessionPort;
	private final DevicePushTokenCleanupService pushTokenCleanup;
	private final QueryUserIdentityUseCase users;

	@Override
	public ReissueSessionResult reissueSession(String refreshToken) {
		if (!StringUtils.hasText(refreshToken)) return null;
		String nextToken = authenticationTokenPort.generateRefreshToken();
		var rotation = refreshSessionPort.rotate(refreshToken, nextToken).orElse(null);
		if (rotation == null || users.queryUserIdentityById(rotation.userId()).isEmpty()) return null;
		return new ReissueSessionResult(authenticationTokenPort.generateAccessToken(rotation.userId(), rotation.sessionId()),
				nextToken, authenticationTokenPort.accessTokenExpiresInSeconds(), rotation.expiresInSeconds());
	}

	@Override
	public boolean logout(String userId, String sessionId, String deviceId, String refreshToken, boolean expired) {
		if (users.queryUserIdentityById(userId).isEmpty()) return false;
		var matched = refreshSessionPort.revokeWeb(userId, sessionId, deviceId, refreshToken, expired);
		if (!expired) matched.ifPresent(session -> cleanPushToken(session.userId(), session.deviceId()));
		return matched.isPresent();
	}

	@Override
	public void logoutWithRefreshToken(String refreshToken, String deviceId) {
		if (!StringUtils.hasText(refreshToken)) return;
		refreshSessionPort.revokeByToken(refreshToken, deviceId)
				.ifPresent(session -> cleanPushToken(session.userId(), session.deviceId()));
	}

	private void cleanPushToken(String userId, String deviceId) {
		try {
			pushTokenCleanup.clean(userId, deviceId);
		} catch (RefreshSessionStoreUnavailableException exception) {
			throw exception;
		} catch (RuntimeException exception) {
			log.warn("event=logout_push_cleanup outcome=failed errorType={}", exception.getClass().getSimpleName());
		}
	}
}
