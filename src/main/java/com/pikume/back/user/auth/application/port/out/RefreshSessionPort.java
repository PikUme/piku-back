package com.pikume.back.user.auth.application.port.out;

import java.util.Optional;

public interface RefreshSessionPort {
	record Rotation(String userId, String sessionId, long expiresInSeconds) { }
	record RevokedSession(String userId, String deviceId) { }

	void startSession(String userId, String deviceId, String sessionId, String refreshToken);
	Optional<Rotation> rotate(String refreshToken, String nextRefreshToken);
	Optional<RevokedSession> revokeWeb(String userId, String sessionId, String deviceId, String refreshToken, boolean expired);
	Optional<RevokedSession> revokeByToken(String refreshToken, String deviceId);
	boolean hasActiveSession(String userId, String deviceId);
}
