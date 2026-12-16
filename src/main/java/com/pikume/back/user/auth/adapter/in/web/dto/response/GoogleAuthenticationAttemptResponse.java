package com.pikume.back.user.auth.adapter.in.web.dto.response;

import com.pikume.back.user.auth.application.dto.GoogleAuthenticationAttemptResult;

import java.time.Instant;
import java.time.ZoneOffset;

public record GoogleAuthenticationAttemptResponse(
		String attemptId,
		String authorizationUrl,
		Instant expiresAt) {

	public static GoogleAuthenticationAttemptResponse from(GoogleAuthenticationAttemptResult result) {
		return new GoogleAuthenticationAttemptResponse(
				result.attemptId(), result.authorizationUrl(), result.expiresAt().toInstant(ZoneOffset.UTC));
	}

	@Override
	public String toString() {
		return "GoogleAuthenticationAttemptResponse[redacted]";
	}
}
