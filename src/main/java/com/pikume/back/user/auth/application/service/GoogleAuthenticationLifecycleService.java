package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.dto.GoogleAuthenticationAttemptResult;
import com.pikume.back.user.auth.application.dto.GoogleAuthenticationProofResult;
import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import com.pikume.back.user.auth.application.exception.GoogleOidcAuthorizationCodeRejectedException;
import com.pikume.back.user.auth.application.exception.GoogleOidcProviderUnavailableException;
import com.pikume.back.user.auth.application.exception.InvalidGoogleOidcIdentityException;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationCancellationResult;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationProof;
import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;
import com.pikume.back.user.auth.application.port.in.CancelGoogleAuthenticationAttemptUseCase;
import com.pikume.back.user.auth.application.port.in.ExchangeGoogleAuthenticationProofUseCase;
import com.pikume.back.user.auth.application.port.in.HandleGoogleAuthenticationCallbackUseCase;
import com.pikume.back.user.auth.application.port.in.StartGoogleAuthenticationAttemptUseCase;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationAvailabilityPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationClientCallbackPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationStorePort;
import com.pikume.back.user.auth.application.port.out.GoogleOidcAuthenticationPort;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationAttempt;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GoogleAuthenticationLifecycleService implements
		StartGoogleAuthenticationAttemptUseCase,
		HandleGoogleAuthenticationCallbackUseCase,
		ExchangeGoogleAuthenticationProofUseCase,
		CancelGoogleAuthenticationAttemptUseCase {

	private static final int ATTEMPT_TTL_MINUTES = 5;
	private static final int COMPLETION_CODE_TTL_SECONDS = 60;
	private static final int PROOF_TTL_MINUTES = 5;

	private final GoogleAuthenticationStorePort store;
	private final GoogleAuthenticationAvailabilityPort availability;
	private final GoogleOidcAuthenticationPort oidc;
	private final GoogleAuthenticationClientCallbackPort clientCallback;
	private final Clock googleAuthClock;

	@Override
	public GoogleAuthenticationAttemptResult start(
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String codeChallenge,
			String clientState,
			String userId) {
		if (!availability.isEnabled()) throw GoogleAuthException.unavailable();
		if (purpose == null || client == null || !isS256Challenge(codeChallenge)
				|| !StringUtils.hasText(clientState) || clientState.length() > 255) {
			throw GoogleAuthException.invalidRequest();
		}
		if (purpose == GoogleAuthenticationPurpose.LOGIN) {
			userId = null;
		} else {
			requireAuthenticatedMember(userId);
		}
		clientCallback.validateTarget(client);

		String attemptId = UUID.randomUUID().toString();
		String oidcState = GoogleCredentialCryptography.randomToken(32);
		String nonce = GoogleCredentialCryptography.randomToken(32);
		String oidcVerifier = GoogleCredentialCryptography.randomToken(48);
		String oidcChallenge = GoogleCredentialCryptography.s256Challenge(oidcVerifier);
		String authorizationUrl;
		try {
			authorizationUrl = oidc.createAuthorizationUrl(oidcState, nonce, oidcChallenge);
		} catch (GoogleOidcProviderUnavailableException exception) {
			throw GoogleAuthException.unavailable();
		}
		if (!StringUtils.hasText(authorizationUrl)) throw GoogleAuthException.unavailable();

		LocalDateTime now = utcNow();
		GoogleAuthenticationAttempt attempt = new GoogleAuthenticationAttempt(
				attemptId, purpose, client, userId,
				clientState, codeChallenge, GoogleCredentialCryptography.sha256Hex(oidcState), nonce, oidcVerifier,
				now.plusMinutes(ATTEMPT_TTL_MINUTES));
		store.saveAttempt(attempt);
		return new GoogleAuthenticationAttemptResult(attemptId, authorizationUrl, attempt.getAttemptExpiresAt());
	}

	@Override
	public URI handle(String oidcState, String providerCode, String providerError) {
		if (!StringUtils.hasText(oidcState)) throw GoogleAuthException.invalidRequest();
		GoogleAuthenticationAttempt attempt = store.claimCallbackByOidcStateHash(
				GoogleCredentialCryptography.sha256Hex(oidcState))
				.orElseThrow(GoogleAuthException::invalidRequest);
		if (!utcNow().isBefore(attempt.getAttemptExpiresAt())) {
			store.terminateCallback(attempt.getAttemptId());
			throw GoogleAuthException.invalidRequest();
		}

		if (StringUtils.hasText(providerError)) {
			store.terminateCallback(attempt.getAttemptId());
			return callbackError(attempt,
					"access_denied".equals(providerError) ? "GOOGLE_CANCELLED" : "GOOGLE_UNAVAILABLE");
		}
		if (!StringUtils.hasText(providerCode)) {
			store.terminateCallback(attempt.getAttemptId());
			return callbackError(attempt, "GOOGLE_UNAVAILABLE");
		}

		GoogleOidcIdentity identity;
		try {
			identity = oidc.exchangeAuthorizationCode(
					providerCode, attempt.getOidcPkceVerifier(), attempt.getNonce());
		} catch (GoogleOidcAuthorizationCodeRejectedException
				 | InvalidGoogleOidcIdentityException
				 | GoogleOidcProviderUnavailableException exception) {
			store.terminateCallback(attempt.getAttemptId());
			return callbackError(attempt, "GOOGLE_UNAVAILABLE");
		}

		LocalDateTime now = utcNow();
		String completionCode = GoogleCredentialCryptography.randomToken(32);
		String completionCodeHash = GoogleCredentialCryptography.sha256Hex(completionCode);
		boolean completed = store.completeCallback(
				attempt.getAttemptId(), completionCodeHash, identity,
				now.plusSeconds(COMPLETION_CODE_TTL_SECONDS));
		if (!completed) {
			return callbackError(attempt, "GOOGLE_UNAVAILABLE");
		}
		return callbackSuccess(attempt, completionCode);
	}

	@Override
	public GoogleAuthenticationProofResult exchange(
			String attemptId,
			String completionCode,
			String verifier,
			GoogleAuthenticationPurpose expectedPurpose,
			String userId) {
		if (!availability.isEnabled()) throw GoogleAuthException.unavailable();
		if (!StringUtils.hasText(attemptId) || !StringUtils.hasText(completionCode)
				|| !isVerifier(verifier)) {
			throw GoogleAuthException.invalidRequest();
		}
		if (expectedPurpose == GoogleAuthenticationPurpose.LOGIN && userId != null
				|| expectedPurpose != GoogleAuthenticationPurpose.LOGIN && !StringUtils.hasText(userId)) {
			throw GoogleAuthException.invalidCredential();
		}

		LocalDateTime now = utcNow();
		String proofToken = GoogleCredentialCryptography.randomToken(32);
		GoogleAuthenticationProof proof = store.exchangeCompletionCode(
				attemptId,
				GoogleCredentialCryptography.sha256Hex(completionCode),
				GoogleCredentialCryptography.s256Challenge(verifier),
				expectedPurpose,
				userId,
				GoogleCredentialCryptography.sha256Hex(proofToken),
				now.plusMinutes(PROOF_TTL_MINUTES))
				.orElseThrow(GoogleAuthException::invalidCredential);
		return new GoogleAuthenticationProofResult(proofToken, proof.expiresAt());
	}

	@Override
	public void cancel(String attemptId, String verifier) {
		if (!StringUtils.hasText(attemptId) || !isVerifier(verifier)) throw GoogleAuthException.invalidRequest();
		GoogleAuthenticationCancellationResult result = store.cancelAttempt(
				attemptId, GoogleCredentialCryptography.s256Challenge(verifier));
		switch (result) {
			case CANCELLED -> { }
			case INVALID_CREDENTIAL -> throw GoogleAuthException.invalidCredential();
			case STATE_CONFLICT -> throw GoogleAuthException.stateConflict();
		}
	}

	private void requireAuthenticatedMember(String userId) {
		if (!StringUtils.hasText(userId)) throw GoogleAuthException.invalidCredential();
	}

	private LocalDateTime utcNow() {
		return LocalDateTime.ofInstant(googleAuthClock.instant().truncatedTo(ChronoUnit.MILLIS), ZoneOffset.UTC);
	}

	private URI callbackSuccess(GoogleAuthenticationAttempt attempt, String completionCode) {
		return clientCallback.successRedirect(
				attempt.getClient(), attempt.getAttemptId(), completionCode, attempt.getClientState());
	}

	private URI callbackError(GoogleAuthenticationAttempt attempt, String errorCode) {
		return clientCallback.errorRedirect(
				attempt.getClient(), attempt.getAttemptId(), attempt.getClientState(), errorCode);
	}

	private static boolean isS256Challenge(String value) {
		return value != null && value.matches("[A-Za-z0-9_-]{43}");
	}

	private static boolean isVerifier(String value) {
		return value != null && value.matches("[A-Za-z0-9._~-]{43,128}");
	}
}
