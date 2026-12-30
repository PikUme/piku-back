package com.pikume.back.user.auth.adapter.in.web;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import com.pikume.back.security.adapter.in.web.AuthWebConstants;
import com.pikume.back.security.adapter.out.persistence.RefreshTokenJpaRepository;
import com.pikume.back.security.adapter.out.token.JwtTokenProvider;
import com.pikume.back.testsupport.FixedCharacterCatalogIsolationConfiguration;
import com.pikume.back.user.adapter.out.persistence.GoogleAccountLinkJpaRepository;
import com.pikume.back.user.adapter.out.persistence.UserJpaRepository;
import com.pikume.back.user.application.dto.AvatarCharacterReference;
import com.pikume.back.user.application.dto.UserAvatarReference;
import com.pikume.back.user.application.port.out.ResolveAvatarCharacterReferencesPort;
import com.pikume.back.user.domain.GoogleAccountLink;
import com.pikume.back.user.auth.application.port.out.PasswordProtectionPort;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationStorePort;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationAttempt;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import com.pikume.back.user.domain.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.servlet.mvc.method.annotation.HttpEntityMethodProcessor;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.HexFormat;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(
		webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
		properties = {
				"google-auth.enabled=false",
				"google-auth.client-callback.web-origin=https://example.test",
				"jwt.secret=google-auth-runtime-http-test-signing-secret-minimum-32-bytes",
				"admin.otp.encryption-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
				"spring.flyway.enabled=true",
				"spring.jpa.hibernate.ddl-auto=validate"
		})
@Testcontainers
@Import({
		FixedCharacterCatalogIsolationConfiguration.class,
		GoogleAuthenticationRuntimeHttpIntegrationTest.RuntimeHttpFixtureConfiguration.class
})
@DisplayName("Google authentication runtime HTTP integration")
class GoogleAuthenticationRuntimeHttpIntegrationTest {

	private static final String EMAIL = "google-runtime-http@example.test";
	private static final String RAW_PASSWORD = "runtime-http-test-password";

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withDatabaseName("google_runtime_http_test")
			.withUsername("test")
			.withPassword("test");

	@Container
	private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine")
			.withExposedPorts(6379);

	@LocalServerPort
	private int port;

	private final HttpClient noRedirectHttp = HttpClient.newBuilder()
			.followRedirects(HttpClient.Redirect.NEVER)
			.build();

	@Autowired
	private ObjectMapper objectMapper;

	@Autowired
	private UserJpaRepository users;

	@Autowired
	private GoogleAccountLinkJpaRepository googleAccountLinks;

	@Autowired
	private JwtTokenProvider jwtTokenProvider;

	@Autowired
	private PasswordProtectionPort passwordProtection;

	@Autowired
	private RefreshTokenJpaRepository refreshSessions;

	@Autowired
	private StringRedisTemplate redis;

	@Autowired
	private GoogleAuthenticationStorePort googleAuthenticationStore;

	@Autowired
	private JdbcTemplate jdbcTemplate;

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
	void clearGoogleAuthenticationKeys() {
		var keys = redis.keys("google-auth:{auth}:*");
		if (keys != null && !keys.isEmpty()) redis.delete(keys);
	}

