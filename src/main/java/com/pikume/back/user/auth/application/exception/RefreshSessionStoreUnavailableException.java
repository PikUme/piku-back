package com.pikume.back.user.auth.application.exception;

public class RefreshSessionStoreUnavailableException extends RuntimeException {
	public RefreshSessionStoreUnavailableException() {
		super("인증 세션 저장소를 사용할 수 없습니다.");
	}
}
