package com.pikume.back.security.adapter.in.web;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import com.pikume.back.global.error.ProblemDetailFactory;
import com.pikume.back.security.adapter.out.token.JwtTokenProvider;
import com.pikume.back.security.principal.UserPrincipal;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.application.dto.UserAvatarReference;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.transaction.CannotCreateTransactionException;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
@DisplayName("BearerTokenAuthenticationFilter")
class BearerTokenAuthenticationFilterTest {

	@Mock private JwtTokenProvider jwtTokenProvider;
	@Mock private QueryUserIdentityUseCase queryUserIdentityUseCase;
	@Mock private AuthenticationEntryPoint authenticationEntryPoint;
	@Mock private FilterChain filterChain;
	private BearerTokenAuthenticationFilter authenticationFilter;
	private ObjectMapper objectMapper;

	@BeforeEach
	void setUp() {
		objectMapper = JsonMapper.builder().addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class).build();
		authenticationFilter = new BearerTokenAuthenticationFilter(
				jwtTokenProvider,
				queryUserIdentityUseCase,
				authenticationEntryPoint,
				new SecurityProblemResponseWriter(objectMapper, new ProblemDetailFactory()));
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	@Test
	@DisplayName("Bearer Token이 없으면 인증하지 않고 다음 필터로 진행한다")
	void requestWithoutBearerTokenContinuesFilterChain() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/diary");
		MockHttpServletResponse response = new MockHttpServletResponse();

		authenticationFilter.doFilter(request, response, filterChain);

