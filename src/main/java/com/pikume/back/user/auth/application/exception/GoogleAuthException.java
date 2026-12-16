package com.pikume.back.user.auth.application.exception;

public class GoogleAuthException extends RuntimeException {

	private final String code;

	private GoogleAuthException(String code, String detail) {
		super(detail);
		this.code = code;
	}

	public String code() { return code; }

	public static GoogleAuthException invalidRequest() {
		return new GoogleAuthException("GOOGLE_INVALID_REQUEST", "Google 인증 요청을 확인해 주세요.");
	}

	public static GoogleAuthException invalidCredential() {
		return new GoogleAuthException("GOOGLE_CREDENTIAL_INVALID", "Google 인증 정보가 만료되었거나 유효하지 않습니다.");
	}

	public static GoogleAuthException stateConflict() {
		return new GoogleAuthException("GOOGLE_AUTH_STATE_CONFLICT", "Google 인증 시도를 계속할 수 없습니다. 다시 시작해 주세요.");
	}

	public static GoogleAuthException unavailable() {
		return new GoogleAuthException("GOOGLE_UNAVAILABLE", "Google 인증을 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요.");
	}
}
