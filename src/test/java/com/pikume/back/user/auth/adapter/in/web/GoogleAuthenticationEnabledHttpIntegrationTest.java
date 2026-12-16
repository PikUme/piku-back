package com.pikume.back.user.auth.adapter.in.web;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pikume.back.security.adapter.in.web.AuthWebConstants;
import com.pikume.back.security.adapter.out.persistence.RefreshTokenJpaRepository;
import com.pikume.back.testsupport.FixedCharacterCatalogIsolationConfiguration;
import com.pikume.back.user.adapter.out.persistence.UserJpaRepository;
import com.pikume.back.user.auth.application.exception.GoogleOidcAuthorizationCodeRejectedException;
import com.pikume.back.user.auth.application.exception.GoogleOidcProviderUnavailableException;
import com.pikume.back.user.auth.application.exception.InvalidGoogleOidcIdentityException;
import com.pikume.back.user.auth.application.port.out.PasswordProtectionPort;
import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;
import com.pikume.back.user.auth.application.port.out.GoogleOidcAuthenticationPort;
import com.pikume.back.user.domain.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.URI;
import java.net.URLEncoder;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"google-auth.enabled=true",
				"google-auth.client-id=google-enabled-http-test.apps.googleusercontent.com",
				"google-auth.client-secret=local-enabled-http-test-secret",
				"google-auth.backend-callback-uri=https://api.example.test/api/auth/google/callback",
				"google-auth.client-callback.web-origin=https://example.test",
				"jwt.secret=google-auth-enabled-http-test-signing-secret-minimum-32-bytes",
				"admin.otp.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
				"spring.flyway.enabled=true",
				"spring.jpa.hibernate.ddl-auto=validate"
		})
@Testcontainers
@Import({
		FixedCharacterCatalogIsolationConfiguration.class,
		GoogleAuthenticationRuntimeHttpIntegrationTest.RuntimeHttpFixtureConfiguration.class
})
@DisplayName("Enabled Google authentication HTTP integration")
class GoogleAuthenticationEnabledHttpIntegrationTest {

	private static final String PROVIDER_CODE = "provider-code-private-to-this-test";
	private static final String GOOGLE_EMAIL = "google-enabled-flow@example.test";
	private static final String CLIENT_STATE = "client-state-kept-through-redirect";
	private static final String CLIENT_VERIFIER = "client-verifier-for-google-enabled-flow-0123456789";
	private static final String AUTHORIZATION_URL = "https://accounts.google.com/o/oauth2/v2/auth";
	private static final String MEMBER_PASSWORD = "google-enabled-link-member-password";
	private static final String OWNER_EMAIL = "google-enabled-link-owner@example.test";
	private static final String OTHER_EMAIL = "google-enabled-link-other@example.test";

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
			.withDatabaseName("google_enabled_http_test")
			.withUsername("test")
			.withPassword("test");

	@Container
	private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
			.withExposedPorts(6379);

	@LocalServerPort
	private int port;

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private StringRedisTemplate redis;

	@Autowired
	private UserJpaRepository users;

	@Autowired
	private PasswordProtectionPort passwordProtection;

	@Autowired
	private RefreshTokenJpaRepository refreshSessions;

	@MockitoBean
	private GoogleOidcAuthenticationPort oidc;

	private final HttpClient http = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();

