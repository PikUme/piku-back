package com.pikume.back.user.auth.adapter.in.web.dto.response;

import com.pikume.back.user.auth.application.dto.AuthenticationMethodsResult;
import io.swagger.v3.oas.annotations.media.Schema;

@Schema(name = "GoogleAuthenticationMethodsResponse", description = "현재 회원의 인증 수단")
public record GoogleAuthenticationMethodsResponse(
		String serviceEmail,
		boolean hasPassword,
		boolean googleLinked,
		@Schema(types = {"string", "null"}, nullable = true)
		String googleEmail,
		@Schema(types = {"string", "null"}, nullable = true)
		String googleLinkVersion) {

	public static GoogleAuthenticationMethodsResponse from(AuthenticationMethodsResult result) {
		return new GoogleAuthenticationMethodsResponse(
				result.serviceEmail(), result.hasPassword(), result.googleLinked(),
				result.googleEmail(), result.googleLinkVersion());
	}

	@Override
	public String toString() {
		return "GoogleAuthenticationMethodsResponse[redacted]";
	}
}
