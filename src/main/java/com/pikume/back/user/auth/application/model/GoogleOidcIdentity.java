package com.pikume.back.user.auth.application.model;

public record GoogleOidcIdentity(String subject, String email) {

	public GoogleOidcIdentity {
		if (subject == null || subject.isBlank()) {
			throw new IllegalArgumentException("Google subject must not be blank.");
		}
		if (email == null || email.isBlank()) {
			throw new IllegalArgumentException("Google email must not be blank.");
		}
	}

	@Override
	public String toString() {
		return "GoogleOidcIdentity[redacted]";
	}
}
