package com.pikume.back.user.auth.adapter.in.web.problem;

import com.pikume.back.global.error.ApiProblemType;
import org.springframework.http.HttpStatus;

import java.net.URI;

public enum GoogleAuthProblemType implements ApiProblemType {
	INVALID_REQUEST("https://api.pikume.com/problems/google/invalid-request", HttpStatus.BAD_REQUEST, "Bad Request"),
	CREDENTIAL_INVALID("https://api.pikume.com/problems/google/credential-invalid", HttpStatus.UNAUTHORIZED, "Unauthorized"),
	STATE_CONFLICT("https://api.pikume.com/problems/google/state-conflict", HttpStatus.CONFLICT, "Conflict"),
	UNAVAILABLE("https://api.pikume.com/problems/google/unavailable", HttpStatus.SERVICE_UNAVAILABLE, "Service Unavailable");

	private final URI type;
	private final HttpStatus status;
	private final String title;

	GoogleAuthProblemType(String type, HttpStatus status, String title) {
		this.type = URI.create(type);
		this.status = status;
		this.title = title;
	}

	@Override public URI type() { return type; }
	@Override public HttpStatus status() { return status; }
	@Override public String title() { return title; }

	public static GoogleAuthProblemType fromCode(String code) {
		return switch (code) {
			case "GOOGLE_INVALID_REQUEST" -> INVALID_REQUEST;
			case "GOOGLE_CREDENTIAL_INVALID" -> CREDENTIAL_INVALID;
			case "GOOGLE_AUTH_STATE_CONFLICT" -> STATE_CONFLICT;
			case "GOOGLE_UNAVAILABLE" -> UNAVAILABLE;
			default -> UNAVAILABLE;
		};
	}
}
