package com.pikume.back.user.auth.adapter.in.web.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public record GoogleAuthenticationCancelRequest(
		@NotBlank @Pattern(regexp = "[A-Za-z0-9._~-]{43,128}") String verifier) {

	@Override
	public String toString() {
		return "GoogleAuthenticationCancelRequest[redacted]";
	}
}
