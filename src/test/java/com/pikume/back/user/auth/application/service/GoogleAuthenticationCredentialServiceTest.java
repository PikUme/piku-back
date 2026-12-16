package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.model.GoogleAuthenticationProof;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationStorePort;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;

@DisplayName("GoogleAuthenticationCredentialService")
class GoogleAuthenticationCredentialServiceTest {

	private static final LocalDateTime EXPIRES_AT = LocalDateTime.of(2026, 1, 1, 0, 5);
	private static final String RAW_PROOF = "proof-token";
	private static final String PROOF_HASH = GoogleCredentialCryptography.sha256Hex(RAW_PROOF);
	private final GoogleAuthenticationStorePort store = mock(GoogleAuthenticationStorePort.class);
	private final GoogleAuthenticationCredentialService service = new GoogleAuthenticationCredentialService(store);

	@Test
	@DisplayName("검증 조회는 결과를 반환하되 최종 소비를 호출하지 않는다")
	void queryReturnsVerifiedContextWithoutConsumingProof() {
		GoogleAuthenticationProof proof = proof(GoogleAuthenticationPurpose.LOGIN, null);
		given(store.loadProof(PROOF_HASH, GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.willReturn(Optional.of(proof));

		assertThat(service.findValid(RAW_PROOF, GoogleAuthenticationPurpose.LOGIN,
				GoogleAuthenticationClient.WEB, null)).contains(proof);
		then(store).should().loadProof(PROOF_HASH, GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		then(store).should(never()).consumeProof(PROOF_HASH, GoogleAuthenticationPurpose.LOGIN,
				GoogleAuthenticationClient.WEB, null);
	}

	@Test
	@DisplayName("같은 회원의 보호 증거는 검증·소비 결과에 회원 ID와 Google 식별 정보를 반환한다")
	void consumeReturnsValidatedIdentityForSameMember() {
		GoogleAuthenticationProof proof = proof(GoogleAuthenticationPurpose.LINK, "user-1");
		given(store.consumeProof(PROOF_HASH, GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, "user-1"))
				.willReturn(Optional.of(proof));

		assertThat(service.consume(RAW_PROOF, GoogleAuthenticationPurpose.LINK,
				GoogleAuthenticationClient.WEB, "user-1")).contains(proof);
		then(store).should().consumeProof(PROOF_HASH, GoogleAuthenticationPurpose.LINK,
				GoogleAuthenticationClient.WEB, "user-1");
	}

	@Test
	@DisplayName("다른 회원의 보호 증거는 결과 없이 거절된다")
	void rejectsProofForDifferentMember() {
		given(store.consumeProof(PROOF_HASH, GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, "user-2"))
				.willReturn(Optional.empty());

		assertThat(service.consume(RAW_PROOF, GoogleAuthenticationPurpose.LINK,
				GoogleAuthenticationClient.WEB, "user-2")).isEmpty();
	}

	@Test
	@DisplayName("로그인 증거 조회는 임의 회원 ID가 있으면 Redis를 호출하지 않는다")
	void rejectsLoginProofWithUserIdBeforeStorageCall() {
		assertThat(service.findValid(RAW_PROOF, GoogleAuthenticationPurpose.LOGIN,
				GoogleAuthenticationClient.WEB, "user-1")).isEmpty();
		then(store).shouldHaveNoInteractions();
	}

	private GoogleAuthenticationProof proof(GoogleAuthenticationPurpose purpose, String userId) {
		return new GoogleAuthenticationProof("attempt-1", purpose, GoogleAuthenticationClient.WEB,
				userId, "google-sub", "google@example.com", EXPIRES_AT);
	}
}
