package com.pikume.back.user.auth.application.port.in;

public interface LogoutUseCase {
	boolean logout(String userId, String sessionId, String deviceId, String refreshToken, boolean expired);
	void logoutWithRefreshToken(String refreshToken, String deviceId);
}
