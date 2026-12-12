package com.pikume.back.user.auth.application.dto;

import java.time.LocalDateTime;

public record GoogleAuthenticationProofResult(String googleProofToken, LocalDateTime expiresAt) {

	@Override
	public String toString() {
		return "GoogleAuthenticationProofResult[redacted]";
	}
}
