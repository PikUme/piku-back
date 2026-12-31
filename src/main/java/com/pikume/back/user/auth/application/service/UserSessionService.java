package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.dto.ReissueSessionResult;
import com.pikume.back.user.auth.application.port.in.LogoutUseCase;
import com.pikume.back.user.auth.application.port.in.ReissueSessionUseCase;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
class UserSessionService implements ReissueSessionUseCase, LogoutUseCase {

	private final AuthenticationTokenPort authenticationTokenPort;
	private final RefreshSessionPort refreshSessionPort;
	private final DevicePushTokenCleanupService pushTokenCleanup;

	@Override
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public ReissueSessionResult reissueSession(String refreshToken) {
		if (!StringUtils.hasText(refreshToken)) return null;
		String nextToken = authenticationTokenPort.generateRefreshToken();
		var rotation = refreshSessionPort.rotate(refreshToken, nextToken).orElse(null);
		if (rotation == null) return null;
		return new ReissueSessionResult(authenticationTokenPort.generateAccessToken(rotation.userId()), nextToken,
				authenticationTokenPort.accessTokenExpiresInSeconds(), rotation.expiresInSeconds());
	}

	@Override
	public void logout(String userId, String deviceId) {
		if (!StringUtils.hasText(userId) || !StringUtils.hasText(deviceId)) return;
		refreshSessionPort.revokeDevice(userId, deviceId);
		cleanPushToken(userId, deviceId);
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
		} catch (RuntimeException exception) {
			log.warn("event=logout_push_cleanup outcome=failed errorType={}", exception.getClass().getSimpleName());
		}
	}
}
