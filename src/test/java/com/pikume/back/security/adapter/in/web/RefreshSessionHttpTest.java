package com.pikume.back.security.adapter.in.web;

import com.pikume.back.fixture.AgreementTestImages;
import com.pikume.back.testsupport.FixedCharacterCatalogIsolationConfiguration;
import com.pikume.back.user.application.dto.UserIdentityView;
import com.pikume.back.user.auth.application.service.AuthService;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.mockito.Mockito.doReturn;
import static org.mockito.ArgumentMatchers.any;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.BDDMockito.given;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(FixedCharacterCatalogIsolationConfiguration.class)
@Testcontainers
class RefreshSessionHttpTest {
	@Container
	private static final GenericContainer<?> REDIS = new GenericContainer<>(AgreementTestImages.REDIS).withExposedPorts(6379);

	@DynamicPropertySource
	static void redis(DynamicPropertyRegistry registry) {
		registry.add("spring.data.redis.url", () -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
	}

	@LocalServerPort private int port;
	@Autowired private PasswordEncoder passwords;
	@Autowired private ObjectMapper json;
	@Value("${jwt.secret}") private String secret;
	@MockitoBean private QueryUserIdentityUseCase users;
	@MockitoSpyBean private AuthService signup;
	private final HttpClient client = HttpClient.newHttpClient();

	@BeforeEach
	void user() {
		var user = new UserIdentityView("http-user", passwords.encode("password"), "tester", null);
		given(users.queryUserIdentityByEmail("test@example.com")).willReturn(Optional.of(user));
		given(users.queryUserIdentityById("http-user")).willReturn(Optional.of(user));
	}

	@Test
	void signupSessionsCanReadCurrentUserRotateAndLogout() throws Exception {
		// 회원 저장은 대역으로 대체하고 실제 토큰·Redis 세션 및 HTTP 전달을 검증한다.
		doReturn("http-user").when(signup).signUp(any());
		String body = """
				{"email":"test@example.com","password":"Example123!","nickname":"tester","fixedCharacterId":1,
				 "emailVerificationToken":"proof","agreements":{"terms":true,"privacy":true}}
				""";
		var web = post("/api/auth/signup", body, null, null, "web");
		assertThat(web.statusCode()).isEqualTo(201);
		String webAccess = web.headers().firstValue("Authorization").orElseThrow();
		assertCurrentUser(webAccess);
		String initialCookie = cookie(web);
		var webFirst = post("/api/auth/reissue", "", null, initialCookie, null);
		assertThat(webFirst.statusCode()).isEqualTo(200);
		var webSecond = post("/api/auth/reissue", "", null, cookie(webFirst), null);
		assertThat(webSecond.statusCode()).isEqualTo(200);
		assertThat(post("/api/auth/reissue", "", null, initialCookie, null).statusCode()).isEqualTo(401);
		assertThat(post("/api/auth/logout", "", webSecond.headers().firstValue("Authorization").orElseThrow(),
				cookie(webSecond), null).statusCode()).isEqualTo(200);

		var mobile = post("/api/mobile/auth/signup", body, null, null, "app");
		assertThat(mobile.statusCode()).isEqualTo(201);
		var mobileTokens = json.readTree(mobile.body()).path("tokens");
		assertCurrentUser("Bearer " + mobileTokens.path("accessToken").asText());
		String initial = mobileTokens.path("refreshToken").asText();
		var first = post("/api/mobile/auth/reissue", refreshBody(initial), null, null, null);
		assertThat(first.statusCode()).isEqualTo(200);
		String next = json.readTree(first.body()).path("tokens").path("refreshToken").asText();
		var second = post("/api/mobile/auth/reissue", refreshBody(next), null, null, null);
		assertThat(second.statusCode()).isEqualTo(200);
		String last = json.readTree(second.body()).path("tokens").path("refreshToken").asText();
		assertThat(post("/api/mobile/auth/reissue", refreshBody(initial), null, null, null).statusCode()).isEqualTo(401);
		assertThat(post("/api/mobile/auth/logout", refreshBody(last), null, null, null).statusCode()).isEqualTo(200);
		assertThat(post("/api/mobile/auth/reissue", refreshBody(last), null, null, null).statusCode()).isEqualTo(401);
	}

	private String refreshBody(String token) {
		return "{\"refreshToken\":\"" + token + "\"}";
	}

	private void assertCurrentUser(String access) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/me"))
				.header("Authorization", access).GET().build();
		var response = client.send(request, HttpResponse.BodyHandlers.ofString());
		assertThat(response.statusCode()).isEqualTo(200);
		assertThat(json.readTree(response.body()).path("user").path("id").asText()).isEqualTo("http-user");
	}

