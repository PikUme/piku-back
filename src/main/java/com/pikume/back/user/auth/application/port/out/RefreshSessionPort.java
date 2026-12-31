package com.pikume.back.user.auth.application.port.out;

import java.util.Optional;

public interface RefreshSessionPort {
	record Rotation(String userId, long expiresInSeconds) { }
	record RevokedSession(String userId, String deviceId) { }

	void startSession(String userId, String deviceId, String refreshToken);
	Optional<Rotation> rotate(String refreshToken, String nextRefreshToken);
	void revokeDevice(String userId, String deviceId);
	boolean lockAndHasActiveSession(String userId, String deviceId);
	void deleteExpiredSessions();
	Optional<RevokedSession> revokeByToken(String refreshToken, String deviceId);
}
