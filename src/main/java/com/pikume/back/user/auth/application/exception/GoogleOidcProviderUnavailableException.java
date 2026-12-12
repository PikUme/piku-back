package com.pikume.back.user.auth.application.exception;

public class GoogleOidcProviderUnavailableException extends RuntimeException {

	public GoogleOidcProviderUnavailableException() {
		super("Google OIDC provider is unavailable.");
	}
}
