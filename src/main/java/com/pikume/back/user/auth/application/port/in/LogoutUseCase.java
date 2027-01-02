package com.pikume.back.user.auth.application.port.in;

public interface LogoutUseCase {
	enum Result { MATCHED, USER_NOT_FOUND, SESSION_MISMATCH }

	Result logout(String userId, String sessionId, String deviceId, String refreshToken, boolean expired);
	void logoutWithRefreshToken(String refreshToken, String deviceId);
}
