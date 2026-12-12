package com.pikume.back.user.auth.application.exception;

public class InvalidGoogleOidcIdentityException extends RuntimeException {

	public InvalidGoogleOidcIdentityException() {
		super("Google OIDC identity is invalid.");
	}
}
