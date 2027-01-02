package com.pikume.back.user.auth.application.port.out;

public interface AuthenticationTokenPort {
	String generateAccessToken(String userId, String sessionId);
	String generateRefreshToken();
	long accessTokenExpiresInSeconds();
}
