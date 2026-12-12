package com.pikume.back.user.auth.domain.google;

import lombok.Getter;

import java.time.LocalDateTime;

/** Short-lived server-side context for one Google authentication attempt. */
@Getter
public final class GoogleAuthenticationAttempt {

	private final String attemptId;
	private final GoogleAuthenticationPurpose purpose;
	private final GoogleAuthenticationClient client;
	private final String userId;
	private final String clientState;
	private final String clientPkceChallenge;
	private final String oidcStateHash;
	private final String nonce;
	private final String oidcPkceVerifier;
	private final LocalDateTime attemptExpiresAt;

	public GoogleAuthenticationAttempt(
			String attemptId,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId,
			String clientState,
			String clientPkceChallenge,
			String oidcStateHash,
			String nonce,
			String oidcPkceVerifier,
			LocalDateTime attemptExpiresAt) {
		this.attemptId = requireText(attemptId, "attemptId");
		this.purpose = requireValue(purpose, "purpose");
		this.client = requireValue(client, "client");
		this.userId = userId;
		this.clientState = requireText(clientState, "clientState");
		this.clientPkceChallenge = requireText(clientPkceChallenge, "clientPkceChallenge");
		this.oidcStateHash = requireText(oidcStateHash, "oidcStateHash");
		this.nonce = requireText(nonce, "nonce");
		this.oidcPkceVerifier = requireText(oidcPkceVerifier, "oidcPkceVerifier");
		this.attemptExpiresAt = requireValue(attemptExpiresAt, "attemptExpiresAt");
	}

	@Override
	public String toString() {
		return "GoogleAuthenticationAttempt[redacted]";
	}

	private static String requireText(String value, String field) {
		if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " must not be blank");
		return value;
	}

	private static <T> T requireValue(T value, String field) {
		if (value == null) throw new IllegalArgumentException(field + " must not be null");
		return value;
	}
}
