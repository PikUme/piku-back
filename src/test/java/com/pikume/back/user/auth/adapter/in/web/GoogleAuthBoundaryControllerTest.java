package com.pikume.back.user.auth.adapter.in.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.global.exception.GlobalExceptionHandler;
import com.pikume.back.global.exception.ProblemDetailFallbackExceptionResolver;
import com.pikume.back.global.notification.DiscordWebhookService;
import com.pikume.back.user.auth.adapter.in.web.dto.request.GoogleLoginAuthenticationAttemptRequest;
import com.pikume.back.user.auth.adapter.out.config.GoogleAuthClientCallbackProperties;
import com.pikume.back.user.auth.adapter.out.config.GoogleAuthenticationClientCallbackAdapter;
import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.testsupport.UserPrincipalFixture;
import com.pikume.back.user.auth.application.port.in.CancelGoogleAuthenticationAttemptUseCase;
import com.pikume.back.user.auth.application.port.in.ExchangeGoogleAuthenticationProofUseCase;
import com.pikume.back.user.auth.application.port.in.HandleGoogleAuthenticationCallbackUseCase;
import com.pikume.back.user.auth.application.port.in.StartGoogleAuthenticationAttemptUseCase;
import com.pikume.back.user.auth.application.port.in.QueryAuthenticationMethodsUseCase;
import com.pikume.back.user.auth.application.model.GoogleAuthenticationCancellationResult;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationStorePort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationAvailabilityPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationClientCallbackPort;
import com.pikume.back.user.auth.application.port.out.GoogleOidcAuthenticationPort;
import com.pikume.back.user.auth.application.service.GoogleAuthenticationLifecycleService;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticApplicationContext;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@DisplayName("Google authentication API boundaries")
class GoogleAuthBoundaryControllerTest {

	private static final String ATTEMPT_ID = "00000000-0000-0000-0000-000000000001";
	private static final String VERIFIER = "v".repeat(43);

