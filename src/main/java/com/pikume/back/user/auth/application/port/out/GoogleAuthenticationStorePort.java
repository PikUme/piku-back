package com.pikume.back.user.auth.application.port.out;

import com.pikume.back.user.auth.application.model.GoogleAuthenticationCancellationResult;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationProof;
import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationAttempt;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;

import java.time.LocalDateTime;
import java.util.Optional;

public interface GoogleAuthenticationStorePort {
	void saveAttempt(GoogleAuthenticationAttempt attempt);

	Optional<GoogleAuthenticationAttempt> claimCallbackByOidcStateHash(String oidcStateHash);

	boolean completeCallback(
			String attemptId,
			String completionCodeHash,
			GoogleOidcIdentity identity,
			LocalDateTime completionExpiresAt);

	void terminateCallback(String attemptId);

	GoogleAuthenticationCancellationResult cancelAttempt(String attemptId, String clientPkceChallenge);

	Optional<GoogleAuthenticationProof> exchangeCompletionCode(
			String attemptId,
			String completionCodeHash,
			String clientPkceChallenge,
			GoogleAuthenticationPurpose expectedPurpose,
			String userId,
			String googleProofHash,
			LocalDateTime proofExpiresAt);

	Optional<GoogleAuthenticationProof> loadProof(
			String proofHash,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId);

	Optional<GoogleAuthenticationProof> consumeProof(
			String proofHash,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId);
}
