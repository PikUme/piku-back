package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.model.GoogleAuthenticationProof;
import com.pikume.back.user.auth.application.port.in.ConsumeGoogleAuthenticationProofUseCase;
import com.pikume.back.user.auth.application.port.in.QueryGoogleAuthenticationProofUseCase;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationStorePort;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Optional;

@Service
@RequiredArgsConstructor
public class GoogleAuthenticationCredentialService implements
		QueryGoogleAuthenticationProofUseCase,
		ConsumeGoogleAuthenticationProofUseCase {

	private final GoogleAuthenticationStorePort store;

	@Override
	public Optional<GoogleAuthenticationProof> findValid(
			String googleProofToken,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId) {
		if (!hasValidContext(googleProofToken, purpose, client, userId)) return Optional.empty();
		return store.loadProof(GoogleCredentialCryptography.sha256Hex(googleProofToken), purpose, client, userId);
	}

	@Override
	public Optional<GoogleAuthenticationProof> consume(
			String googleProofToken,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId) {
		if (!hasValidContext(googleProofToken, purpose, client, userId)) return Optional.empty();
		return store.consumeProof(GoogleCredentialCryptography.sha256Hex(googleProofToken), purpose, client, userId);
	}

	private boolean hasValidContext(
			String googleProofToken,
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String userId) {
		if (!StringUtils.hasText(googleProofToken) || purpose == null || client == null) return false;
		return purpose == GoogleAuthenticationPurpose.LOGIN
				? userId == null
				: StringUtils.hasText(userId);
	}
}
