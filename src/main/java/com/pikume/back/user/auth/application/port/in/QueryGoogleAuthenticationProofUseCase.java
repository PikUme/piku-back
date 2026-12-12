package com.pikume.back.user.auth.application.port.in;

import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationProof;

import java.util.Optional;

public interface QueryGoogleAuthenticationProofUseCase {
	Optional<GoogleAuthenticationProof> findValid(
			String googleProofToken,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId);
}
