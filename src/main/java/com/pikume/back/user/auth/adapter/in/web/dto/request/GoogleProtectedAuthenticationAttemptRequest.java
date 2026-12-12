package com.pikume.back.user.auth.adapter.in.web.dto.request;

import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

@Schema(name = "GoogleProtectedAuthenticationAttemptRequest",
		description = "회원에 결합된 Google 인증 시도 시작 요청")
public record GoogleProtectedAuthenticationAttemptRequest(
		@NotNull
		@Schema(implementation = String.class, allowableValues = {"LINK", "INITIAL_PASSWORD"})
		GoogleAuthenticationPurpose purpose,
		@NotNull GoogleAuthenticationClient client,
		@NotBlank @Pattern(regexp = GoogleLoginAuthenticationAttemptRequest.CODE_CHALLENGE_PATTERN)
		String codeChallenge,
		@NotBlank @Pattern(regexp = GoogleLoginAuthenticationAttemptRequest.STATE_PATTERN)
		String state) {

	@Override
	public String toString() {
		return "GoogleProtectedAuthenticationAttemptRequest[redacted]";
	}
}