	@DynamicPropertySource
	static void configureIsolatedServices(DynamicPropertyRegistry properties) {
		properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
		properties.add("spring.datasource.username", MYSQL::getUsername);
		properties.add("spring.datasource.password", MYSQL::getPassword);
		properties.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
		properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.MySQLDialect");
		properties.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.MySQLDialect");
		properties.add("spring.data.redis.url",
				() -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
		properties.add("spring.data.redis.host", REDIS::getHost);
		properties.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
	}

	@BeforeEach
	void configureOidcBoundaryAndClearRedis() {
		var keys = redis.keys("google-auth:{auth}:*");
		if (keys != null && !keys.isEmpty()) redis.delete(keys);
		given(oidc.createAuthorizationUrl(anyString(), anyString(), anyString()))
				.willAnswer(invocation -> AUTHORIZATION_URL + "?state="
						+ URLEncoder.encode((String) invocation.getArgument(0), StandardCharsets.UTF_8));
		given(oidc.exchangeAuthorizationCode(eq(PROVIDER_CODE), anyString(), anyString()))
				.willReturn(new GoogleOidcIdentity("google-enabled-flow-subject", GOOGLE_EMAIL));
	}

	@Test
	@DisplayName("enabled real HTTP flow starts, handles callback, and exchanges proof exactly once")
	void completesGoogleAuthenticationThroughHttpAndRedis() throws Exception {
		assertThat(CLIENT_VERIFIER).matches("[A-Za-z0-9._~-]{43,128}");
		String challenge = s256Challenge(CLIENT_VERIFIER);
		Instant attemptRequestStartedAt = Instant.now();
		HttpResponse<String> started = post("/api/auth/google/attempts", Map.of(
				"purpose", "LOGIN",
				"client", "WEB",
				"codeChallenge", challenge,
				"state", CLIENT_STATE));
		Instant attemptResponseReceivedAt = Instant.now();

		assertThat(started.statusCode()).isEqualTo(HttpStatus.OK.value());
		JsonNode startBody = objectMapper.readTree(started.body());
		String attemptExpiresAtValue = startBody.path("expiresAt").asText(null);
		assertThat(attemptExpiresAtValue).isNotNull().endsWith("Z");
		Instant attemptExpiresAt = Instant.parse(attemptExpiresAtValue);
		assertFiveMinuteExpiry(attemptExpiresAt, attemptRequestStartedAt, attemptResponseReceivedAt);
		String attemptId = startBody.path("attemptId").asText();
		String authorizationUrl = startBody.path("authorizationUrl").asText();
		String oidcState = query(URI.create(authorizationUrl)).get("state");
		assertThat(attemptId).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
		assertThat(authorizationUrl).startsWith(AUTHORIZATION_URL);
		assertThat(oidcState).isNotBlank();
		assertThat(redis.keys("google-auth:{auth}:*")).isNotEmpty();

		String callbackPath = "/api/auth/google/callback?state="
				+ URLEncoder.encode(oidcState, StandardCharsets.UTF_8)
				+ "&code=" + URLEncoder.encode(PROVIDER_CODE, StandardCharsets.UTF_8);
		HttpResponse<String> head = http.send(
				HttpRequest.newBuilder(uri(callbackPath)).method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
				HttpResponse.BodyHandlers.ofString());
		assertThat(head.statusCode()).isEqualTo(HttpStatus.OK.value());
		assertThat(head.body()).isEmpty();
		assertThat(head.headers().firstValue(HttpHeaders.CACHE_CONTROL)).contains("no-store");
		assertThat(head.headers().firstValue(HttpHeaders.LOCATION)).isEmpty();

		HttpResponse<String> callback = get(callbackPath);
		assertThat(callback.statusCode()).isEqualTo(HttpStatus.FOUND.value());
		String location = callback.headers().firstValue(HttpHeaders.LOCATION).orElseThrow();
		assertThat(location).startsWith("https://example.test/auth/google/callback?")
				.doesNotContain(PROVIDER_CODE, "access_token", GOOGLE_EMAIL);
		Map<String, String> redirect = query(URI.create(location));
		String completionCode = redirect.get("completionCode");
		assertThat(redirect)
				.containsEntry("outcome", "SUCCESS")
				.containsEntry("attemptId", attemptId)
				.containsEntry("state", CLIENT_STATE);
		assertThat(redirect.keySet()).containsExactlyInAnyOrder("outcome", "attemptId", "completionCode", "state");
		assertThat(completionCode).matches("[A-Za-z0-9_-]{43}");

		Map<String, String> proofRequest = Map.of(
				"attemptId", attemptId,
				"completionCode", completionCode,
				"verifier", CLIENT_VERIFIER);
		Instant proofRequestStartedAt = Instant.now();
		HttpResponse<String> exchanged = post("/api/auth/google/proofs", proofRequest);
		Instant proofResponseReceivedAt = Instant.now();
		assertThat(exchanged.statusCode()).isEqualTo(HttpStatus.OK.value());
		JsonNode proofBody = objectMapper.readTree(exchanged.body());
		assertThat(proofBody.path("googleProofToken").asText()).matches("[A-Za-z0-9_-]{43}");
		String proofExpiresAtValue = proofBody.path("expiresAt").asText(null);
		assertThat(proofExpiresAtValue).isNotNull().endsWith("Z");
		Instant proofExpiresAt = Instant.parse(proofExpiresAtValue);
		assertFiveMinuteExpiry(proofExpiresAt, proofRequestStartedAt, proofResponseReceivedAt);
		assertThat(exchanged.body()).doesNotContain(PROVIDER_CODE, GOOGLE_EMAIL, completionCode);

		HttpResponse<String> replayed = post("/api/auth/google/proofs", proofRequest);
		assertThat(replayed.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
		assertThat(replayed.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
				.startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		JsonNode replayProblem = objectMapper.readTree(replayed.body());
		assertThat(replayProblem.path("status").asInt()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
		assertThat(replayProblem.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/google/credential-invalid");
		assertThat(replayProblem.path("title").asText()).isEqualTo("Unauthorized");
		assertThat(replayProblem.path("detail").asText()).isNotBlank();
		assertThat(replayProblem.path("instance").asText()).isEqualTo("/api/auth/google/proofs");
		assertThat(replayProblem.path("code").asText()).isEqualTo("GOOGLE_CREDENTIAL_INVALID");
		assertThat(replayed.body()).doesNotContain(PROVIDER_CODE, GOOGLE_EMAIL, completionCode);

		verify(oidc).createAuthorizationUrl(anyString(), anyString(), anyString());
		verify(oidc).exchangeAuthorizationCode(eq(PROVIDER_CODE), anyString(), anyString());
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("oidcFailures")
	@DisplayName("OIDC 실패는 안전한 앱 오류로 이동하고 같은 상태를 재사용할 수 없다")
	void terminatesCallbackAfterOidcFailure(RuntimeException failure) throws Exception {
		given(oidc.exchangeAuthorizationCode(eq(PROVIDER_CODE), anyString(), anyString()))
				.willThrow(failure);
		HttpResponse<String> started = post("/api/auth/google/attempts", Map.of(
				"purpose", "LOGIN", "client", "WEB", "codeChallenge", s256Challenge(CLIENT_VERIFIER),
				"state", CLIENT_STATE));
		assertThat(started.statusCode()).isEqualTo(HttpStatus.OK.value());
		JsonNode startBody = objectMapper.readTree(started.body());
		String attemptId = startBody.path("attemptId").asText();
		String oidcState = query(URI.create(startBody.path("authorizationUrl").asText())).get("state");
		assertThat(attemptId).isNotBlank();
		assertThat(oidcState).isNotBlank();

		String callbackPath = "/api/auth/google/callback?state="
				+ URLEncoder.encode(oidcState, StandardCharsets.UTF_8)
				+ "&code=" + URLEncoder.encode(PROVIDER_CODE, StandardCharsets.UTF_8);
		HttpResponse<String> callback = get(callbackPath);
		assertThat(callback.statusCode()).isEqualTo(HttpStatus.FOUND.value());
		String location = callback.headers().firstValue(HttpHeaders.LOCATION).orElseThrow();
		assertThat(location).startsWith("https://example.test/auth/google/callback?")
				.doesNotContain(PROVIDER_CODE, GOOGLE_EMAIL, oidcState);
		assertThat(query(URI.create(location))).containsExactlyInAnyOrderEntriesOf(Map.of(
				"outcome", "ERROR", "attemptId", attemptId, "state", CLIENT_STATE,
				"errorCode", "GOOGLE_UNAVAILABLE"));

		HttpResponse<String> replay = get(callbackPath);
		assertThat(replay.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST.value());
		assertThat(replay.headers().firstValue(HttpHeaders.LOCATION)).isEmpty();
		assertThat(objectMapper.readTree(replay.body()).path("code").asText()).isEqualTo("GOOGLE_INVALID_REQUEST");
		verify(oidc).exchangeAuthorizationCode(eq(PROVIDER_CODE), anyString(), anyString());
	}

	private static Stream<RuntimeException> oidcFailures() {
		return Stream.of(new GoogleOidcAuthorizationCodeRejectedException(),
				new InvalidGoogleOidcIdentityException(), new GoogleOidcProviderUnavailableException());
	}

	@Test
	@DisplayName("callback and rejected proof credentials stay out of framework logs at TRACE")
	void doesNotLogCallbackCredentialsWhenFrameworkTracingIsEnabled() throws Exception {
		HttpResponse<String> started = post("/api/auth/google/attempts", Map.of(
				"purpose", "LOGIN", "client", "WEB", "codeChallenge", s256Challenge(CLIENT_VERIFIER),
				"state", CLIENT_STATE));
		assertThat(started.statusCode()).isEqualTo(HttpStatus.OK.value());
		JsonNode startBody = objectMapper.readTree(started.body());
		String authorizationUrl = startBody.path("authorizationUrl").asText();
		String oidcState = query(URI.create(authorizationUrl)).get("state");
		assertThat(oidcState).isNotBlank();

		Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
		Logger web = (Logger) LoggerFactory.getLogger("org.springframework.web");
		Logger security = (Logger) LoggerFactory.getLogger("org.springframework.security");
		Level webLevel = web.getLevel();
		Level securityLevel = security.getLevel();
		boolean webAdditive = web.isAdditive();
		boolean securityAdditive = security.isAdditive();
		ListAppender<ILoggingEvent> logs = new ListAppender<>();
		logs.setContext(root.getLoggerContext());
		logs.start();
		root.addAppender(logs);
		web.addAppender(logs);
		security.addAppender(logs);
		web.setAdditive(false);
		security.setAdditive(false);
		web.setLevel(Level.TRACE);
		security.setLevel(Level.TRACE);
		try {
			for (String name : List.of(
					"org.springframework.web.servlet.DispatcherServlet",
					"org.springframework.web.method.HandlerMethod",
					"org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver",
					"org.springframework.security.web.FilterChainProxy",
					"org.springframework.security.web.access.intercept.RequestMatcherDelegatingAuthorizationManager")) {
				Logger logger = (Logger) LoggerFactory.getLogger(name);
				assertThat(logger.getEffectiveLevel()).as(name).isEqualTo(Level.INFO);
			}

			HttpResponse<String> callback = get("/api/auth/google/callback?state="
					+ URLEncoder.encode(oidcState, StandardCharsets.UTF_8)
					+ "&code=" + URLEncoder.encode(PROVIDER_CODE, StandardCharsets.UTF_8));
			assertThat(callback.statusCode()).isEqualTo(HttpStatus.FOUND.value());
			String location = callback.headers().firstValue(HttpHeaders.LOCATION).orElseThrow();
			String completionCode = query(URI.create(location)).get("completionCode");
			assertThat(completionCode).isNotBlank();
			String invalidCompletionCode = "synthetic-invalid-completion-code!";
			String invalidVerifier = "synthetic-invalid-verifier!";
			HttpResponse<String> rejected = post("/api/auth/google/proofs", Map.of(
					"attemptId", startBody.path("attemptId").asText(),
					"completionCode", invalidCompletionCode,
					"verifier", invalidVerifier));
			assertThat(rejected.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST.value());
			JsonNode fieldErrors = objectMapper.readTree(rejected.body()).path("fieldErrors");
			assertThat(fieldErrors.has("completionCode")).isTrue();
			assertThat(fieldErrors.has("verifier")).isTrue();
			assertThat(rejected.body()).doesNotContain(invalidCompletionCode, invalidVerifier);

			String messages;
			synchronized (logs) {
				messages = logs.list.stream().map(ILoggingEvent::getFormattedMessage)
						.collect(Collectors.joining("\n"));
			}
			assertThat(messages).contains("GoogleAuthenticationController#exchangeLoginProof");
			assertThat(messages).doesNotContain(oidcState, PROVIDER_CODE, CLIENT_STATE, completionCode, location,
					invalidCompletionCode, invalidVerifier);
		} finally {
			root.detachAppender(logs);
			web.detachAppender(logs);
			security.detachAppender(logs);
			web.setLevel(webLevel);
			security.setLevel(securityLevel);
			web.setAdditive(webAdditive);
			security.setAdditive(securityAdditive);
			logs.stop();
		}
	}

	@Test
	@DisplayName("LINK 완료 코드는 다른 회원의 거절 뒤 원래 회원 재로그인으로 한 번만 교환된다")
	void preservesLinkCompletionCodeUntilItsMemberLogsInAgainAndExchangesItOnce() throws Exception {
		User owner = users.saveAndFlush(new User(OWNER_EMAIL,
				passwordProtection.protect(MEMBER_PASSWORD), "link-owner", 1L));
		User otherMember = users.saveAndFlush(new User(OTHER_EMAIL,
				passwordProtection.protect(MEMBER_PASSWORD), "link-other", 1L));

		HttpResponse<String> ownerLogin = postLogin(OWNER_EMAIL, "google-link-owner-before");
		String ownerAccessToken = assertLoginSession(ownerLogin, owner, "google-link-owner-before");
		HttpResponse<String> started = postAuthenticated("/api/users/me/auth/google/attempts", Map.of(
				"purpose", "LINK",
				"client", "WEB",
				"codeChallenge", s256Challenge(CLIENT_VERIFIER),
				"state", CLIENT_STATE), ownerAccessToken, "google-link-owner-before");
		assertThat(started.statusCode()).isEqualTo(HttpStatus.OK.value());
		JsonNode startBody = objectMapper.readTree(started.body());
		String attemptId = startBody.path("attemptId").asText();
		String authorizationUrl = startBody.path("authorizationUrl").asText();
		String oidcState = query(URI.create(authorizationUrl)).get("state");
		assertThat(attemptId).matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
		assertThat(oidcState).isNotBlank();

		HttpResponse<String> callback = get("/api/auth/google/callback?state="
				+ URLEncoder.encode(oidcState, StandardCharsets.UTF_8)
				+ "&code=" + URLEncoder.encode(PROVIDER_CODE, StandardCharsets.UTF_8));
		assertThat(callback.statusCode()).isEqualTo(HttpStatus.FOUND.value());
		URI callbackLocation = URI.create(callback.headers().firstValue(HttpHeaders.LOCATION).orElseThrow());
		Map<String, String> redirect = query(callbackLocation);
		String completionCode = redirect.get("completionCode");
		assertThat(redirect)
				.containsEntry("outcome", "SUCCESS")
				.containsEntry("attemptId", attemptId)
				.containsEntry("state", CLIENT_STATE);
		assertThat(completionCode).matches("[A-Za-z0-9_-]{43}");

		HttpResponse<String> otherLogin = postLogin(OTHER_EMAIL, "google-link-other");
		String otherAccessToken = assertLoginSession(otherLogin, otherMember, "google-link-other");
		Map<String, String> proofRequest = Map.of(
				"attemptId", attemptId,
				"completionCode", completionCode,
				"verifier", CLIENT_VERIFIER);
		HttpResponse<String> rejectedForOtherMember = postAuthenticated(
				"/api/users/me/auth/google/proofs", proofRequest, otherAccessToken, "google-link-other");
		assertGoogleCredentialInvalid(rejectedForOtherMember);

		HttpResponse<String> logout = postAuthenticated(
				"/api/auth/logout", null, ownerAccessToken, "google-link-owner-before");
		assertThat(logout.statusCode()).isEqualTo(HttpStatus.OK.value());
		assertThat(refreshSessions.findById(owner.getId() + "-google-link-owner-before")).isEmpty();

		HttpResponse<String> ownerReLogin = postLogin(OWNER_EMAIL, "google-link-owner-after");
		String ownerReLoginAccessToken = assertLoginSession(ownerReLogin, owner, "google-link-owner-after");
		HttpResponse<String> exchanged = postAuthenticated(
				"/api/users/me/auth/google/proofs", proofRequest, ownerReLoginAccessToken, "google-link-owner-after");
		assertThat(exchanged.statusCode()).isEqualTo(HttpStatus.OK.value());
		JsonNode proofBody = objectMapper.readTree(exchanged.body());
		assertThat(proofBody.path("googleProofToken").asText()).matches("[A-Za-z0-9_-]{43}");
		assertThat(exchanged.body()).doesNotContain(PROVIDER_CODE, GOOGLE_EMAIL, completionCode);

		HttpResponse<String> replayed = postAuthenticated(
				"/api/users/me/auth/google/proofs", proofRequest, ownerReLoginAccessToken, "google-link-owner-after");
		assertGoogleCredentialInvalid(replayed);
		verify(oidc).createAuthorizationUrl(anyString(), anyString(), anyString());
		verify(oidc).exchangeAuthorizationCode(eq(PROVIDER_CODE), anyString(), anyString());
	}

	private HttpResponse<String> post(String path, Object body) throws Exception {
		return postAuthenticated(path, body, null, null);
	}

	private HttpResponse<String> postLogin(String email, String deviceId) throws Exception {
		return postAuthenticated("/api/auth/login", Map.of("email", email, "password", MEMBER_PASSWORD), null, deviceId);
	}

	private HttpResponse<String> postAuthenticated(String path, Object body, String token, String deviceId)
			throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(uri(path))
				.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
				.header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE);
		if (token != null) request.header(HttpHeaders.AUTHORIZATION, AuthWebConstants.BEARER_PREFIX + token);
		if (deviceId != null) request.header(AuthWebConstants.DEVICE_ID_HEADER, deviceId);
		HttpRequest.BodyPublisher bodyPublisher = body == null
				? HttpRequest.BodyPublishers.noBody()
				: HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body));
		return http.send(request.POST(bodyPublisher).build(), HttpResponse.BodyHandlers.ofString());
	}

	private String assertLoginSession(HttpResponse<String> login, User member, String deviceId) {
		assertThat(login.statusCode()).isEqualTo(HttpStatus.OK.value());
		String authorization = login.headers().firstValue(HttpHeaders.AUTHORIZATION).orElse("");
		assertThat(authorization).startsWith(AuthWebConstants.BEARER_PREFIX);
		String accessToken = authorization.substring(AuthWebConstants.BEARER_PREFIX.length());
		assertThat(refreshSessions.findById(member.getId() + "-" + deviceId).orElseThrow().getUserId())
				.isEqualTo(member.getId());
		return accessToken;
	}

	private void assertGoogleCredentialInvalid(HttpResponse<String> response) throws Exception {
		assertThat(response.statusCode()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
		assertThat(response.headers().firstValue(HttpHeaders.CONTENT_TYPE).orElse(""))
				.startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
		JsonNode problem = objectMapper.readTree(response.body());
		assertThat(problem.path("status").asInt()).isEqualTo(HttpStatus.UNAUTHORIZED.value());
		assertThat(problem.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/google/credential-invalid");
		assertThat(problem.path("title").asText()).isEqualTo("Unauthorized");
		assertThat(problem.path("detail").asText()).isNotBlank();
		assertThat(problem.path("instance").asText()).isEqualTo("/api/users/me/auth/google/proofs");
		assertThat(problem.path("code").asText()).isEqualTo("GOOGLE_CREDENTIAL_INVALID");
	}

	private HttpResponse<String> get(String path) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(uri(path))
				.header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
				.GET()
				.build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private URI uri(String path) {
		return URI.create("http://localhost:" + port + path);
	}

	private static Map<String, String> query(URI uri) {
		if (uri.getRawQuery() == null) return Map.of();
		return java.util.Arrays.stream(uri.getRawQuery().split("&"))
				.map(part -> part.split("=", 2))
				.collect(java.util.stream.Collectors.toMap(
						pair -> URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
						pair -> pair.length > 1 ? URLDecoder.decode(pair[1], StandardCharsets.UTF_8) : ""));
	}

	private static String s256Challenge(String verifier) throws Exception {
		byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
		return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
	}

	private static void assertFiveMinuteExpiry(
			Instant expiresAt,
			Instant requestStartedAt,
			Instant responseReceivedAt) {
		assertThat(expiresAt).isBetween(
				requestStartedAt.plus(Duration.ofMinutes(5)).minusSeconds(1),
				responseReceivedAt.plus(Duration.ofMinutes(5)).plusSeconds(1));
	}
}
