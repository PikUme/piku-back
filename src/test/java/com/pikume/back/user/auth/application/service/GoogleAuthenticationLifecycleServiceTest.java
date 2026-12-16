package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationCancellationResult;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationProof;
import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationAvailabilityPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationClientCallbackPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationStorePort;
import com.pikume.back.user.auth.application.port.out.GoogleOidcAuthenticationPort;
import com.pikume.back.user.auth.adapter.out.config.GoogleAuthClientCallbackProperties;
import com.pikume.back.user.auth.adapter.out.config.GoogleAuthenticationClientCallbackAdapter;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationAttempt;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doAnswer;

@DisplayName("GoogleAuthenticationLifecycleService")
class GoogleAuthenticationLifecycleServiceTest {

	private static final String CLIENT_VERIFIER = "v".repeat(43);
	private static final String CLIENT_CHALLENGE = GoogleCredentialCryptography.s256Challenge(CLIENT_VERIFIER);
	private final GoogleAuthenticationStorePort store = mock(GoogleAuthenticationStorePort.class);
	private final GoogleAuthenticationAvailabilityPort availability = mock(GoogleAuthenticationAvailabilityPort.class);
	private final GoogleOidcAuthenticationPort oidc = mock(GoogleOidcAuthenticationPort.class);
	private final GoogleAuthenticationClientCallbackPort callback = callbackAdapter();
	private final MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
	private final GoogleAuthenticationLifecycleService service = new GoogleAuthenticationLifecycleService(
			store, availability, oidc, callback, clock);
	private final AtomicReference<GoogleAuthenticationAttempt> attemptRef = new AtomicReference<>();

	@Test
	@DisplayName("문자 상태 해시는 ASCII 대체 충돌 없이 UTF-8로 계산한다")
	void hashesUnicodeWithoutAsciiReplacementCollision() {
		assertThat(GoogleCredentialCryptography.sha256Hex("상태"))
				.isNotEqualTo(GoogleCredentialCryptography.sha256Hex("??"));
	}

	@Test
	@DisplayName("인증 시작은 별도 OIDC PKCE와 5분 만료를 기록한다")
	void createsAttemptWithSeparateOidcPkceAndFiveMinuteExpiry() {
		given(availability.isEnabled()).willReturn(true);
		Instant startedAt = clock.instant();
		given(oidc.createAuthorizationUrl(anyString(), anyString(), anyString()))
				.willAnswer(invocation -> {
					clock.advance(Duration.ofSeconds(37));
					return "https://accounts.google.com/auth";
				});
		doAnswer(invocation -> {
			attemptRef.set(invocation.getArgument(0));
			return null;
		}).when(store).saveAttempt(any(GoogleAuthenticationAttempt.class));

		var result = service.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB,
				CLIENT_CHALLENGE, "client-state", null);

