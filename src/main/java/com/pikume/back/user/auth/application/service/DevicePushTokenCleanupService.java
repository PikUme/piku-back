package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import com.pikume.back.user.auth.application.port.out.RevokeDevicePushTokenPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
class DevicePushTokenCleanupService {
	private final RefreshSessionPort sessions;
	private final RevokeDevicePushTokenPort pushTokens;

	void clean(String userId, String deviceId) {
		var registrations = pushTokens.findDevicePushRegistrations(userId, deviceId);
		if (registrations.isEmpty()) return;
		if (!sessions.hasActiveSession(userId, deviceId)) {
			pushTokens.revokeDevicePushRegistrations(registrations);
		}
	}
}