		then(filterChain).should().doFilter(request, response);
		verifyNoInteractions(jwtTokenProvider, queryUserIdentityUseCase, authenticationEntryPoint);
	}

	@Test
	@DisplayName("유효하지 않은 JWT는 인증을 거부한다")
	void invalidJwtIsRejected() throws Exception {
		MockHttpServletRequest request = bearerRequest("invalid-token");
		MockHttpServletResponse response = new MockHttpServletResponse();
		given(jwtTokenProvider.validateToken("invalid-token")).willReturn(false);
		doAnswer(invocation -> {
			((MockHttpServletResponse) invocation.getArgument(1)).setStatus(401);
			return null;
		}).when(authenticationEntryPoint).commence(any(), any(), any());

		authenticationFilter.doFilter(request, response, filterChain);

		assertThat(response.getStatus()).isEqualTo(401);
		then(authenticationEntryPoint).should()
				.commence(eq(request), eq(response), any(BadCredentialsException.class));
		then(jwtTokenProvider).should(never()).getUserIdFromToken(any());
		then(filterChain).should(never()).doFilter(any(), any());
	}

	@Test
	@DisplayName("유효한 JWT에 사용자 ID가 없으면 client IP 없이 warn으로 기록한다")
	void validJwtWithoutUserIdLogsWarnWithoutClientIp() throws Exception {
		MockHttpServletRequest request = bearerRequest("refresh-token");
		request.addHeader("X-Forwarded-For", "203.0.113.42");
		MockHttpServletResponse response = new MockHttpServletResponse();
		given(jwtTokenProvider.validateToken("refresh-token")).willReturn(true);
		given(jwtTokenProvider.getUserIdFromToken("refresh-token"))
				.willThrow(new BadCredentialsException("사용자 ID가 없는 토큰입니다."));

		Logger logger = (Logger) LoggerFactory.getLogger(BearerTokenAuthenticationFilter.class);
		ListAppender<ILoggingEvent> appender = new ListAppender<>();
		appender.start();
		logger.addAppender(appender);

		try {
			authenticationFilter.doFilter(request, response, filterChain);
		} finally {
			logger.detachAppender(appender);
		}

		assertThat(appender.list)
				.anySatisfy(event -> {
					assertThat(event.getLevel()).isEqualTo(Level.WARN);
					assertThat(event.getFormattedMessage())
							.contains("event=jwt_subject_missing")
							.contains("outcome=denied")
							.contains("reason=missing_user_id")
							.doesNotContain("clientIp")
							.doesNotContain("203.0.113.42");
				});
		then(authenticationEntryPoint).should()
				.commence(any(), any(), any());
		then(filterChain).should(never()).doFilter(any(), any());
	}

	@Test
	@DisplayName("토큰 사용자가 존재하지 않으면 인증을 거부한다")
	void tokenForMissingUserIsRejected() throws Exception {
		MockHttpServletRequest request = bearerRequest("access-token");
		MockHttpServletResponse response = new MockHttpServletResponse();
		given(jwtTokenProvider.validateToken("access-token")).willReturn(true);
		given(jwtTokenProvider.getUserIdFromToken("access-token")).willReturn("missing-user");
		given(queryUserIdentityUseCase.queryUserIdentityById("missing-user")).willReturn(Optional.empty());
		doAnswer(invocation -> {
			((MockHttpServletResponse) invocation.getArgument(1)).setStatus(401);
			return null;
		}).when(authenticationEntryPoint).commence(any(), any(), any());

		authenticationFilter.doFilter(request, response, filterChain);

		assertThat(response.getStatus()).isEqualTo(401);
		then(authenticationEntryPoint).should()
				.commence(eq(request), eq(response), any(BadCredentialsException.class));
		then(filterChain).should(never()).doFilter(any(), any());
	}

	@Test
	@DisplayName("유효한 사용자 JWT는 SecurityContext를 설정하고 다음 필터로 진행한다")
	void validUserJwtAuthenticatesAndContinuesFilterChain() throws Exception {
		MockHttpServletRequest request = bearerRequest("access-token");
		MockHttpServletResponse response = new MockHttpServletResponse();
		UserIdentityView user = new UserIdentityView(
				"user-1",
				"password",
				"nickname",
				new UserAvatarReference("avatar.webp", false, false), false);
		given(jwtTokenProvider.validateToken("access-token")).willReturn(true);
		given(jwtTokenProvider.getUserIdFromToken("access-token")).willReturn("user-1");
		given(queryUserIdentityUseCase.queryUserIdentityById("user-1")).willReturn(Optional.of(user));

		authenticationFilter.doFilter(request, response, filterChain);

		Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
		assertThat(authentication).isNotNull();
		assertThat(authentication.getPrincipal()).isInstanceOf(UserPrincipal.class);
		assertThat(((UserPrincipal) authentication.getPrincipal()).getId()).isEqualTo("user-1");
		assertThat(((UserPrincipal) authentication.getPrincipal()).isOnboardingRequired()).isFalse();
		then(filterChain).should().doFilter(request, response);
		verifyNoInteractions(authenticationEntryPoint);
	}

	@Test
	@DisplayName("Google 보호 경로에서 유효 JWT 뒤 DB 연결 장애는 503 Problem Details다")
	void mapsUserLookupConnectionFailureToGoogleUnavailableForProtectedGooglePaths() throws Exception {
		List<Endpoint> endpoints = List.of(
				new Endpoint("GET", "/api/users/me/auth/methods"),
				new Endpoint("POST", "/api/users/me/auth/google/attempts"),
				new Endpoint("POST", "/api/users/me/auth/google/proofs"),
				new Endpoint("POST", "/api/auth/google/attempts"),
				new Endpoint("POST", "/api/auth/google/proofs"),
				new Endpoint("POST", "/api/auth/google/attempts/attempt-1/cancel"),
				new Endpoint("GET", "/api/auth/google/callback"));

		for (int index = 0; index < endpoints.size(); index++) {
			if (index > 0) reset(jwtTokenProvider, queryUserIdentityUseCase, authenticationEntryPoint, filterChain);
			Endpoint endpoint = endpoints.get(index);
			MockHttpServletRequest request = bearerRequest("valid-access-token", endpoint.method(), endpoint.path());
			MockHttpServletResponse response = new MockHttpServletResponse();
			given(jwtTokenProvider.validateToken("valid-access-token")).willReturn(true);
			given(jwtTokenProvider.getUserIdFromToken("valid-access-token")).willReturn("user-1");
			given(queryUserIdentityUseCase.queryUserIdentityById("user-1"))
					.willThrow(new CannotCreateTransactionException(
							"cannot begin transaction",
							new DataAccessResourceFailureException("database connection unavailable")));

			authenticationFilter.doFilter(request, response, filterChain);

			JsonNode problem = objectMapper.readTree(response.getContentAsString());
			assertThat(response.getStatus()).isEqualTo(503);
			assertThat(response.getContentType()).startsWith("application/problem+json");
			assertThat(response.getHeader(HttpHeaders.RETRY_AFTER)).isEqualTo("3");
			assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
			assertThat(response.getHeader("Referrer-Policy")).isEqualTo("no-referrer");
			assertThat(problem.path("type").asText())
					.isEqualTo("https://api.pikume.com/problems/google/unavailable");
			assertThat(problem.path("title").asText()).isEqualTo("Service Unavailable");
			assertThat(problem.path("status").asInt()).isEqualTo(503);
			assertThat(problem.path("detail").asText())
					.isEqualTo("Google 인증을 일시적으로 사용할 수 없습니다. 잠시 후 다시 시도해 주세요.");
			assertThat(problem.path("code").asText()).isEqualTo("GOOGLE_UNAVAILABLE");
			assertThat(problem.path("instance").asText()).isEqualTo(endpoint.path());
			then(authenticationEntryPoint).should(never()).commence(any(), any(), any());
			then(filterChain).should(never()).doFilter(any(), any());
		}
	}

	@Test
	@DisplayName("일반 API의 유효 JWT DB 연결 실패는 기존 401 경로를 유지한다")
	void keepsGenericProtectedApiDatabaseFailureOnExistingUnauthorizedPath() throws Exception {
		MockHttpServletRequest request = bearerRequest("valid-access-token", "/api/diary");
		MockHttpServletResponse response = new MockHttpServletResponse();
		given(jwtTokenProvider.validateToken("valid-access-token")).willReturn(true);
		given(jwtTokenProvider.getUserIdFromToken("valid-access-token")).willReturn("user-1");
		given(queryUserIdentityUseCase.queryUserIdentityById("user-1"))
				.willThrow(new DataAccessResourceFailureException("database connection unavailable"));
		doAnswer(invocation -> {
			((MockHttpServletResponse) invocation.getArgument(1)).setStatus(401);
			return null;
		}).when(authenticationEntryPoint).commence(any(), any(), any());

		authenticationFilter.doFilter(request, response, filterChain);

		assertThat(response.getStatus()).isEqualTo(401);
		assertThat(response.getContentType()).isNull();
		then(authenticationEntryPoint).should()
				.commence(eq(request), eq(response), any(BadCredentialsException.class));
		then(filterChain).should(never()).doFilter(any(), any());
	}

	@Test
	@DisplayName("미완료 회원의 일반 API 요청은 세션을 유지한 채 409 onboarding Problem Details로 제한한다")
	void rejectsGeneralApiForOnboardingRequiredUserWithoutClearingSession() throws Exception {
		MockHttpServletRequest request = bearerRequest("access-token", "/api/users/profile");
		MockHttpServletResponse response = new MockHttpServletResponse();
		given(jwtTokenProvider.validateToken("access-token")).willReturn(true);
		given(jwtTokenProvider.getUserIdFromToken("access-token")).willReturn("user-1");
		given(queryUserIdentityUseCase.queryUserIdentityById("user-1")).willReturn(Optional.of(
				new UserIdentityView(
						"user-1", null, "temporary", new UserAvatarReference("avatar.webp", false, false), true)));

		authenticationFilter.doFilter(request, response, filterChain);

		JsonNode problem = objectMapper.readTree(response.getContentAsString());
		assertThat(response.getStatus()).isEqualTo(409);
		assertThat(response.getContentType()).startsWith("application/problem+json");
		assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
		assertThat(response.getHeader(HttpHeaders.SET_COOKIE)).isNull();
		assertThat(problem.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/user/onboarding-required");
		assertThat(problem.path("title").asText()).isEqualTo("Conflict");
		assertThat(problem.path("status").asInt()).isEqualTo(409);
		assertThat(problem.path("detail").asText()).isEqualTo("가입 마무리를 완료한 뒤 이용해 주세요.");
		assertThat(problem.path("code").asText()).isEqualTo("ONBOARDING_REQUIRED");
		assertThat(problem.path("instance").asText()).isEqualTo("/api/users/profile");
		then(filterChain).should(never()).doFilter(any(), any());
		verifyNoInteractions(authenticationEntryPoint);
	}

	@Test
	@DisplayName("미완료 회원은 가입 마무리와 refresh 경로를 사용할 수 있다")
	void allowsOnboardingAndSessionLifecyclePaths() throws Exception {
		MockHttpServletRequest request = bearerRequest("access-token", "GET", "/api/users/me/onboarding");
		MockHttpServletResponse response = new MockHttpServletResponse();
		given(jwtTokenProvider.validateToken("access-token")).willReturn(true);
		given(jwtTokenProvider.getUserIdFromToken("access-token")).willReturn("user-1");
		given(queryUserIdentityUseCase.queryUserIdentityById("user-1")).willReturn(Optional.of(
				new UserIdentityView(
						"user-1", null, "temporary", new UserAvatarReference("avatar.webp", false, false), true)));

		authenticationFilter.doFilter(request, response, filterChain);

		then(filterChain).should().doFilter(request, response);
		assertThat(response.getStatus()).isEqualTo(200);
		verifyNoInteractions(authenticationEntryPoint);
		SecurityContextHolder.clearContext();
		reset(filterChain, jwtTokenProvider, queryUserIdentityUseCase);

		request = bearerRequest("refresh-token", "POST", "/api/auth/reissue");
		response = new MockHttpServletResponse();
		given(jwtTokenProvider.validateToken("refresh-token")).willReturn(true);
		given(jwtTokenProvider.getUserIdFromToken("refresh-token")).willReturn("user-1");
		given(queryUserIdentityUseCase.queryUserIdentityById("user-1")).willReturn(Optional.of(
				new UserIdentityView(
						"user-1", null, "temporary", new UserAvatarReference("avatar.webp", false, false), true)));

		authenticationFilter.doFilter(request, response, filterChain);

		then(filterChain).should().doFilter(request, response);
		assertThat(response.getStatus()).isEqualTo(200);
		SecurityContextHolder.clearContext();
		reset(filterChain, jwtTokenProvider, queryUserIdentityUseCase);

		request = bearerRequest("login-token", "POST", "/api/auth/google/attempts");
		response = new MockHttpServletResponse();
		given(jwtTokenProvider.validateToken("login-token")).willReturn(true);
		given(jwtTokenProvider.getUserIdFromToken("login-token")).willReturn("user-1");
		given(queryUserIdentityUseCase.queryUserIdentityById("user-1")).willReturn(Optional.of(
				new UserIdentityView(
						"user-1", null, "temporary", new UserAvatarReference("avatar.webp", false, false), true)));

		authenticationFilter.doFilter(request, response, filterChain);

		then(filterChain).should().doFilter(request, response);
		assertThat(response.getStatus()).isEqualTo(200);
	}

	private MockHttpServletRequest bearerRequest(String token) {
		return bearerRequest(token, "/api/auth/me");
	}

	private MockHttpServletRequest bearerRequest(String token, String path) {
		return bearerRequest(token, "GET", path);
	}

	private MockHttpServletRequest bearerRequest(String token, String method, String path) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, path);
		request.addHeader(HttpHeaders.AUTHORIZATION, AuthWebConstants.BEARER_PREFIX + token);
		return request;
	}

	private record Endpoint(String method, String path) { }
}
