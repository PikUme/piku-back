package com.pikume.back.user.auth.application.dto;

public record AuthenticationMethodsResult(
		String serviceEmail,
		boolean hasPassword,
		boolean googleLinked,
		String googleEmail,
		String googleLinkVersion
) {
}
