package com.pikume.back.user.auth.application.port.in;

import com.pikume.back.user.auth.application.dto.GoogleAuthenticationAttemptResult;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;

public interface StartGoogleAuthenticationAttemptUseCase {
	GoogleAuthenticationAttemptResult start(
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String codeChallenge,
			String clientState,
			String userId);
}