		GoogleAuthenticationAttempt attempt = attemptRef.get();
		assertThat(result.attemptId()).isEqualTo(attempt.getAttemptId());
		assertThat(clock.instant()).isEqualTo(startedAt.plusSeconds(37));
		assertThat(result.expiresAt()).isEqualTo(LocalDateTime.ofInstant(startedAt.plusSeconds(37), ZoneOffset.UTC)
				.plusMinutes(5));
		assertThat(attempt.getAttemptExpiresAt()).isEqualTo(result.expiresAt());
		assertThat(attempt.getClientPkceChallenge()).isEqualTo(CLIENT_CHALLENGE);
		ArgumentCaptor<String> oidcState = ArgumentCaptor.forClass(String.class);
		ArgumentCaptor<String> oidcChallenge = ArgumentCaptor.forClass(String.class);
		verify(oidc).createAuthorizationUrl(oidcState.capture(), anyString(), oidcChallenge.capture());
		assertThat(attempt.getOidcStateHash()).isEqualTo(GoogleCredentialCryptography.sha256Hex(oidcState.getValue()));
		assertThat(oidcChallenge.getValue())
				.isEqualTo(GoogleCredentialCryptography.s256Challenge(attempt.getOidcPkceVerifier()))
				.isNotEqualTo(CLIENT_CHALLENGE);
		assertThat(attempt.getOidcPkceVerifier()).isNotEqualTo(CLIENT_VERIFIER);
	}

	@Test
	@DisplayName("완료 코드와 Google 증거는 각 단계 시점부터 별도 만료를 갖는다")
	void exchangesCompletionCodeAndIssuesProofWithIndependentExpiry() {
		GoogleAuthenticationAttempt attempt = startAttempt(GoogleAuthenticationPurpose.LOGIN, null);
		String oidcState = capturedOidcState();
		given(store.claimCallbackByOidcStateHash(GoogleCredentialCryptography.sha256Hex(oidcState)))
				.willReturn(Optional.of(attempt));
		given(oidc.exchangeAuthorizationCode("provider-code", attempt.getOidcPkceVerifier(), attempt.getNonce()))
				.willReturn(new GoogleOidcIdentity("subject-1", "google@example.com"));
		given(store.completeCallback(eq(attempt.getAttemptId()), anyString(), any(GoogleOidcIdentity.class), any(LocalDateTime.class)))
				.willReturn(true);

		clock.advance(Duration.ofMinutes(4).plusSeconds(30));
		URI redirect = service.handle(oidcState, "provider-code", null);
		var query = org.springframework.web.util.UriComponentsBuilder.fromUri(redirect).build().getQueryParams();
		assertThat(query.getFirst("outcome")).isEqualTo("SUCCESS");
		assertThat(query.getFirst("state")).isEqualTo("client-state");
		String completionCode = query.getFirst("completionCode");
		ArgumentCaptor<LocalDateTime> completionExpiry = ArgumentCaptor.forClass(LocalDateTime.class);
		verify(store).completeCallback(eq(attempt.getAttemptId()), anyString(), any(GoogleOidcIdentity.class), completionExpiry.capture());
		assertThat(completionExpiry.getValue()).isEqualTo(
				LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).plusSeconds(60));
		assertThat(completionExpiry.getValue()).isAfter(attempt.getAttemptExpiresAt());

		clock.advance(Duration.ofSeconds(50));
		given(store.exchangeCompletionCode(
				eq(attempt.getAttemptId()), anyString(), eq(GoogleCredentialCryptography.s256Challenge("w".repeat(43))),
				eq(GoogleAuthenticationPurpose.LOGIN), eq(null), anyString(), any(LocalDateTime.class)))
				.willReturn(Optional.empty());
		assertThatThrownBy(() -> service.exchange(
				attempt.getAttemptId(), completionCode, "w".repeat(43), GoogleAuthenticationPurpose.LOGIN, null))
				.isInstanceOf(GoogleAuthException.class);

		LocalDateTime proofExpiresAt = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).plusMinutes(5);
		given(store.exchangeCompletionCode(
				eq(attempt.getAttemptId()), anyString(), eq(CLIENT_CHALLENGE),
				eq(GoogleAuthenticationPurpose.LOGIN), eq(null), anyString(), any(LocalDateTime.class)))
				.willReturn(Optional.of(new GoogleAuthenticationProof(
						attempt.getAttemptId(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB,
						null, "subject-1", "google@example.com", proofExpiresAt)));
		var proof = service.exchange(attempt.getAttemptId(), completionCode, CLIENT_VERIFIER,
				GoogleAuthenticationPurpose.LOGIN, null);
		assertThat(proof.googleProofToken()).isNotBlank();
		assertThat(proof.expiresAt()).isEqualTo(proofExpiresAt);
		assertThat(proof.expiresAt()).isAfter(attempt.getAttemptExpiresAt());
	}

	@Test
	@DisplayName("보호된 시도는 로그인한 회원 ID에 결합한다")
	void bindsProtectedAttemptToAuthenticatedMember() {
		startAttempt(GoogleAuthenticationPurpose.LINK, "user-1");
		assertThat(attemptRef.get().getUserId()).isEqualTo("user-1");
		assertThatThrownBy(() -> service.start(GoogleAuthenticationPurpose.INITIAL_PASSWORD,
				GoogleAuthenticationClient.WEB, CLIENT_CHALLENGE, "state", null))
				.isInstanceOf(GoogleAuthException.class)
				.satisfies(exception -> assertThat(((GoogleAuthException) exception).code())
						.isEqualTo("GOOGLE_CREDENTIAL_INVALID"));
	}

	@Test
	@DisplayName("잘못된 회원은 보호 증거를 교환하지 못하고 올바른 회원은 재로그인 후 교환할 수 있다")
	void bindsProtectedProofExchangeToAuthenticatedMember() {
		GoogleAuthenticationAttempt attempt = startAttempt(GoogleAuthenticationPurpose.LINK, "user-1");
		String oidcState = capturedOidcState();
		given(store.claimCallbackByOidcStateHash(GoogleCredentialCryptography.sha256Hex(oidcState)))
				.willReturn(Optional.of(attempt));
		given(oidc.exchangeAuthorizationCode("provider-code", attempt.getOidcPkceVerifier(), attempt.getNonce()))
				.willReturn(new GoogleOidcIdentity("subject-1", "google@example.com"));
		given(store.completeCallback(eq(attempt.getAttemptId()), anyString(), any(GoogleOidcIdentity.class), any(LocalDateTime.class)))
				.willReturn(true);
		URI redirect = service.handle(oidcState, "provider-code", null);
		String completionCode = org.springframework.web.util.UriComponentsBuilder.fromUri(redirect).build()
				.getQueryParams().getFirst("completionCode");

		given(store.exchangeCompletionCode(eq(attempt.getAttemptId()), anyString(), eq(CLIENT_CHALLENGE),
				eq(null), eq("user-2"), anyString(), any(LocalDateTime.class))).willReturn(Optional.empty());
		assertThatThrownBy(() -> service.exchange(attempt.getAttemptId(), completionCode, CLIENT_VERIFIER, null, "user-2"))
				.isInstanceOf(GoogleAuthException.class);

		LocalDateTime expiry = LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC).plusMinutes(5);
		given(store.exchangeCompletionCode(eq(attempt.getAttemptId()), anyString(), eq(CLIENT_CHALLENGE),
				eq(null), eq("user-1"), anyString(), any(LocalDateTime.class))).willReturn(Optional.of(
					new GoogleAuthenticationProof(attempt.getAttemptId(), GoogleAuthenticationPurpose.LINK,
							GoogleAuthenticationClient.WEB, "user-1", "subject-1", "google@example.com", expiry)));
		assertThat(service.exchange(attempt.getAttemptId(), completionCode, CLIENT_VERIFIER, null, "user-1").expiresAt())
				.isEqualTo(expiry);
	}

	@Test
	@DisplayName("Google 취소 callback은 시도를 무효화하고 고정 callback에 취소만 전달한다")
	void cancelsProviderAttemptWithoutReturningCredentials() {
		GoogleAuthenticationAttempt attempt = startAttempt(GoogleAuthenticationPurpose.LOGIN, null);
		String oidcState = capturedOidcState();
		given(store.claimCallbackByOidcStateHash(GoogleCredentialCryptography.sha256Hex(oidcState)))
				.willReturn(Optional.of(attempt));

		URI redirect = service.handle(oidcState, null, "access_denied");

		then(store).should().terminateCallback(attempt.getAttemptId());
		var query = org.springframework.web.util.UriComponentsBuilder.fromUri(redirect).build().getQueryParams();
		assertThat(query.getFirst("errorCode")).isEqualTo("GOOGLE_CANCELLED");
		assertThat(query.getFirst("completionCode")).isNull();
	}

	@Test
	@DisplayName("callback 시도가 정확히 만료되면 종료 후 잘못된 요청으로 거절한다")
	void rejectsCallbackAtAttemptExpiryWithoutCallingProviderOrRedirecting() {
		assertExpiredCallbackRejected(Duration.ZERO);
	}

	@Test
	@DisplayName("callback 시도가 만료된 뒤면 종료 후 잘못된 요청으로 거절한다")
	void rejectsCallbackAfterAttemptExpiryWithoutCallingProviderOrRedirecting() {
		assertExpiredCallbackRejected(Duration.ofMillis(1));
	}

	@Test
	@DisplayName("Web callback origin이 없으면 OIDC 요청과 시도 저장 전에 사용할 수 없음으로 거절한다")
	void rejectsMissingWebOriginBeforeOidcOrAttemptPersistence() {
		assertWebCallbackConfigurationRejected("");
	}

	@Test
	@DisplayName("잘못된 Web callback origin은 OIDC 요청과 시도 저장 전에 사용할 수 없음으로 거절한다")
	void rejectsInvalidWebOriginBeforeOidcOrAttemptPersistence() {
		assertWebCallbackConfigurationRejected("https://app.example.com/auth/google/callback");
	}

	@Test
	@DisplayName("Mobile 시도는 Web origin 설정 없이 계속할 수 있다")
	void startsMobileAttemptWithoutWebOrigin() {
		GoogleAuthClientCallbackProperties properties = new GoogleAuthClientCallbackProperties();
		GoogleAuthenticationLifecycleService mobileService = serviceWithCallbackProperties(properties);
		given(availability.isEnabled()).willReturn(true);
		given(oidc.createAuthorizationUrl(anyString(), anyString(), anyString()))
				.willReturn("https://accounts.google.com/auth");
		doAnswer(invocation -> {
			attemptRef.set(invocation.getArgument(0));
			return null;
		}).when(store).saveAttempt(any(GoogleAuthenticationAttempt.class));

		var result = mobileService.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.MOBILE,
				CLIENT_CHALLENGE, "client-state", null);

		assertThat(result.authorizationUrl()).isEqualTo("https://accounts.google.com/auth");
		then(oidc).should().createAuthorizationUrl(anyString(), anyString(), anyString());
		then(store).should().saveAttempt(any(GoogleAuthenticationAttempt.class));

		GoogleAuthenticationAttempt attempt = attemptRef.get();
		String oidcState = capturedOidcState();
		given(store.claimCallbackByOidcStateHash(GoogleCredentialCryptography.sha256Hex(oidcState)))
				.willReturn(Optional.of(attempt));
		given(oidc.exchangeAuthorizationCode("provider-code", attempt.getOidcPkceVerifier(), attempt.getNonce()))
				.willReturn(new GoogleOidcIdentity("subject-1", "google@example.com"));
		given(store.completeCallback(eq(attempt.getAttemptId()), anyString(), any(GoogleOidcIdentity.class), any(LocalDateTime.class)))
				.willReturn(true);

		URI redirect = mobileService.handle(oidcState, "provider-code", null);

		assertThat(redirect.toASCIIString()).startsWith("pikume://auth/google/callback?");
	}

	@Test
	@DisplayName("취소 검증은 Redis 조건 연산으로 전달한다")
	void cancelsAttemptWithS256Challenge() {
		given(store.cancelAttempt("attempt-1", CLIENT_CHALLENGE))
				.willReturn(GoogleAuthenticationCancellationResult.CANCELLED);

		service.cancel("attempt-1", CLIENT_VERIFIER);

		then(store).should().cancelAttempt("attempt-1", CLIENT_CHALLENGE);
	}

	@Test
	@DisplayName("Google 비활성 상태에서는 Redis에 시도를 저장하지 않는다")
	void doesNotPersistAttemptWhenFeatureIsDisabled() {
		given(availability.isEnabled()).willReturn(false);

		assertThatThrownBy(() -> service.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB,
				CLIENT_CHALLENGE, "client-state", null))
				.isInstanceOf(GoogleAuthException.class);
		then(store).should(never()).saveAttempt(any(GoogleAuthenticationAttempt.class));
	}

	private GoogleAuthenticationAttempt startAttempt(GoogleAuthenticationPurpose purpose, String userId) {
		given(availability.isEnabled()).willReturn(true);
		given(oidc.createAuthorizationUrl(anyString(), anyString(), anyString()))
				.willReturn("https://accounts.google.com/auth");
		doAnswer(invocation -> {
			attemptRef.set(invocation.getArgument(0));
			return null;
		}).when(store).saveAttempt(any(GoogleAuthenticationAttempt.class));
		service.start(purpose, GoogleAuthenticationClient.WEB, CLIENT_CHALLENGE, "client-state", userId);
		return attemptRef.get();
	}

	private String capturedOidcState() {
		ArgumentCaptor<String> state = ArgumentCaptor.forClass(String.class);
		verify(oidc).createAuthorizationUrl(state.capture(), anyString(), anyString());
		return state.getValue();
	}

	private void assertExpiredCallbackRejected(Duration afterExpiry) {
		GoogleAuthenticationAttempt attempt = startAttempt(GoogleAuthenticationPurpose.LOGIN, null);
		String oidcState = capturedOidcState();
		given(store.claimCallbackByOidcStateHash(GoogleCredentialCryptography.sha256Hex(oidcState)))
				.willReturn(Optional.of(attempt));
		GoogleAuthenticationClientCallbackPort callbackSpy = spy(callbackAdapter());
		GoogleAuthenticationLifecycleService callbackService = new GoogleAuthenticationLifecycleService(
				store, availability, oidc, callbackSpy, clock);
		clock.set(attempt.getAttemptExpiresAt().toInstant(ZoneOffset.UTC).plus(afterExpiry));

		assertThatThrownBy(() -> callbackService.handle(oidcState, "provider-code", null))
				.isInstanceOf(GoogleAuthException.class)
				.satisfies(exception -> assertThat(((GoogleAuthException) exception).code())
						.isEqualTo("GOOGLE_INVALID_REQUEST"));

		then(store).should().terminateCallback(attempt.getAttemptId());
		then(oidc).should(never()).exchangeAuthorizationCode(anyString(), anyString(), anyString());
		then(callbackSpy).should(never()).errorRedirect(any(), anyString(), anyString(), anyString());
	}

	private void assertWebCallbackConfigurationRejected(String webOrigin) {
		GoogleAuthClientCallbackProperties properties = new GoogleAuthClientCallbackProperties();
		properties.setWebOrigin(webOrigin);
		GoogleAuthenticationLifecycleService configuredService = serviceWithCallbackProperties(properties);
		given(availability.isEnabled()).willReturn(true);

		assertThatThrownBy(() -> configuredService.start(GoogleAuthenticationPurpose.LOGIN,
				GoogleAuthenticationClient.WEB, CLIENT_CHALLENGE, "client-state", null))
				.isInstanceOf(GoogleAuthException.class)
				.satisfies(exception -> assertThat(((GoogleAuthException) exception).code())
						.isEqualTo("GOOGLE_UNAVAILABLE"));

		then(oidc).should(never()).createAuthorizationUrl(anyString(), anyString(), anyString());
		then(store).should(never()).saveAttempt(any(GoogleAuthenticationAttempt.class));
	}

	private GoogleAuthenticationLifecycleService serviceWithCallbackProperties(
			GoogleAuthClientCallbackProperties properties) {
		return new GoogleAuthenticationLifecycleService(store, availability, oidc,
				new GoogleAuthenticationClientCallbackAdapter(properties), clock);
	}

	private static GoogleAuthenticationClientCallbackPort callbackAdapter() {
		GoogleAuthClientCallbackProperties properties = new GoogleAuthClientCallbackProperties();
		properties.setWebOrigin("https://app.example.com");
		return new GoogleAuthenticationClientCallbackAdapter(properties);
	}

	private static final class MutableClock extends Clock {
		private final AtomicReference<Instant> instant;

		private MutableClock(Instant instant) { this.instant = new AtomicReference<>(instant); }
		private void advance(Duration duration) { instant.updateAndGet(current -> current.plus(duration)); }
		private void set(Instant value) { instant.set(value); }
		@Override public ZoneId getZone() { return ZoneOffset.UTC; }
		@Override public Clock withZone(ZoneId zone) { return this; }
		@Override public Instant instant() { return instant.get(); }
	}
}
