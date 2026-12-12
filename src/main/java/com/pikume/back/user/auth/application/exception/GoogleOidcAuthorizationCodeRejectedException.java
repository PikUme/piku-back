package com.pikume.back.user.auth.application.exception;

public class GoogleOidcAuthorizationCodeRejectedException extends RuntimeException {

	public GoogleOidcAuthorizationCodeRejectedException() {
		super("Google OIDC authorization code was rejected.");
	}
}
