package com.pikume.back.user.auth.adapter.in.web.dto.response;

import com.pikume.back.user.auth.application.dto.GoogleAuthenticationProofResult;

import java.time.Instant;
import java.time.ZoneOffset;

public record GoogleAuthenticationProofResponse(String googleProofToken, Instant expiresAt) {

	public static GoogleAuthenticationProofResponse from(GoogleAuthenticationProofResult result) {
		return new GoogleAuthenticationProofResponse(
				result.googleProofToken(), result.expiresAt().toInstant(ZoneOffset.UTC));
	}

	@Override
	public String toString() {
		return "GoogleAuthenticationProofResponse[redacted]";
	}
}
