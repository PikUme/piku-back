package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import com.pikume.back.user.auth.application.port.out.RevokeDevicePushTokenPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
class DevicePushTokenCleanupService {
	private final RefreshSessionPort sessions;
	private final RevokeDevicePushTokenPort pushTokens;

	@Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
	public void clean(String userId, String deviceId) {
		if (!sessions.lockAndHasActiveSession(userId, deviceId)) {
			pushTokens.revokeDevicePushToken(userId, deviceId);
		}
	}
}
