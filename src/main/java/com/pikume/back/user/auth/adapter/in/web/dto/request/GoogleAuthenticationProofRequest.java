package com.pikume.back.user.auth.adapter.in.web.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record GoogleAuthenticationProofRequest(
		@NotBlank @Pattern(regexp = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}") String attemptId,
		@NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{43}") String completionCode,
		@NotBlank @Pattern(regexp = "[A-Za-z0-9._~-]{43,128}") String verifier) {

	@Override
	public String toString() {
		return "GoogleAuthenticationProofRequest[redacted]";
	}
}