	@Test
	@DisplayName("cancel endpoint accepts the original verifier after logout")
	void cancelsProtectedAttemptWithOriginalVerifier() throws Exception {
		GoogleAuthenticationStorePort store = mock(GoogleAuthenticationStorePort.class);
		given(store.cancelAttempt(ATTEMPT_ID, s256(VERIFIER)))
				.willReturn(GoogleAuthenticationCancellationResult.CANCELLED);
		GoogleAuthenticationLifecycleService lifecycle = lifecycle(store);
		MockMvc mockMvc = mvc(new GoogleAuthenticationController(
				lifecycle, lifecycle, lifecycle, lifecycle));

		mockMvc.perform(post("/api/auth/google/attempts/" + ATTEMPT_ID + "/cancel")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"verifier\":\"" + VERIFIER + "\"}"))
				.andExpect(status().isNoContent())
				.andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));

		then(store).should().cancelAttempt(ATTEMPT_ID, s256(VERIFIER));
	}

	@Test
	@DisplayName("Google 저장소 연결 장애는 Retry-After가 있는 503 Problem Details로 반환한다")
	void mapsStorageAvailabilityFailureToGoogleUnavailable() throws Exception {
		HandleGoogleAuthenticationCallbackUseCase callback = mock(HandleGoogleAuthenticationCallbackUseCase.class);
		given(callback.handle(anyString(), anyString(), any()))
				.willThrow(new DataAccessResourceFailureException("private database endpoint"));
		MockMvc mockMvc = mvc(new GoogleAuthenticationController(
				mock(StartGoogleAuthenticationAttemptUseCase.class), callback,
				mock(ExchangeGoogleAuthenticationProofUseCase.class), mock(CancelGoogleAuthenticationAttemptUseCase.class)));

		mockMvc.perform(get("/api/auth/google/callback")
					.param("state", "state")
					.param("code", "provider-code"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/google/unavailable"))
				.andExpect(jsonPath("$.code").value("GOOGLE_UNAVAILABLE"))
				.andExpect(jsonPath("$.detail").value("Google 인증을 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요."))
				.andExpect(header().string("Retry-After", "3"))
				.andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")));
	}

	@Test
	@DisplayName("Google Bean Validation 400은 GOOGLE_INVALID_REQUEST와 fieldErrors를 반환한다")
	void mapsGoogleBeanValidationFailureToGoogleProblemDetails() throws Exception {
		MockMvc mockMvc = mvc(new GoogleAuthenticationController(
				mock(StartGoogleAuthenticationAttemptUseCase.class),
				mock(HandleGoogleAuthenticationCallbackUseCase.class),
				mock(ExchangeGoogleAuthenticationProofUseCase.class),
				mock(CancelGoogleAuthenticationAttemptUseCase.class)));

		mockMvc.perform(post("/api/auth/google/attempts")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"purpose\":\"LOGIN\",\"client\":\"WEB\","
							+ "\"codeChallenge\":\"invalid\",\"state\":\"state\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/google/invalid-request"))
				.andExpect(jsonPath("$.title").value("Bad Request"))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.detail").value("요청 값이 올바르지 않습니다."))
				.andExpect(jsonPath("$.instance").value("/api/auth/google/attempts"))
				.andExpect(jsonPath("$.code").value("GOOGLE_INVALID_REQUEST"))
				.andExpect(jsonPath("$.fieldErrors.codeChallenge").exists());
	}

	@Test
	@DisplayName("Google JSON 파싱 400은 GOOGLE_INVALID_REQUEST를 포함한다")
	void mapsGoogleJsonParsingFailureToGoogleProblemDetails() throws Exception {
		MockMvc mockMvc = mvc(new GoogleAuthenticationController(
				mock(StartGoogleAuthenticationAttemptUseCase.class),
				mock(HandleGoogleAuthenticationCallbackUseCase.class),
				mock(ExchangeGoogleAuthenticationProofUseCase.class),
				mock(CancelGoogleAuthenticationAttemptUseCase.class)));

		mockMvc.perform(post("/api/auth/google/attempts")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"purpose\":"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/google/invalid-request"))
				.andExpect(jsonPath("$.title").value("Bad Request"))
				.andExpect(jsonPath("$.status").value(400))
				.andExpect(jsonPath("$.detail").value("요청 본문을 해석할 수 없습니다."))
				.andExpect(jsonPath("$.fieldErrors").doesNotExist())
				.andExpect(jsonPath("$.instance").value("/api/auth/google/attempts"))
				.andExpect(jsonPath("$.code").value("GOOGLE_INVALID_REQUEST"));
	}

	@Test
	@DisplayName("Google 전용 validation advice는 일반 API 오류 형식을 덮지 않는다")
	void keepsGeneralApiValidationOutOfGoogleAdvice() throws Exception {
		ProblemDetailFactory factory = new ProblemDetailFactory();
		MockMvc mockMvc = MockMvcBuilders.standaloneSetup(new GenericValidationController())
				.setControllerAdvice(
						new GoogleAuthExceptionHandler(factory),
						new GlobalExceptionHandler(Optional.empty(), factory))
				.build();

		mockMvc.perform(post("/api/auth/login")
					.contentType(MediaType.APPLICATION_JSON)
					.content("{\"purpose\":\"LOGIN\",\"client\":\"WEB\","
							+ "\"codeChallenge\":\"invalid\",\"state\":\"state\"}"))
				.andExpect(status().isBadRequest())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/validation/invalid-request"))
				.andExpect(jsonPath("$.code").doesNotExist())
				.andExpect(jsonPath("$.fieldErrors.codeChallenge").exists());
	}

	@Test
	@DisplayName("DB connection failure wrapped by transaction start maps to Google unavailable")
	void mapsKnownTransactionStartConnectionFailureToUnavailable() throws Exception {
		HandleGoogleAuthenticationCallbackUseCase callback = mock(HandleGoogleAuthenticationCallbackUseCase.class);
		given(callback.handle(anyString(), anyString(), any()))
				.willThrow(new CannotCreateTransactionException(
						"cannot begin transaction", new DataAccessResourceFailureException("connection unavailable")));
		MockMvc mockMvc = mvc(new GoogleAuthenticationController(
				mock(StartGoogleAuthenticationAttemptUseCase.class), callback,
				mock(ExchangeGoogleAuthenticationProofUseCase.class), mock(CancelGoogleAuthenticationAttemptUseCase.class)));

		mockMvc.perform(get("/api/auth/google/callback").param("state", "state").param("code", "code"))
				.andExpect(status().isServiceUnavailable())
				.andExpect(jsonPath("$.code").value("GOOGLE_UNAVAILABLE"))
				.andExpect(header().string("Retry-After", "3"));
	}

	@Test
	@DisplayName("비가용성이 아닌 transaction wrapper는 기존 fallback 오류 보고 경로를 유지한다")
	void reportsUnknownTransactionWrapperThroughCommonFallback() throws Exception {
		HandleGoogleAuthenticationCallbackUseCase callback = mock(HandleGoogleAuthenticationCallbackUseCase.class);
		given(callback.handle(anyString(), anyString(), any()))
				.willThrow(new CannotCreateTransactionException(
						"cannot begin transaction", new IllegalStateException("transaction configuration defect")));
		DiscordWebhookService reporter = mock(DiscordWebhookService.class);
		MockMvc mockMvc = fallbackMvc(new GoogleAuthenticationController(
				mock(StartGoogleAuthenticationAttemptUseCase.class), callback,
				mock(ExchangeGoogleAuthenticationProofUseCase.class), mock(CancelGoogleAuthenticationAttemptUseCase.class)), reporter);

		mockMvc.perform(get("/api/auth/google/callback").param("state", "state").param("code", "code"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.code").doesNotExist())
				.andExpect(jsonPath("$.detail").value("서버에 오류가 발생했습니다."));
		then(reporter).should().sendExceptionNotification(any(Exception.class), any());
	}

	@Test
	@DisplayName("예상하지 못한 데이터 무결성 오류는 충돌 정책으로 숨기지 않는다")
	void doesNotMisclassifyUnknownIntegrityFailureAsConflict() throws Exception {
		HandleGoogleAuthenticationCallbackUseCase callback = mock(HandleGoogleAuthenticationCallbackUseCase.class);
		given(callback.handle(anyString(), anyString(), any()))
				.willThrow(new DataIntegrityViolationException("unique key details"));
		DiscordWebhookService reporter = mock(DiscordWebhookService.class);
		MockMvc mockMvc = fallbackMvc(new GoogleAuthenticationController(
				mock(StartGoogleAuthenticationAttemptUseCase.class), callback,
				mock(ExchangeGoogleAuthenticationProofUseCase.class), mock(CancelGoogleAuthenticationAttemptUseCase.class)), reporter);

		mockMvc.perform(get("/api/auth/google/callback").param("state", "state").param("code", "code"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/common/internal-server-error"))
				.andExpect(jsonPath("$.code").doesNotExist())
				.andExpect(jsonPath("$.detail").value("서버에 오류가 발생했습니다."));
		then(reporter).should().sendExceptionNotification(any(Exception.class), any());
	}

	@Test
	@DisplayName("비재시성 저장소 결함은 재시도 가능한 GOOGLE_UNAVAILABLE로 가장하지 않는다")
	void keepsUnexpectedDataAccessFailureAsInternalServerError() throws Exception {
		HandleGoogleAuthenticationCallbackUseCase callback = mock(HandleGoogleAuthenticationCallbackUseCase.class);
		given(callback.handle(anyString(), anyString(), any()))
				.willThrow(new InvalidDataAccessApiUsageException("query binding defect"));
		DiscordWebhookService reporter = mock(DiscordWebhookService.class);
		MockMvc mockMvc = fallbackMvc(new GoogleAuthenticationController(
				mock(StartGoogleAuthenticationAttemptUseCase.class), callback,
				mock(ExchangeGoogleAuthenticationProofUseCase.class), mock(CancelGoogleAuthenticationAttemptUseCase.class)), reporter);

		mockMvc.perform(get("/api/auth/google/callback").param("state", "state").param("code", "code"))
				.andExpect(status().isInternalServerError())
				.andExpect(jsonPath("$.type").value("https://api.pikume.com/problems/common/internal-server-error"))
				.andExpect(jsonPath("$.code").doesNotExist());
		then(reporter).should().sendExceptionNotification(any(Exception.class), any());
	}

	@Test
	@DisplayName("인증 수단 조회의 DB 연결 장애도 공통 Google unavailable 계약을 사용한다")
	void mapsAuthenticationMethodsStorageFailureToGoogleUnavailable() throws Exception {
		QueryAuthenticationMethodsUseCase query = mock(QueryAuthenticationMethodsUseCase.class);
		given(query.queryAuthenticationMethods("user-1"))
				.willThrow(new DataAccessResourceFailureException("private database endpoint"));
		MockMvc mockMvc = mvc(new GoogleAuthenticationMethodsController(query));
		UserPrincipal principal = UserPrincipalFixture.create("user-1", "pikume");
		SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
				principal, null, principal.getAuthorities()));

		try {
			mockMvc.perform(get("/api/users/me/auth/methods"))
					.andExpect(status().isServiceUnavailable())
					.andExpect(jsonPath("$.code").value("GOOGLE_UNAVAILABLE"))
					.andExpect(header().string("Retry-After", "3"))
					.andExpect(header().doesNotExist("Set-Cookie"));
		} finally {
			SecurityContextHolder.clearContext();
		}
	}

	@Test
	@DisplayName("success·error redirect의 client state는 HTTP Location 왕복 후 원문을 유지한다")
	void preservesReservedClientStateAcrossHttpRedirects() throws Exception {
		String clientState = "a+b&next=x#frag";
		GoogleAuthClientCallbackProperties properties = new GoogleAuthClientCallbackProperties();
		properties.setWebOrigin("https://app.example.com");
		GoogleAuthenticationClientCallbackAdapter redirects = new GoogleAuthenticationClientCallbackAdapter(properties);
		HandleGoogleAuthenticationCallbackUseCase callback = mock(HandleGoogleAuthenticationCallbackUseCase.class);
		given(callback.handle(anyString(), org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.isNull()))
				.willReturn(redirects.successRedirect(GoogleAuthenticationClient.WEB, ATTEMPT_ID, "completion", clientState))
				.willReturn(redirects.errorRedirect(GoogleAuthenticationClient.WEB, ATTEMPT_ID, clientState, "GOOGLE_CANCELLED"));
		MockMvc mockMvc = mvc(new GoogleAuthenticationController(
				mock(StartGoogleAuthenticationAttemptUseCase.class), callback,
				mock(ExchangeGoogleAuthenticationProofUseCase.class), mock(CancelGoogleAuthenticationAttemptUseCase.class)));

		for (String outcome : new String[] { "SUCCESS", "ERROR" }) {
			String location = mockMvc.perform(get("/api/auth/google/callback").param("state", "oidc-state"))
					.andExpect(status().isFound())
					.andReturn().getResponse().getHeader("Location");
			URI uri = URI.create(location);
			assertThat(location).contains("state=a%2Bb%26next%3Dx%23frag");
			String stateParameter = java.util.Arrays.stream(uri.getRawQuery().split("&"))
					.filter(part -> part.startsWith("state="))
					.findFirst().orElseThrow().substring("state=".length());
			assertThat(URLDecoder.decode(stateParameter, StandardCharsets.UTF_8)).isEqualTo(clientState);
			assertThat(uri.getRawQuery()).contains("outcome=" + outcome);
		}
	}

	private static MockMvc mvc(Object controller) {
		return MockMvcBuilders.standaloneSetup(controller)
				.setControllerAdvice(new GoogleAuthExceptionHandler(new ProblemDetailFactory()))
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
				.build();
	}

	@RestController
	static class GenericValidationController {
		@PostMapping("/api/auth/login")
		public void validate(@Valid @RequestBody GoogleLoginAuthenticationAttemptRequest request) {
		}
	}

	private static MockMvc fallbackMvc(Object controller, DiscordWebhookService reporter) {
		ProblemDetailFactory factory = new ProblemDetailFactory();
		StaticApplicationContext context = new StaticApplicationContext();
		context.getBeanFactory().registerSingleton("googleAuthExceptionHandler", new GoogleAuthExceptionHandler(factory));
		context.refresh();
		ExceptionHandlerExceptionResolver adviceResolver = new ExceptionHandlerExceptionResolver();
		adviceResolver.setApplicationContext(context);
		adviceResolver.afterPropertiesSet();
		return MockMvcBuilders.standaloneSetup(controller)
				.setHandlerExceptionResolvers(
						adviceResolver,
						new ProblemDetailFallbackExceptionResolver(new ObjectMapper(), factory, Optional.of(reporter)))
				.setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
				.build();
	}

	private static GoogleAuthenticationLifecycleService lifecycle(GoogleAuthenticationStorePort store) {
		return new GoogleAuthenticationLifecycleService(
				store,
				mock(GoogleAuthenticationAvailabilityPort.class),
				mock(GoogleOidcAuthenticationPort.class),
				mock(GoogleAuthenticationClientCallbackPort.class),
				Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));
	}

	private static String s256(String value) {
		try {
			return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
					java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
		} catch (java.security.NoSuchAlgorithmException impossible) {
			throw new AssertionError(impossible);
		}
	}
}
