package com.pikume.back.user.auth.adapter.in.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.testsupport.UserPrincipalFixture;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationAvailabilityPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationClientCallbackPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationStorePort;
import com.pikume.back.user.auth.application.port.out.GoogleOidcAuthenticationPort;
import com.pikume.back.user.auth.application.service.GoogleAuthenticationLifecycleService;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationProof;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationAttempt;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;
import org.mockito.ArgumentCaptor;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;

import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("GoogleProtectedAuthenticationController")
class GoogleProtectedAuthenticationControllerTest {

	private static final String ATTEMPT_ID = "00000000-0000-0000-0000-000000000001";
	private static final String COMPLETION_CODE = "c".repeat(43);
	private static final String VERIFIER = "v".repeat(43);
	private static final String USER_ID = "user-1";
	private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

	private final ObjectMapper objectMapper = new ObjectMapper();
	private final GoogleAuthenticationStorePort store = mock(GoogleAuthenticationStorePort.class);
	private final GoogleAuthenticationAvailabilityPort availability = mock(GoogleAuthenticationAvailabilityPort.class);
	private final GoogleOidcAuthenticationPort oidc = mock(GoogleOidcAuthenticationPort.class);
	private final GoogleAuthenticationClientCallbackPort callback = mock(GoogleAuthenticationClientCallbackPort.class);
	private final GoogleAuthenticationLifecycleService lifecycle = new GoogleAuthenticationLifecycleService(
			store, availability, oidc, callback, Clock.fixed(NOW, ZoneOffset.UTC));
	private final MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
			new GoogleProtectedAuthenticationController(lifecycle, lifecycle))
			.setControllerAdvice(new GoogleAuthExceptionHandler(new ProblemDetailFactory()))
			.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
			.build();

	@AfterEach
	void clearAuthentication() {
		SecurityContextHolder.clearContext();
	}

	@Test
	@DisplayName("로그인한 회원 ID를 보호된 Google 인증 시도에 결합한다")
	void startsProtectedAttemptForAuthenticatedMember() throws Exception {
		given(availability.isEnabled()).willReturn(true);
		given(oidc.createAuthorizationUrl(org.mockito.ArgumentMatchers.anyString(),
				org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
				.willReturn("https://accounts.google.com/auth");
		String challenge = s256(VERIFIER);
		setAuthenticatedPrincipal(USER_ID);

		mockMvc.perform(post("/api/users/me/auth/google/attempts")
					.contentType(MediaType.APPLICATION_JSON)
					.content(objectMapper.writeValueAsString(new AttemptRequest(
							GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB,
							challenge, "client-state"))))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.attemptId").isNotEmpty())
				.andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));

		ArgumentCaptor<GoogleAuthenticationAttempt> attempt = ArgumentCaptor.forClass(GoogleAuthenticationAttempt.class);
		then(store).should().saveAttempt(attempt.capture());
		assertThat(attempt.getValue().getUserId()).isEqualTo(USER_ID);
	}

	@Test
	@DisplayName("protected proof endpoint exchanges LINK and INITIAL_PASSWORD proofs for the same logged-in member")
	void exchangesProtectedProofsForAuthenticatedMember() throws Exception {
		given(availability.isEnabled()).willReturn(true);
		LocalDateTime expiry = LocalDateTime.ofInstant(NOW, ZoneOffset.UTC).plusMinutes(5);
		given(store.exchangeCompletionCode(eq(ATTEMPT_ID), anyString(), eq(s256(VERIFIER)), eq(null),
				eq(USER_ID), anyString(), any(LocalDateTime.class)))
				.willReturn(Optional.of(proof(GoogleAuthenticationPurpose.LINK, expiry)))
				.willReturn(Optional.of(proof(GoogleAuthenticationPurpose.INITIAL_PASSWORD, expiry)));

		for (int index = 0; index < 2; index++) {
			setAuthenticatedPrincipal(USER_ID);

			mockMvc.perform(post("/api/users/me/auth/google/proofs")
						.contentType(MediaType.APPLICATION_JSON)
						.content(proofRequest()))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.googleProofToken").isNotEmpty())
					.andExpect(jsonPath("$.expiresAt").isNotEmpty())
					.andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));

		}
		then(store).should(times(2)).exchangeCompletionCode(eq(ATTEMPT_ID), anyString(), eq(s256(VERIFIER)), eq(null),
				eq(USER_ID), anyString(), any(LocalDateTime.class));
	}

	@Test
	@DisplayName("다른 회원의 보호 증거 교환은 401로 거절하고 완료 코드를 보존한다")
	void rejectsProofForDifferentMemberWithoutConsumingCompletionCode() throws Exception {
		given(availability.isEnabled()).willReturn(true);
		given(store.exchangeCompletionCode(eq(ATTEMPT_ID), anyString(), eq(s256(VERIFIER)), eq(null),
				eq("user-2"), anyString(), any(LocalDateTime.class))).willReturn(Optional.empty());
		setAuthenticatedPrincipal("user-2");

		mockMvc.perform(post("/api/users/me/auth/google/proofs")
					.contentType(MediaType.APPLICATION_JSON)
					.content(proofRequest()))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GOOGLE_CREDENTIAL_INVALID"))
				.andExpect(header().doesNotExist("Authorization"))
				.andExpect(header().doesNotExist("Set-Cookie"));

		then(store).should().exchangeCompletionCode(eq(ATTEMPT_ID), anyString(), eq(s256(VERIFIER)), eq(null),
				eq("user-2"), anyString(), any(LocalDateTime.class));
	}

	@Test
	@DisplayName("protected proof endpoint rejects LOGIN-purpose proof")
	void rejectsLoginProofOnProtectedEndpoint() throws Exception {
		given(availability.isEnabled()).willReturn(true);
		given(store.exchangeCompletionCode(eq(ATTEMPT_ID), anyString(), eq(s256(VERIFIER)), eq(null),
				eq(USER_ID), anyString(), any(LocalDateTime.class))).willReturn(Optional.empty());
		setAuthenticatedPrincipal(USER_ID);

		mockMvc.perform(post("/api/users/me/auth/google/proofs")
					.contentType(MediaType.APPLICATION_JSON)
					.content(proofRequest()))
				.andExpect(status().isUnauthorized())
				.andExpect(jsonPath("$.code").value("GOOGLE_CREDENTIAL_INVALID"))
				.andExpect(header().doesNotExist("Authorization"))
				.andExpect(header().doesNotExist("Set-Cookie"));

	}

	private GoogleAuthenticationProof proof(GoogleAuthenticationPurpose purpose, LocalDateTime expiry) {
		return new GoogleAuthenticationProof(ATTEMPT_ID, purpose, GoogleAuthenticationClient.WEB,
				USER_ID, "google-sub", "google@example.com", expiry);
	}

	private String proofRequest() throws Exception {
		return objectMapper.writeValueAsString(new ProofRequest(ATTEMPT_ID, COMPLETION_CODE, VERIFIER));
	}

	private void setAuthenticatedPrincipal(String userId) {
		UserPrincipal principal = UserPrincipalFixture.create(userId, "pikume");
		SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
				principal, null, principal.getAuthorities()));
	}

	private static String s256(String value) {
		return Base64.getUrlEncoder().withoutPadding().encodeToString(
				MessageDigestHolder.digest(value));
	}

	private record AttemptRequest(
			GoogleAuthenticationPurpose purpose,
			GoogleAuthenticationClient client,
			String codeChallenge,
			String state) { }

	private record ProofRequest(String attemptId, String completionCode, String verifier) { }

	private static final class MessageDigestHolder {
		private static byte[] digest(String value) {
			try {
				return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
			} catch (NoSuchAlgorithmException impossible) {
				throw new AssertionError(impossible);
			}
		}
	}
}