	@Test
	@DisplayName("실제 HTTP 로그인과 DB 세션을 거쳐 auth methods를 읽고 재발급 및 로그아웃한다")
	void performsUserAuthenticationAndGoogleFeatureGateOverRuntimeHttp() throws Exception {
		User member = users.saveAndFlush(new User(
				EMAIL,
				passwordProtection.protect(RAW_PASSWORD),
				"runtime-http-member",
				1L));

		ResponseEntity<String> login = exchange(
				"/api/auth/login",
				HttpMethod.POST,
				jsonRequest(Map.of("email", EMAIL, "password", RAW_PASSWORD)),
				String.class);

		assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK);
		JsonNode loginBody = objectMapper.readTree(login.getBody());
		assertThat(loginBody.path("user").path("id").asText()).isEqualTo(member.getId());
		assertThat(loginBody.path("user").path("nickname").asText()).isEqualTo("runtime-http-member");
		assertThat(loginBody.path("user").path("onboardingRequired").isBoolean()).isTrue();
		assertThat(loginBody.path("user").path("onboardingRequired").asBoolean()).isFalse();
		String originalAccessToken = bearerToken(login.getHeaders());
		String refreshCookie = cookiePair(login.getHeaders());
		String refreshToken = cookieValue(refreshCookie);
		assertThat(refreshSessions.findByRefreshToken(refreshToken).orElseThrow().getUserId())
				.isEqualTo(member.getId());

