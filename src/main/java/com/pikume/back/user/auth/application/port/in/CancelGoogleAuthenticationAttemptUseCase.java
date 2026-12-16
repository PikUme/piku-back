package com.pikume.back.user.auth.application.port.in;

public interface CancelGoogleAuthenticationAttemptUseCase {
	void cancel(String attemptId, String verifier);
}
