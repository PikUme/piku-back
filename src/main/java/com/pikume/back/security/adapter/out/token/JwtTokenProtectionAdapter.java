package com.pikume.back.security.adapter.out.token;

import com.pikume.back.security.config.UserTokenSettings;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;
import java.util.Base64;

@Component
@RequiredArgsConstructor
class JwtTokenProtectionAdapter implements AuthenticationTokenPort {
	private final JwtTokenProvider jwtTokenProvider;
	private final SecureRandom random = new SecureRandom();

	@Override
	public String generateAccessToken(String userId, String sessionId) {
		return jwtTokenProvider.generateAccessToken(userId, sessionId);
	}

	@Override
	public String generateRefreshToken() {
		byte[] bytes = new byte[32];
		random.nextBytes(bytes);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	@Override
	public long accessTokenExpiresInSeconds() {
		return UserTokenSettings.ACCESS_TOKEN_EXPIRATION_MILLIS / 1000L;
	}
}
