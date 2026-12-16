package com.pikume.back.user.auth.application.port.in;

import com.pikume.back.user.auth.application.dto.GoogleAuthenticationProofResult;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;

public interface ExchangeGoogleAuthenticationProofUseCase {
	GoogleAuthenticationProofResult exchange(
			String attemptId,
			String completionCode,
			String verifier,
			GoogleAuthenticationPurpose expectedPurpose,
			String userId);
}