	@Test
	void webRotatesAndLogsOutWithoutDeviceHeader() throws Exception {
		var login = post("/api/auth/login", "{\"email\":\"test@example.com\",\"password\":\"password\"}", null, null, "web");
		assertThat(login.statusCode()).isEqualTo(200);
		String cookie = cookie(login);
		assertThat(login.headers().firstValue("Set-Cookie").orElseThrow()).contains("HttpOnly", "Secure", "SameSite=Lax", "Path=/");
		var first = post("/api/auth/reissue", "", null, cookie, null);
		assertThat(first.statusCode()).isEqualTo(200);
		var second = post("/api/auth/reissue", "", null, cookie(first), null);
		assertThat(second.statusCode()).isEqualTo(200);
		String access = second.headers().firstValue("Authorization").orElseThrow();
		String current = cookie(second);
		var logout = post("/api/auth/logout", "", access, current, null);
		assertThat(logout.statusCode()).isEqualTo(200);
		assertThat(logout.headers().firstValue("Set-Cookie").orElseThrow()).contains("Max-Age=0");
		var denied = post("/api/auth/reissue", "", null, current, null);
		assertThat(denied.statusCode()).isEqualTo(401);
		assertThat(denied.headers().firstValue("Set-Cookie").orElseThrow()).contains("Max-Age=0");
	}

	@Test
	void webLogoutRejectsOlderCookieWithoutAffectingCurrentSession() throws Exception {
		var login = post("/api/auth/login", "{\"email\":\"test@example.com\",\"password\":\"password\"}", null, null, "web");
		var first = post("/api/auth/reissue", "", null, cookie(login), null);
		var second = post("/api/auth/reissue", "", null, cookie(first), null);
		String access = second.headers().firstValue("Authorization").orElseThrow();
		var rejected = post("/api/auth/logout", "", access, cookie(login), null);
		assertProblem(rejected, 409, "로그아웃할 세션이 일치하지 않습니다.",
				"https://api.pikume.com/problems/security/session-mismatch", "/api/auth/logout");
		assertThat(rejected.headers().firstValue("Set-Cookie")).isEmpty();
		assertThat(post("/api/auth/logout", "", access, cookie(first), null).statusCode()).isEqualTo(200);
		assertThat(post("/api/auth/reissue", "", null, cookie(second), null).statusCode()).isEqualTo(401);
	}

	@Test
	void webRejectsMismatchedAndExpiredCredentialsWithoutClearingCookie() throws Exception {
		var old = post("/api/auth/login", "{\"email\":\"test@example.com\",\"password\":\"password\"}", null, null, "web");
		var newer = post("/api/auth/login", "{\"email\":\"test@example.com\",\"password\":\"password\"}", null, null, "web");
		String oldAccess = old.headers().firstValue("Authorization").orElseThrow();
		var mismatch = post("/api/auth/logout", "", oldAccess, cookie(newer), null);
		assertProblem(mismatch, 409, "로그아웃할 세션이 일치하지 않습니다.",
				"https://api.pikume.com/problems/security/session-mismatch", "/api/auth/logout");
		assertThat(mismatch.headers().firstValue("Set-Cookie")).isEmpty();
		assertThat(post("/api/auth/reissue", "", null, cookie(newer), null).statusCode()).isEqualTo(200);

		String jwt = newer.headers().firstValue("Authorization").orElseThrow().substring("Bearer ".length());
		var key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
		var claims = Jwts.parser().verifyWith(key).build().parseSignedClaims(jwt).getPayload();
		String expired = Jwts.builder().subject(claims.getSubject()).claim("sid", claims.get("sid"))
				.expiration(Date.from(Instant.now().minusSeconds(60))).signWith(key).compact();
		var retry = post("/api/auth/logout", "", "Bearer " + expired, cookie(newer), null);
		assertProblem(retry, 401, "액세스 토큰이 만료되었습니다.",
				"https://api.pikume.com/problems/security/unauthenticated", "/api/auth/logout");
		assertThat(retry.headers().firstValue("Set-Cookie")).isEmpty();
		assertProblem(post("/api/auth/logout", "", null, null, null), 401, "로그아웃할 세션을 확인할 수 없습니다.",
				"https://api.pikume.com/problems/security/unauthenticated", "/api/auth/logout");
	}

