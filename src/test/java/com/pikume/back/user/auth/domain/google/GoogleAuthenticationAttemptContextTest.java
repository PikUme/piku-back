package com.pikume.back.user.auth.domain.google;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("GoogleAuthenticationAttempt context")
class GoogleAuthenticationAttemptContextTest {

	@Test
	@DisplayName("attempt context records the server-side OIDC and client-bound procedure")
	void keepsThePurposeClientAndProtectedMemberTogether() {
		GoogleAuthenticationAttempt attempt = new GoogleAuthenticationAttempt(
				"attempt-1", GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.MOBILE, "user-1",
				"client-state", "client-challenge", "oidc-state-hash", "oidc-nonce", "server-verifier",
				LocalDateTime.of(2026, 1, 1, 0, 5));

		assertThat(attempt.getPurpose()).isEqualTo(GoogleAuthenticationPurpose.LINK);
		assertThat(attempt.getClient()).isEqualTo(GoogleAuthenticationClient.MOBILE);
		assertThat(attempt.getUserId()).isEqualTo("user-1");
		assertThat(attempt.getOidcStateHash()).isEqualTo("oidc-state-hash");
	}

	@Test
	@DisplayName("debug rendering does not expose client state, nonce, or server verifier")
	void redactsCredentialContextFromToString() {
		GoogleAuthenticationAttempt attempt = new GoogleAuthenticationAttempt(
				"attempt-1", GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null,
				"client-state-secret", "client-challenge", "oidc-state-hash", "oidc-nonce-secret",
				"server-verifier-secret", LocalDateTime.of(2026, 1, 1, 0, 5));

		assertThat(attempt.toString())
				.doesNotContain("client-state-secret", "oidc-nonce-secret", "server-verifier-secret");
	}

	@Test
	@DisplayName("required credential context cannot be blank")
	void rejectsBlankChallenge() {
		assertThatThrownBy(() -> new GoogleAuthenticationAttempt(
				"attempt-1", GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null,
				"client-state", " ", "oidc-state-hash", "nonce", "server-verifier",
				LocalDateTime.of(2026, 1, 1, 0, 5)))
				.isInstanceOf(IllegalArgumentException.class);
	}
}
