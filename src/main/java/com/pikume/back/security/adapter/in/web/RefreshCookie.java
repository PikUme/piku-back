package com.pikume.back.security.adapter.in.web;

import com.pikume.back.security.config.UserTokenSettings;
import org.springframework.http.ResponseCookie;

public final class RefreshCookie {
	private RefreshCookie() { }

	public static ResponseCookie create(String token) {
		return create(token, UserTokenSettings.REFRESH_TOKEN_EXPIRATION_MILLIS / 1000L);
	}

	static ResponseCookie create(String token, long expiresIn) {
		return ResponseCookie.from(AuthWebConstants.REFRESH_TOKEN_COOKIE, token)
				.httpOnly(true).secure(true).path("/")
				.maxAge(expiresIn).sameSite("Lax").build();
	}
}