	@Test
	void withdrawnUserCannotLogoutWithoutCookieOrReissue() throws Exception {
		var login = post("/api/auth/login", "{\"email\":\"test@example.com\",\"password\":\"password\"}", null, null, "web");
		String access = login.headers().firstValue("Authorization").orElseThrow();
		String refresh = cookie(login);
		given(users.queryUserIdentityById("http-user")).willReturn(Optional.empty());

		var unauthenticated = post("/api/auth/logout", "", access, null, "web");
		assertProblem(unauthenticated, 401, "인증이 필요합니다.",
				"https://api.pikume.com/problems/security/unauthenticated", "/api/auth/logout");
		assertThat(unauthenticated.headers().firstValue("Set-Cookie")).isEmpty();
		var mismatch = post("/api/auth/logout", "", access, refresh, "web");
		assertThat(mismatch.statusCode()).isEqualTo(409);
		assertThat(mismatch.headers().firstValue("Set-Cookie")).isEmpty();
		assertThat(post("/api/auth/reissue", "", null, refresh, null).statusCode()).isEqualTo(401);
		var key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
		String legacy = Jwts.builder().subject("http-user").expiration(Date.from(Instant.now().plusSeconds(60)))
				.signWith(key).compact();
		assertThat(post("/api/auth/logout", "", "Bearer " + legacy, null, null).statusCode()).isEqualTo(401);
	}

	@Test
	void signedLegacyAccessWithoutSessionIdCannotLogout() throws Exception {
		var key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
		String legacy = Jwts.builder().subject("http-user").expiration(Date.from(Instant.now().plusSeconds(60)))
				.signWith(key).compact();
		var response = post("/api/auth/logout", "", "Bearer " + legacy, null, "web");
		assertProblem(response, 409, "로그아웃할 세션을 확인할 수 없습니다.",
				"https://api.pikume.com/problems/security/session-mismatch", "/api/auth/logout");
		assertThat(response.headers().firstValue("Set-Cookie")).isEmpty();
	}

	@Test
	void mobileRotatesAndLogsOutUsingConsumedToken() throws Exception {
		var login = post("/api/mobile/auth/login", "{\"email\":\"test@example.com\",\"password\":\"password\"}", null, null, "app");
		assertThat(login.statusCode()).isEqualTo(200);
		String initial = json.readTree(login.body()).path("tokens").path("refreshToken").asText();
		assertThat(post("/api/mobile/auth/logout", "{\"refreshToken\":\"" + initial + "\"}", null, null, "").statusCode()).isEqualTo(200);
		var first = post("/api/mobile/auth/reissue", "{\"refreshToken\":\"" + initial + "\"}", null, null, null);
		assertThat(first.statusCode()).isEqualTo(200);
		String next = json.readTree(first.body()).path("tokens").path("refreshToken").asText();
		var second = post("/api/mobile/auth/reissue", "{\"refreshToken\":\"" + next + "\"}", null, null, null);
		assertThat(second.statusCode()).isEqualTo(200);
		String last = json.readTree(second.body()).path("tokens").path("refreshToken").asText();
		assertThat(post("/api/mobile/auth/logout", "{\"refreshToken\":\"" + initial + "\"}", null, null, null).statusCode()).isEqualTo(200);
		var third = post("/api/mobile/auth/reissue", "{\"refreshToken\":\"" + last + "\"}", null, null, null);
		assertThat(third.statusCode()).isEqualTo(200);
		assertThat(post("/api/mobile/auth/logout", "{\"refreshToken\":\"" + last + "\"}", null, null, null).statusCode()).isEqualTo(200);
		assertThat(post("/api/mobile/auth/reissue", "{\"refreshToken\":\"" + json.readTree(third.body()).path("tokens").path("refreshToken").asText() + "\"}", null, null, null).statusCode()).isEqualTo(401);
	}

	private void assertProblem(HttpResponse<String> response, int status, String detail, String type, String instance)
			throws Exception {
		assertThat(response.statusCode()).isEqualTo(status);
		assertThat(response.headers().firstValue("Content-Type").orElseThrow()).startsWith("application/problem+json");
		var body = json.readTree(response.body());
		assertThat(body.path("status").asInt()).isEqualTo(status);
		assertThat(body.path("detail").asText()).isEqualTo(detail);
		assertThat(body.path("type").asText()).isEqualTo(type);
		assertThat(body.path("instance").asText()).isEqualTo(instance);
	}

	private String cookie(HttpResponse<String> response) {
		return response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
	}

	private HttpResponse<String> post(String path, String body, String access, String cookie, String device) throws Exception {
		var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
				.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));
		if (access != null) request.header("Authorization", access);
		if (cookie != null) request.header("Cookie", cookie);
		if (device != null) request.header("Device-Id", device);
		return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}
}
