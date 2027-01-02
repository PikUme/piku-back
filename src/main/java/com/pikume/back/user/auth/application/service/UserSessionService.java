package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.user.auth.application.dto.ReissueSessionResult;
import com.pikume.back.user.auth.application.port.in.LogoutUseCase;
import com.pikume.back.user.auth.application.port.in.ReissueSessionUseCase;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import com.pikume.back.user.auth.application.port.out.RevokeDevicePushTokenPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.List;

@Slf4j
@Service
@RequiredArgsConstructor
class UserSessionService implements ReissueSessionUseCase, LogoutUseCase {
	private final AuthenticationTokenPort authenticationTokenPort;
	private final RefreshSessionPort refreshSessionPort;
	private final RevokeDevicePushTokenPort revokeDevicePushTokenPort;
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
	public Result logout(String userId, String sessionId, String deviceId, String refreshToken, boolean expired) {
		if (users.queryUserIdentityById(userId).isEmpty()) return Result.USER_NOT_FOUND;
		var matched = refreshSessionPort.revokeWeb(userId, sessionId, deviceId, refreshToken, expired);
		if (!expired) matched.ifPresent(session -> cleanPushToken(session.userId(), session.deviceId()));
		return matched.isPresent() ? Result.MATCHED : Result.SESSION_MISMATCH;
	}

	@Override
	public void logoutWithRefreshToken(String refreshToken, String deviceId) {
		if (!StringUtils.hasText(refreshToken)) return;
		refreshSessionPort.revokeByToken(refreshToken, deviceId)
				.ifPresent(session -> cleanPushToken(session.userId(), session.deviceId()));
	}

	private void cleanPushToken(String userId, String deviceId) {
		List<Long> registrations;
		try {
			registrations = revokeDevicePushTokenPort.findDevicePushRegistrations(userId, deviceId);
		} catch (RuntimeException exception) {
			log.warn("event=logout_push_cleanup outcome=failed errorType={}", exception.getClass().getSimpleName());
			return;
		}
		if (registrations.isEmpty() || refreshSessionPort.hasActiveSession(userId, deviceId)) return;
		try {
			revokeDevicePushTokenPort.revokeDevicePushRegistrations(registrations);
		} catch (RuntimeException exception) {
			log.warn("event=logout_push_cleanup outcome=failed errorType={}", exception.getClass().getSimpleName());
		}
	}
}
