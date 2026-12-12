package com.pikume.back.user.auth.application.model;

import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;

import java.time.LocalDateTime;

/** Verified identity and procedure context returned only after atomic proof validation. */
public record GoogleAuthenticationProof(
		String attemptId,
		GoogleAuthenticationPurpose purpose,
		GoogleAuthenticationClient client,
		String userId,
		String googleSubject,
		String googleEmail,
		LocalDateTime expiresAt) {

	@Override
	public String toString() {
		return "GoogleAuthenticationProof[redacted]";
	}
}
