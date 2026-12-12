package com.pikume.back.user.auth.adapter.in.web.dto.request;

import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

@Schema(name = "GoogleLoginAuthenticationAttemptRequest",
		description = "Google 로그인 인증 시도 시작 요청")
public record GoogleLoginAuthenticationAttemptRequest(
		@NotNull
		@Schema(implementation = String.class, allowableValues = {"LOGIN"})
		GoogleAuthenticationPurpose purpose,
		@NotNull GoogleAuthenticationClient client,
		@NotBlank @Pattern(regexp = CODE_CHALLENGE_PATTERN) String codeChallenge,
		@NotBlank @Pattern(regexp = STATE_PATTERN) String state) {

	static final String CODE_CHALLENGE_PATTERN = "[A-Za-z0-9_-]{43}";
	static final String STATE_PATTERN = "[^\\s]{1,255}";

	@Override
	public String toString() {
		return "GoogleLoginAuthenticationAttemptRequest[redacted]";
	}
}
