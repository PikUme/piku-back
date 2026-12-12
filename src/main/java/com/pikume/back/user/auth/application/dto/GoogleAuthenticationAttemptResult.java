package com.pikume.back.user.auth.application.dto;

import java.time.LocalDateTime;

public record GoogleAuthenticationAttemptResult(
		String attemptId,
		String authorizationUrl,
		LocalDateTime expiresAt) {

	@Override
	public String toString() {
		return "GoogleAuthenticationAttemptResult[redacted]";
	}
}