		ResponseEntity<String> invalidGoogleRequest = exchange(
				"/api/users/me/auth/google/attempts",
				HttpMethod.POST,
				bearerJsonRequest(originalAccessToken, "{"),
				String.class);
		assertThat(invalidGoogleRequest.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
		JsonNode invalidGoogleBody = objectMapper.readTree(invalidGoogleRequest.getBody());
		assertThat(invalidGoogleBody.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/google/invalid-request");
		assertThat(invalidGoogleBody.path("title").asText()).isEqualTo("Bad Request");
		assertThat(invalidGoogleBody.path("status").asInt()).isEqualTo(HttpStatus.BAD_REQUEST.value());
		assertThat(invalidGoogleBody.path("instance").asText()).isEqualTo("/api/users/me/auth/google/attempts");
		assertThat(invalidGoogleBody.path("code").asText()).isEqualTo("GOOGLE_INVALID_REQUEST");

		ResponseEntity<String> invalidGeneralRequest = exchange(
				"/api/auth/login",
				HttpMethod.POST,
				new HttpEntity<>("{", jsonHeaders()),
				String.class);
		assertThat(invalidGeneralRequest.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
		JsonNode invalidGeneralBody = objectMapper.readTree(invalidGeneralRequest.getBody());
		assertThat(invalidGeneralBody.path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/common/malformed-request");
		assertThat(invalidGeneralBody.path("code").isMissingNode()).isTrue();

		ResponseEntity<String> methods = exchange(
				"/api/users/me/auth/methods",
				HttpMethod.GET,
				bearerRequest(originalAccessToken),
				String.class);
		assertThat(methods.getStatusCode()).isEqualTo(HttpStatus.OK);
		JsonNode methodsBody = objectMapper.readTree(methods.getBody());
		assertThat(methodsBody.path("serviceEmail").asText()).isEqualTo(EMAIL);
		assertThat(methodsBody.has("hasPassword")).isTrue();
		assertThat(methodsBody.path("hasPassword").isBoolean()).isTrue();
		assertThat(methodsBody.path("hasPassword").asBoolean()).isTrue();
		assertThat(methodsBody.has("googleLinked")).isTrue();
		assertThat(methodsBody.path("googleLinked").isBoolean()).isTrue();
		assertThat(methodsBody.path("googleLinked").asBoolean()).isFalse();
		assertThat(methodsBody.has("googleEmail")).isTrue();
		assertThat(methodsBody.get("googleEmail").isNull()).isTrue();
		assertThat(methodsBody.has("googleLinkVersion")).isTrue();
		assertThat(methodsBody.get("googleLinkVersion").isNull()).isTrue();

		ResponseEntity<String> disabledGoogleStart = exchange(
				"/api/users/me/auth/google/attempts",
				HttpMethod.POST,
				bearerJsonRequest(
						originalAccessToken,
						"{\"purpose\":\"LINK\",\"client\":\"WEB\","
								+ "\"codeChallenge\":\"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA\","
								+ "\"state\":\"runtime-http-state\"}"),
				String.class);
		assertThat(disabledGoogleStart.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
		JsonNode unavailableBody = objectMapper.readTree(disabledGoogleStart.getBody());
		assertThat(unavailableBody.path("code").asText()).isEqualTo("GOOGLE_UNAVAILABLE");
		assertThat(disabledGoogleStart.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL)).contains("no-store");
		assertThat(disabledGoogleStart.getHeaders().getFirst("Referrer-Policy")).isEqualTo("no-referrer");
		assertThat(redis.keys("google-auth:{auth}:*")).isEmpty();

		ResponseEntity<String> reissue = exchange(
				"/api/auth/reissue",
				HttpMethod.POST,
				cookieRequest(refreshCookie),
				String.class);
		assertThat(reissue.getStatusCode()).isEqualTo(HttpStatus.OK);
		String reissuedAccessToken = bearerToken(reissue.getHeaders());
		assertThat(refreshSessions.findByRefreshToken(refreshToken)).isPresent();

		ResponseEntity<String> logout = exchange(
				"/api/auth/logout",
				HttpMethod.POST,
				bearerRequest(reissuedAccessToken),
				String.class);
		assertThat(logout.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(refreshSessions.findByRefreshToken(refreshToken)).isEmpty();

		ResponseEntity<String> reissueAfterLogout = exchange(
				"/api/auth/reissue",
				HttpMethod.POST,
				cookieRequest(refreshCookie),
				String.class);
		assertThat(reissueAfterLogout.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
		assertThat(objectMapper.readTree(reissueAfterLogout.getBody()).path("type").asText())
				.isEqualTo("https://api.pikume.com/problems/security/invalid-refresh-token");

		ResponseEntity<String> protectedWithoutAccessToken = exchange(
				"/api/users/me/auth/methods",
				HttpMethod.GET,
				new HttpEntity<>(jsonHeaders()),
				String.class);
		assertThat(protectedWithoutAccessToken.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
		assertThat(objectMapper.readTree(protectedWithoutAccessToken.getBody()).path("status").asInt())
				.isEqualTo(HttpStatus.UNAUTHORIZED.value());

		assertThat(jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM users WHERE id = ?",
				Long.class,
				member.getId())).isEqualTo(1L);
	}

	@ParameterizedTest
	@CsvSource({"false, DEBUG", "true, TRACE"})
	@DisplayName("실제 HTTP에서 Google 연동 회원의 비밀번호 여부와 서비스·Google 이메일을 조회한다")
	void readsAuthenticationMethodsForGoogleLinkedMember(boolean hasPassword, String logLevel) throws Exception {
		String fixture = hasPassword ? "pass" : "no-pass";
		String serviceEmail = "google-runtime-linked-" + fixture + "@example.test";
		String googleEmail = "different-google-" + fixture + "@example.test";
		User member = users.saveAndFlush(new User(
				serviceEmail,
				hasPassword ? passwordProtection.protect("runtime-linked-password") : null,
				"g-link-" + fixture,
				1L));
		GoogleAccountLink googleLink = new GoogleAccountLink(
				member.getId(), "runtime-google-subject-" + fixture, googleEmail);
		String googleLinkVersion = googleLink.getGoogleLinkVersion();
		googleAccountLinks.saveAndFlush(googleLink);
		String accessToken = jwtTokenProvider.generateAccessToken(member.getId());

		Logger logger = (Logger) LoggerFactory.getLogger(HttpEntityMethodProcessor.class);
		Level previousLevel = logger.getLevel();
		boolean previousAdditive = logger.isAdditive();
		ListAppender<ILoggingEvent> capture = new ListAppender<>();
		capture.start();
		ResponseEntity<String> methods;
		try {
			logger.setLevel(Level.toLevel(logLevel));
			logger.setAdditive(false);
			logger.addAppender(capture);
			methods = exchange(
					"/api/users/me/auth/methods",
					HttpMethod.GET,
					bearerRequest(accessToken),
					String.class);
		} finally {
			logger.detachAppender(capture);
			logger.setLevel(previousLevel);
			logger.setAdditive(previousAdditive);
			capture.stop();
		}
		assertThat(capture.list.stream().anyMatch(event ->
				event.getFormattedMessage().startsWith("Writing [")
						&& event.getFormattedMessage().contains("GoogleAuthenticationMethodsResponse")))
				.as("Spring logged the response DTO").isTrue();
		assertThat(capture.list.stream().noneMatch(event -> {
			String message = event.getFormattedMessage();
			return message.contains(serviceEmail) || message.contains(googleEmail)
					|| message.contains(googleLinkVersion);
		})).as("Spring logs omit email addresses and link version").isTrue();

		assertThat(methods.getStatusCode()).isEqualTo(HttpStatus.OK);
		JsonNode body = objectMapper.readTree(methods.getBody());
		assertThat(body.path("serviceEmail").asText()).isEqualTo(serviceEmail);
		assertThat(body.path("serviceEmail").asText()).isNotEqualTo(googleEmail);
		assertThat(body.has("hasPassword")).isTrue();
		assertThat(body.path("hasPassword").isBoolean()).isTrue();
		assertThat(body.path("hasPassword").asBoolean()).isEqualTo(hasPassword);
		assertThat(body.has("googleLinked")).isTrue();
		assertThat(body.path("googleLinked").isBoolean()).isTrue();
		assertThat(body.path("googleLinked").asBoolean()).isTrue();
		assertThat(body.has("googleEmail")).isTrue();
		assertThat(body.path("googleEmail").isTextual()).isTrue();
		assertThat(body.path("googleEmail").asText()).isEqualTo(googleEmail);
		assertThat(body.has("googleLinkVersion")).isTrue();
		assertThat(body.path("googleLinkVersion").isTextual()).isTrue();
		assertThat(body.path("googleLinkVersion").asText()).isEqualTo(googleLinkVersion);
	}

	@Test
	@DisplayName("expired or replayed OIDC callback state returns 400 without a redirect")
	void rejectsExpiredAndReplayedCallbacksWithoutRedirect() throws Exception {
		String callbackState = "runtime-http-callback-state";
		GoogleAuthenticationAttempt attempt = new GoogleAuthenticationAttempt(
				"00000000-0000-0000-0000-000000000001",
				GoogleAuthenticationPurpose.LOGIN,
				GoogleAuthenticationClient.WEB,
				null,
				"runtime-http-client-state",
				"A".repeat(43),
				sha256(callbackState),
				"server-nonce",
				"server-pkce-verifier",
				LocalDateTime.now(ZoneOffset.UTC).plusMinutes(5));
		googleAuthenticationStore.saveAttempt(attempt);

		HttpResponse<String> cancelledCallback = getCallbackWithoutRedirect(callbackState);
		assertThat(cancelledCallback.statusCode()).isEqualTo(HttpStatus.FOUND.value());
		String location = cancelledCallback.headers().firstValue(HttpHeaders.LOCATION).orElse(null);
		assertThat(location).contains("GOOGLE_CANCELLED").contains("runtime-http-client-state");

		HttpResponse<String> replayedCallback = getCallbackWithoutRedirect(callbackState);
		assertThat(replayedCallback.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST.value());
		assertThat(replayedCallback.headers().firstValue(HttpHeaders.LOCATION)).isEmpty();
		assertThat(objectMapper.readTree(replayedCallback.body()).path("code").asText())
				.isEqualTo("GOOGLE_INVALID_REQUEST");

		String expiredState = "runtime-http-expired-callback-state";
		String expiredIndex = "google-auth:{auth}:oidc:" + sha256(expiredState);
		redis.opsForValue().set(expiredIndex, "expired-attempt");
		redis.expireAt(expiredIndex, Date.from(Instant.EPOCH));
		HttpResponse<String> expiredCallback = getCallbackWithoutRedirect(expiredState);
		assertThat(expiredCallback.statusCode()).isEqualTo(HttpStatus.BAD_REQUEST.value());
		assertThat(expiredCallback.headers().firstValue(HttpHeaders.LOCATION)).isEmpty();
		assertThat(objectMapper.readTree(expiredCallback.body()).path("code").asText())
				.isEqualTo("GOOGLE_INVALID_REQUEST");
	}

	private <T> ResponseEntity<T> exchange(
			String path, HttpMethod method, HttpEntity<?> entity, Class<T> responseType) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
		entity.getHeaders().forEach((name, values) -> values.forEach(value -> request.header(name, value)));
		Object body = entity.getBody();
		String json = body instanceof String text ? text : body == null ? null : objectMapper.writeValueAsString(body);
		request.method(method.name(), json == null
				? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
		HttpResponse<String> response = noRedirectHttp.send(request.build(), HttpResponse.BodyHandlers.ofString());
		HttpHeaders headers = new HttpHeaders();
		response.headers().map().forEach(headers::put);
		return ResponseEntity.status(response.statusCode()).headers(headers).body(responseType.cast(response.body()));
	}

	private HttpResponse<String> getCallbackWithoutRedirect(String state) throws Exception {
		HttpRequest request = HttpRequest.newBuilder(URI.create(
				"http://localhost:" + port + "/api/auth/google/callback?state=" + state + "&error=access_denied"))
				.header(HttpHeaders.ACCEPT, MediaType.APPLICATION_PROBLEM_JSON_VALUE)
				.GET()
				.build();
		return noRedirectHttp.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private HttpEntity<Map<String, String>> jsonRequest(Map<String, String> body) {
		return new HttpEntity<>(body, jsonHeaders());
	}

	private HttpEntity<String> bearerJsonRequest(String token, String body) {
		HttpHeaders headers = jsonHeaders();
		headers.setBearerAuth(token);
		return new HttpEntity<>(body, headers);
	}

	private HttpEntity<Void> bearerRequest(String token) {
		HttpHeaders headers = jsonHeaders();
		headers.setBearerAuth(token);
		return new HttpEntity<>(headers);
	}

	private HttpEntity<Void> cookieRequest(String cookiePair) {
		HttpHeaders headers = jsonHeaders();
		headers.add(HttpHeaders.COOKIE, cookiePair);
		return new HttpEntity<>(headers);
	}

	private HttpHeaders jsonHeaders() {
		HttpHeaders headers = new HttpHeaders();
		headers.setContentType(MediaType.APPLICATION_JSON);
		headers.setAccept(List.of(MediaType.APPLICATION_JSON, MediaType.APPLICATION_PROBLEM_JSON));
		return headers;
	}

	private String bearerToken(HttpHeaders headers) {
		String authorization = headers.getFirst(HttpHeaders.AUTHORIZATION);
		assertThat(authorization).startsWith(AuthWebConstants.BEARER_PREFIX);
		return authorization.substring(AuthWebConstants.BEARER_PREFIX.length());
	}

	private String cookiePair(HttpHeaders headers) {
		String setCookie = headers.getFirst(HttpHeaders.SET_COOKIE);
		assertThat(setCookie).isNotBlank();
		return setCookie.split(";", 2)[0];
	}

	private String cookieValue(String cookiePair) {
		return cookiePair.substring(cookiePair.indexOf('=') + 1);
	}

	private static String sha256(String value) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
					.digest(value.getBytes(StandardCharsets.UTF_8)));
		} catch (NoSuchAlgorithmException impossible) {
			throw new AssertionError(impossible);
		}
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class RuntimeHttpFixtureConfiguration {

		@Bean
		@Primary
		ResolveAvatarCharacterReferencesPort testAvatarReferences() {
			return selections -> selections.stream()
					.map(selection -> new AvatarCharacterReference(
							selection.userId(),
							selection.characterId(),
							new UserAvatarReference(
									"https://example.test/runtime-avatar.webp",
									true,
									true)))
					.toList();
		}
	}
}
