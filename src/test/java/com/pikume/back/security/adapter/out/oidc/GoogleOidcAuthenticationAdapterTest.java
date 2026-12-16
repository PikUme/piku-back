package com.pikume.back.security.adapter.out.oidc;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pikume.back.user.auth.application.exception.GoogleOidcAuthorizationCodeRejectedException;
import com.pikume.back.user.auth.application.exception.GoogleOidcProviderUnavailableException;
import com.pikume.back.user.auth.application.exception.InvalidGoogleOidcIdentityException;
import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;
import com.pikume.back.user.auth.application.port.out.GoogleAuthenticationAvailabilityPort;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.SignatureAlgorithm;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("Google OIDC authentication adapter")
class GoogleOidcAuthenticationAdapterTest {

	private static final String DISCOVERY_URI = "https://accounts.google.com/.well-known/openid-configuration";
	private static final String AUTHORIZATION_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth";
	private static final String TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token";
	private static final String JWKS_URI = "https://www.googleapis.com/oauth2/v3/certs";
	private static final String CLIENT_ID = "pikume-test-client.apps.googleusercontent.com";
	private static final String CLIENT_SECRET = "local-test-client-secret";
	private static final String BACKEND_CALLBACK_URI = "https://api.example.com/api/auth/google/callback";
	private static final String PROVIDER_CODE = "local-test-provider-code";
	private static final String SERVER_VERIFIER = "v".repeat(43);
	private static final String CLIENT_CHALLENGE = "c".repeat(43);
	private static final String KEY_ID = "test-key-1";
	private static final String EXPECTED_NONCE = "saved-attempt-nonce";
	private static final String SUBJECT = "google-subject-for-test";
	private static final String EMAIL = "google-user@example.com";
	private static final int MAX_RESPONSE_BYTES = 256 * 1024;
	private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
	private static final KeyPair FIRST_KEY_PAIR = createRsaKeyPair();
	private static final KeyPair ROTATED_KEY_PAIR = createRsaKeyPair();

	@Test
	@DisplayName("authorization URL carries the saved state, nonce, and server PKCE challenge")
	void createsAuthorizationUrlFromSavedAttemptContext() {
		Fixture fixture = fixture(enabledProperties());
		expectDiscovery(fixture.server());

		String authorizationUrl = fixture.adapter().createAuthorizationUrl(
				"saved-oidc-state",
				EXPECTED_NONCE,
				CLIENT_CHALLENGE);
		var query = UriComponentsBuilder.fromUriString(authorizationUrl)
				.build()
				.getQueryParams();

		assertThat(authorizationUrl).startsWith(AUTHORIZATION_ENDPOINT);
		assertThat(query.getFirst("client_id")).isEqualTo(CLIENT_ID);
		assertThat(URLDecoder.decode(query.getFirst("redirect_uri"), StandardCharsets.UTF_8))
				.isEqualTo(BACKEND_CALLBACK_URI);
		assertThat(query.getFirst("response_type")).isEqualTo("code");
		assertThat(URLDecoder.decode(query.getFirst("scope"), StandardCharsets.UTF_8))
				.isEqualTo("openid email");
		assertThat(query.getFirst("state")).isEqualTo("saved-oidc-state");
		assertThat(query.getFirst("nonce")).isEqualTo(EXPECTED_NONCE);
		assertThat(query.getFirst("code_challenge")).isEqualTo(CLIENT_CHALLENGE);
		assertThat(query.getFirst("code_challenge_method")).isEqualTo("S256");
		fixture.server().verify();
	}

	@Test
	@DisplayName("exchanges code with the server verifier and returns only verified subject and email")
	void exchangesCodeAndReturnsVerifiedIdentity() {
		Fixture fixture = fixture(enabledProperties());
		String idToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, validClaims(EXPECTED_NONCE));
		expectDiscovery(fixture.server());
		expectTokenExchange(fixture.server(), idToken, PROVIDER_CODE, SERVER_VERIFIER);
		expectJwks(fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR));

		GoogleOidcIdentity identity = fixture.adapter().exchangeAuthorizationCode(
				PROVIDER_CODE,
				SERVER_VERIFIER,
				EXPECTED_NONCE);

		assertThat(identity.subject()).isEqualTo(SUBJECT);
		assertThat(identity.email()).isEqualTo(EMAIL);
		fixture.server().verify();
	}

	@Test
	@DisplayName("accepts an audience array containing only the configured client")
	void acceptsSingleAudienceArray() {
		Fixture fixture = fixture(enabledProperties());
		JwtClaims validClaims = validClaims(EXPECTED_NONCE);
		JwtClaims claimsWithAudienceArray = new JwtClaims(
				validClaims.issuer(), List.of(CLIENT_ID), validClaims.subject(), validClaims.email(),
				validClaims.emailVerified(), validClaims.nonce(), null, validClaims.expiration());
		String idToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, claimsWithAudienceArray);
		expectDiscovery(fixture.server());
		expectTokenExchange(fixture.server(), idToken, PROVIDER_CODE, SERVER_VERIFIER);
		expectJwks(fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR));

		GoogleOidcIdentity identity = fixture.adapter().exchangeAuthorizationCode(
				PROVIDER_CODE, SERVER_VERIFIER, EXPECTED_NONCE);

		assertThat(identity.subject()).isEqualTo(SUBJECT);
		assertThat(identity.email()).isEqualTo(EMAIL);
		fixture.server().verify();
	}

	@Test
	@DisplayName("preserves single-audience behavior when a string azp is present")
	void acceptsSingleAudienceWithStringAuthorizedParty() {
		Fixture fixture = fixture(enabledProperties());
		JwtClaims validClaims = validClaims(EXPECTED_NONCE);
		JwtClaims claimsWithAuthorizedParty = new JwtClaims(
				validClaims.issuer(), validClaims.audience(), validClaims.subject(), validClaims.email(),
				validClaims.emailVerified(), validClaims.nonce(), "another-client", validClaims.expiration());
		String idToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, claimsWithAuthorizedParty);
		expectDiscovery(fixture.server());
		expectTokenExchange(fixture.server(), idToken, PROVIDER_CODE, SERVER_VERIFIER);
		expectJwks(fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR));

		GoogleOidcIdentity identity = fixture.adapter().exchangeAuthorizationCode(
				PROVIDER_CODE, SERVER_VERIFIER, EXPECTED_NONCE);

		assertThat(identity.subject()).isEqualTo(SUBJECT);
		assertThat(identity.email()).isEqualTo(EMAIL);
		fixture.server().verify();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidIdentityClaims")
	@DisplayName("rejects a signed token with invalid identity claims")
	void rejectsInvalidIdentityClaims(String scenario, JwtClaims claims) {
		Fixture fixture = fixture(enabledProperties());
		String idToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, claims);
		expectDiscovery(fixture.server());
		expectTokenExchange(fixture.server(), idToken, PROVIDER_CODE, SERVER_VERIFIER);
		expectJwks(fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR));

		assertThatThrownBy(() -> fixture.adapter().exchangeAuthorizationCode(
				PROVIDER_CODE,
				SERVER_VERIFIER,
				EXPECTED_NONCE))
				.isInstanceOf(InvalidGoogleOidcIdentityException.class)
				.hasMessage("Google OIDC identity is invalid.")
				.hasMessageNotContaining(PROVIDER_CODE)
				.hasMessageNotContaining(CLIENT_SECRET);

		fixture.server().verify();
	}

	@Test
	@DisplayName("rejects a token signed by a key that does not match its published key id")
	void rejectsInvalidSignature() {
		Fixture fixture = fixture(enabledProperties());
		String idToken = signedIdToken(ROTATED_KEY_PAIR, KEY_ID, validClaims(EXPECTED_NONCE));
		expectDiscovery(fixture.server());
		expectTokenExchange(fixture.server(), idToken, PROVIDER_CODE, SERVER_VERIFIER);
		expectJwks(fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR));

		assertThatThrownBy(() -> fixture.adapter().exchangeAuthorizationCode(
				PROVIDER_CODE,
				SERVER_VERIFIER,
				EXPECTED_NONCE))
				.isInstanceOf(InvalidGoogleOidcIdentityException.class)
				.hasMessage("Google OIDC identity is invalid.");

		fixture.server().verify();
	}

	@Test
	@DisplayName("refreshes a cached JWKS when a rotated signing key id is not present")
	void refreshesJwksOnUnknownKeyId() {
		Fixture fixture = fixture(enabledProperties());
		String rotatedKeyId = "rotated-key-2";
		String firstIdToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, validClaims(EXPECTED_NONCE));
		String rotatedIdToken = signedIdToken(ROTATED_KEY_PAIR, rotatedKeyId, validClaims(EXPECTED_NONCE));
		expectDiscovery(fixture.server());
		expectTokenExchange(fixture.server(), firstIdToken, "initial-provider-code", SERVER_VERIFIER);
		expectJwks(fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR));
		expectTokenExchange(fixture.server(), rotatedIdToken, "rotated-provider-code", SERVER_VERIFIER);
		expectJwks(fixture.server(), jwksJson(rotatedKeyId, ROTATED_KEY_PAIR));

		GoogleOidcIdentity firstIdentity = fixture.adapter().exchangeAuthorizationCode(
				"initial-provider-code",
				SERVER_VERIFIER,
				EXPECTED_NONCE);
		GoogleOidcIdentity rotatedIdentity = fixture.adapter().exchangeAuthorizationCode(
				"rotated-provider-code",
				SERVER_VERIFIER,
				EXPECTED_NONCE);

		assertThat(firstIdentity.subject()).isEqualTo(SUBJECT);
		assertThat(rotatedIdentity.subject()).isEqualTo(SUBJECT);
		fixture.server().verify();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("nonCacheableCacheControlHeaders")
	@DisplayName("does not cache discovery metadata when Cache-Control disables storage")
	void doesNotCacheDiscoveryMetadataWhenCacheControlDisablesStorage(
			String scenario,
			String[] cacheControlHeaders,
			String age) {
		Fixture fixture = fixture(enabledProperties());
		expectDiscoveryWithCacheControl(
				fixture.server(), ExpectedCount.times(2), age, cacheControlHeaders);

		String firstAuthorizationUrl = fixture.adapter().createAuthorizationUrl(
				"saved-oidc-state", EXPECTED_NONCE, CLIENT_CHALLENGE);
		String secondAuthorizationUrl = fixture.adapter().createAuthorizationUrl(
				"saved-oidc-state", EXPECTED_NONCE, CLIENT_CHALLENGE);

		assertThat(secondAuthorizationUrl).isEqualTo(firstAuthorizationUrl);
		fixture.server().verify();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("nonCacheableCacheControlHeaders")
	@DisplayName("does not cache JWKS when Cache-Control disables storage")
	void doesNotCacheJwksWhenCacheControlDisablesStorage(
			String scenario,
			String[] cacheControlHeaders,
			String age) {
		Fixture fixture = fixture(enabledProperties());
		String idToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, validClaims(EXPECTED_NONCE));
		expectDiscovery(fixture.server());
		expectTokenExchange(fixture.server(), idToken, "first-provider-code", SERVER_VERIFIER);
		expectJwksWithCacheControl(
				fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR), age, cacheControlHeaders);
		expectTokenExchange(fixture.server(), idToken, "second-provider-code", SERVER_VERIFIER);
		expectJwksWithCacheControl(
				fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR), age, cacheControlHeaders);

		GoogleOidcIdentity firstIdentity = fixture.adapter().exchangeAuthorizationCode(
				"first-provider-code", SERVER_VERIFIER, EXPECTED_NONCE);
		GoogleOidcIdentity secondIdentity = fixture.adapter().exchangeAuthorizationCode(
				"second-provider-code", SERVER_VERIFIER, EXPECTED_NONCE);

		assertThat(firstIdentity.subject()).isEqualTo(SUBJECT);
		assertThat(secondIdentity.subject()).isEqualTo(SUBJECT);
		fixture.server().verify();
	}

	@Test
	@DisplayName("reuses fresh discovery and JWKS caches with max-age, Age, and default TTL")
	void reusesFreshDiscoveryAndJwksCaches() {
		Fixture fixture = fixture(enabledProperties());
		String idToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, validClaims(EXPECTED_NONCE));
		fixture.server().expect(requestTo(DISCOVERY_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(discoveryDocument(), MediaType.APPLICATION_JSON)
						.header("Cache-Control", "public, max-age=3600")
						.header("Age", "30"));
		expectTokenExchange(fixture.server(), idToken, "first-provider-code", SERVER_VERIFIER);
		fixture.server().expect(requestTo(JWKS_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(jwksJson(KEY_ID, FIRST_KEY_PAIR), MediaType.APPLICATION_JSON)
						.header("Age", "30"));
		expectTokenExchange(fixture.server(), idToken, "second-provider-code", SERVER_VERIFIER);

		String firstAuthorizationUrl = fixture.adapter().createAuthorizationUrl(
				"saved-oidc-state", EXPECTED_NONCE, CLIENT_CHALLENGE);
		String secondAuthorizationUrl = fixture.adapter().createAuthorizationUrl(
				"saved-oidc-state", EXPECTED_NONCE, CLIENT_CHALLENGE);
		GoogleOidcIdentity firstIdentity = fixture.adapter().exchangeAuthorizationCode(
				"first-provider-code", SERVER_VERIFIER, EXPECTED_NONCE);
		GoogleOidcIdentity secondIdentity = fixture.adapter().exchangeAuthorizationCode(
				"second-provider-code", SERVER_VERIFIER, EXPECTED_NONCE);

		assertThat(secondAuthorizationUrl).isEqualTo(firstAuthorizationUrl);
		assertThat(firstIdentity.subject()).isEqualTo(SUBJECT);
		assertThat(secondIdentity.subject()).isEqualTo(SUBJECT);
		fixture.server().verify();
	}

	@Test
	@Timeout(value = 20, unit = TimeUnit.SECONDS)
	@DisplayName("fetches a rotated JWKS only once for concurrent callbacks with the same new key")
	void fetchesRotatedJwksOnceForConcurrentCallbacksWithSameNewKey() throws Exception {
		Fixture fixture = fixture(enabledProperties());
		String rotatedKeyId = "concurrent-rotated-key";
		String initialIdToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, validClaims(EXPECTED_NONCE));
		String rotatedIdToken = signedIdToken(ROTATED_KEY_PAIR, rotatedKeyId, validClaims(EXPECTED_NONCE));
		int callbackCount = 6;
		String providerCode = "concurrent-rotated-provider-code";
		CyclicBarrier tokenResponsesReady = new CyclicBarrier(callbackCount + 1);
		CountDownLatch jwksRequestStarted = new CountDownLatch(1);
		CountDownLatch releaseJwksResponse = new CountDownLatch(1);
		expectDiscovery(fixture.server());
		expectTokenExchange(fixture.server(), initialIdToken, "initial-provider-code", SERVER_VERIFIER);
		expectJwks(fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR));
		fixture.server().expect(ExpectedCount.times(callbackCount), requestTo(TOKEN_ENDPOINT))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().formData(tokenForm(providerCode, SERVER_VERIFIER)))
				.andRespond(request -> {
					awaitBarrier(tokenResponsesReady);
					return withSuccess(tokenResponse(rotatedIdToken), MediaType.APPLICATION_JSON)
							.createResponse(request);
				});
		fixture.server().expect(requestTo(JWKS_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(request -> {
					jwksRequestStarted.countDown();
					awaitLatch(releaseJwksResponse);
					return withSuccess(jwksJson(rotatedKeyId, ROTATED_KEY_PAIR), MediaType.APPLICATION_JSON)
							.header("Cache-Control", "public, max-age=3600")
							.createResponse(request);
				});
		fixture.adapter().exchangeAuthorizationCode("initial-provider-code", SERVER_VERIFIER, EXPECTED_NONCE);

		ExecutorService executor = Executors.newFixedThreadPool(callbackCount);
		try {
			List<Future<GoogleOidcIdentity>> callbacks = new java.util.ArrayList<>();
			for (int index = 0; index < callbackCount; index++) {
				callbacks.add(executor.submit(() -> fixture.adapter().exchangeAuthorizationCode(
						providerCode, SERVER_VERIFIER, EXPECTED_NONCE)));
			}

			tokenResponsesReady.await(5, TimeUnit.SECONDS);
			assertThat(jwksRequestStarted.await(5, TimeUnit.SECONDS)).isTrue();
			releaseJwksResponse.countDown();

			for (Future<GoogleOidcIdentity> callback : callbacks) {
				GoogleOidcIdentity identity = callback.get(5, TimeUnit.SECONDS);
				assertThat(identity.subject()).isEqualTo(SUBJECT);
				assertThat(identity.email()).isEqualTo(EMAIL);
			}
			fixture.server().verify();
		} finally {
			releaseJwksResponse.countDown();
			executor.shutdownNow();
			executor.awaitTermination(5, TimeUnit.SECONDS);
		}
	}

	@Test
	@Timeout(value = 20, unit = TimeUnit.SECONDS)
	@DisplayName("shares concurrent discovery failures and retries on a later request")
	void sharesFailedDiscoveryRefreshAndAllowsLaterRetry() throws Exception {
		Fixture fixture = fixture(enabledProperties());
		int requestCount = 6;
		CyclicBarrier requestsReady = new CyclicBarrier(requestCount + 1);
		CountDownLatch discoveryRequestStarted = new CountDownLatch(1);
		CountDownLatch releaseDiscoveryResponse = new CountDownLatch(1);
		fixture.server().expect(requestTo(DISCOVERY_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(request -> {
					discoveryRequestStarted.countDown();
					awaitLatch(releaseDiscoveryResponse);
					return withServiceUnavailable().createResponse(request);
				});

		List<Thread> workers = new CopyOnWriteArrayList<>();
		ExecutorService executor = trackedExecutor(requestCount, workers);
		try {
			List<Future<String>> authorizationUrls = new java.util.ArrayList<>();
			for (int index = 0; index < requestCount; index++) {
				authorizationUrls.add(executor.submit(() -> {
					awaitBarrier(requestsReady);
					return fixture.adapter().createAuthorizationUrl(
							"saved-oidc-state", EXPECTED_NONCE, CLIENT_CHALLENGE);
				}));
			}

			requestsReady.await(5, TimeUnit.SECONDS);
			assertThat(discoveryRequestStarted.await(5, TimeUnit.SECONDS)).isTrue();
			awaitRefreshWaiters(workers, requestCount - 1);
			releaseDiscoveryResponse.countDown();
			for (Future<String> authorizationUrl : authorizationUrls) {
				assertThatThrownBy(authorizationUrl::get)
						.isInstanceOf(ExecutionException.class)
						.hasCauseInstanceOf(GoogleOidcProviderUnavailableException.class);
			}

			fixture.server().verify();
			fixture.server().reset();
			expectDiscovery(fixture.server());
			assertThat(fixture.adapter().createAuthorizationUrl(
					"saved-oidc-state", EXPECTED_NONCE, CLIENT_CHALLENGE))
					.contains(AUTHORIZATION_ENDPOINT);
			fixture.server().verify();
		} finally {
			releaseDiscoveryResponse.countDown();
			executor.shutdownNow();
			executor.awaitTermination(5, TimeUnit.SECONDS);
		}
	}

	@Test
	@Timeout(value = 20, unit = TimeUnit.SECONDS)
	@DisplayName("shares concurrent JWKS failures and retries on a later callback")
	void sharesFailedJwksRefreshAndAllowsLaterRetry() throws Exception {
		Fixture fixture = fixture(enabledProperties());
		String rotatedKeyId = "failed-then-retried-key";
		String initialIdToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, validClaims(EXPECTED_NONCE));
		String rotatedIdToken = signedIdToken(ROTATED_KEY_PAIR, rotatedKeyId, validClaims(EXPECTED_NONCE));
		int callbackCount = 6;
		String providerCode = "concurrent-jwks-failure-code";
		CyclicBarrier tokenResponsesReady = new CyclicBarrier(callbackCount + 1);
		CountDownLatch jwksRequestStarted = new CountDownLatch(1);
		CountDownLatch releaseJwksResponse = new CountDownLatch(1);
		expectDiscovery(fixture.server());
		expectTokenExchange(fixture.server(), initialIdToken, "initial-provider-code", SERVER_VERIFIER);
		expectJwks(fixture.server(), jwksJson(KEY_ID, FIRST_KEY_PAIR));
		fixture.server().expect(ExpectedCount.times(callbackCount), requestTo(TOKEN_ENDPOINT))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().formData(tokenForm(providerCode, SERVER_VERIFIER)))
				.andRespond(request -> {
					awaitBarrier(tokenResponsesReady);
					return withSuccess(tokenResponse(rotatedIdToken), MediaType.APPLICATION_JSON)
							.createResponse(request);
				});
		fixture.server().expect(requestTo(JWKS_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(request -> {
					jwksRequestStarted.countDown();
					awaitLatch(releaseJwksResponse);
					return withServiceUnavailable().createResponse(request);
				});
		fixture.adapter().exchangeAuthorizationCode("initial-provider-code", SERVER_VERIFIER, EXPECTED_NONCE);

		List<Thread> workers = new CopyOnWriteArrayList<>();
		ExecutorService executor = trackedExecutor(callbackCount, workers);
		try {
			List<Future<GoogleOidcIdentity>> callbacks = new java.util.ArrayList<>();
			for (int index = 0; index < callbackCount; index++) {
				callbacks.add(executor.submit(() -> fixture.adapter().exchangeAuthorizationCode(
						providerCode, SERVER_VERIFIER, EXPECTED_NONCE)));
			}

			tokenResponsesReady.await(5, TimeUnit.SECONDS);
			assertThat(jwksRequestStarted.await(5, TimeUnit.SECONDS)).isTrue();
			awaitRefreshWaiters(workers, callbackCount - 1);
			releaseJwksResponse.countDown();
			for (Future<GoogleOidcIdentity> callback : callbacks) {
				assertThatThrownBy(callback::get)
						.isInstanceOf(ExecutionException.class)
						.hasCauseInstanceOf(GoogleOidcProviderUnavailableException.class);
			}

			fixture.server().verify();
			fixture.server().reset();
			expectTokenExchange(fixture.server(), rotatedIdToken, "retry-provider-code", SERVER_VERIFIER);
			expectJwks(fixture.server(), jwksJson(rotatedKeyId, ROTATED_KEY_PAIR));
			GoogleOidcIdentity retriedIdentity = fixture.adapter().exchangeAuthorizationCode(
					"retry-provider-code", SERVER_VERIFIER, EXPECTED_NONCE);
			assertThat(retriedIdentity.subject()).isEqualTo(SUBJECT);
			fixture.server().verify();
		} finally {
			releaseJwksResponse.countDown();
			executor.shutdownNow();
			executor.awaitTermination(5, TimeUnit.SECONDS);
		}
	}

	@ParameterizedTest
	@ValueSource(strings = {"discovery", "token", "jwks"})
	@DisplayName("stops reading oversized responses without a length header")
	void boundsProviderResponseReads(String endpoint) {
		Fixture fixture = fixture(enabledProperties());
		ByteArrayInputStream body = new ByteArrayInputStream(new byte[MAX_RESPONSE_BYTES + 8192]);
		if (!endpoint.equals("discovery")) {
			expectDiscovery(fixture.server());
		}
		if (endpoint.equals("jwks")) {
			expectTokenExchange(fixture.server(),
					signedIdToken(FIRST_KEY_PAIR, KEY_ID, validClaims(EXPECTED_NONCE)),
					PROVIDER_CODE, SERVER_VERIFIER);
		}
		String uri = switch (endpoint) {
			case "discovery" -> DISCOVERY_URI;
			case "token" -> TOKEN_ENDPOINT;
			default -> JWKS_URI;
		};
		fixture.server().expect(requestTo(uri))
				.andExpect(method(endpoint.equals("token") ? HttpMethod.POST : HttpMethod.GET))
				.andRespond(request -> new MockClientHttpResponse(body, HttpStatus.OK));

		assertThatThrownBy(() -> {
			if (endpoint.equals("discovery")) {
				fixture.adapter().createAuthorizationUrl("saved-oidc-state", EXPECTED_NONCE, CLIENT_CHALLENGE);
			} else {
				fixture.adapter().exchangeAuthorizationCode(PROVIDER_CODE, SERVER_VERIFIER, EXPECTED_NONCE);
			}
		}).isInstanceOf(GoogleOidcProviderUnavailableException.class);
		assertThat(body.available()).isEqualTo(8191);
		fixture.server().verify();
	}

	@Test
	@DisplayName("accepts discovery, token and JWKS responses exactly at the size limit")
	void acceptsProviderResponsesAtSizeLimit() {
		Fixture fixture = fixture(enabledProperties());
		String idToken = signedIdToken(FIRST_KEY_PAIR, KEY_ID, validClaims(EXPECTED_NONCE));
		fixture.server().expect(requestTo(DISCOVERY_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(padToLimit(discoveryDocument()), MediaType.APPLICATION_JSON));
		fixture.server().expect(requestTo(TOKEN_ENDPOINT))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().formData(tokenForm(PROVIDER_CODE, SERVER_VERIFIER)))
				.andRespond(withSuccess(padToLimit(tokenResponse(idToken)), MediaType.APPLICATION_JSON));
		fixture.server().expect(requestTo(JWKS_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(padToLimit(jwksJson(KEY_ID, FIRST_KEY_PAIR)), MediaType.APPLICATION_JSON));

		GoogleOidcIdentity identity = fixture.adapter().exchangeAuthorizationCode(
				PROVIDER_CODE, SERVER_VERIFIER, EXPECTED_NONCE);

		assertThat(identity.subject()).isEqualTo(SUBJECT);
		fixture.server().verify();
	}

	@ParameterizedTest(name = "{0}")
	@MethodSource("invalidProviderResponses")
	@DisplayName("maps redirects and invalid provider JSON to unavailable")
	void rejectsInvalidProviderResponses(String scenario, HttpStatus status, String body) {
		Fixture fixture = fixture(enabledProperties());
		expectDiscovery(fixture.server());
		fixture.server().expect(requestTo(TOKEN_ENDPOINT))
				.andExpect(method(HttpMethod.POST))
				.andRespond(request -> new MockClientHttpResponse(
						body.getBytes(StandardCharsets.UTF_8), status));

		assertThatThrownBy(() -> fixture.adapter().exchangeAuthorizationCode(
				PROVIDER_CODE, SERVER_VERIFIER, EXPECTED_NONCE))
				.isInstanceOf(GoogleOidcProviderUnavailableException.class);
		fixture.server().verify();
	}

	private static Stream<Arguments> invalidProviderResponses() {
		return Stream.of(
				Arguments.of("redirect", HttpStatus.FOUND, "{}"),
				Arguments.of("empty", HttpStatus.OK, ""),
				Arguments.of("malformed", HttpStatus.OK, "{"),
				Arguments.of("trailing data", HttpStatus.OK, "{} garbage"),
				Arguments.of("non-object", HttpStatus.OK, "[]"));
	}

	private static String padToLimit(String json) {
		return json + " ".repeat(MAX_RESPONSE_BYTES - json.getBytes(StandardCharsets.UTF_8).length);
	}

	@Test
	@DisplayName("maps token endpoint rejection without returning provider details or credentials")
	void mapsRejectedAuthorizationCodeWithoutSensitiveDetails() {
		Fixture fixture = fixture(enabledProperties());
		expectDiscovery(fixture.server());
		fixture.server().expect(requestTo(TOKEN_ENDPOINT))
				.andExpect(method(HttpMethod.POST))
				.andRespond(withBadRequest()
						.contentType(MediaType.APPLICATION_JSON)
						.body(json(Map.of(
								"error", "invalid_grant",
								"error_description", "authorization code rejected"))));

		assertThatThrownBy(() -> fixture.adapter().exchangeAuthorizationCode(
				PROVIDER_CODE,
				SERVER_VERIFIER,
				EXPECTED_NONCE))
				.isInstanceOf(GoogleOidcAuthorizationCodeRejectedException.class)
				.hasMessage("Google OIDC authorization code was rejected.")
				.hasMessageNotContaining(PROVIDER_CODE)
				.hasMessageNotContaining(CLIENT_SECRET)
				.hasMessageNotContaining("authorization code rejected");

		fixture.server().verify();
	}

	@Test
	@DisplayName("maps provider network failures to a generic unavailable error")
	void mapsProviderFailureWithoutSensitiveDetails() {
		Fixture fixture = fixture(enabledProperties());
		expectDiscovery(fixture.server());
		fixture.server().expect(requestTo(TOKEN_ENDPOINT))
				.andExpect(method(HttpMethod.POST))
				.andRespond(withServiceUnavailable()
						.contentType(MediaType.APPLICATION_JSON)
						.body(json(Map.of("error", "temporarily_unavailable"))));

		assertThatThrownBy(() -> fixture.adapter().exchangeAuthorizationCode(
				PROVIDER_CODE,
				SERVER_VERIFIER,
				EXPECTED_NONCE))
				.isInstanceOf(GoogleOidcProviderUnavailableException.class)
				.hasMessage("Google OIDC provider is unavailable.")
				.hasMessageNotContaining(PROVIDER_CODE)
				.hasMessageNotContaining(CLIENT_SECRET);

		fixture.server().verify();
	}

	@Test
	@DisplayName("does not create an authorization URL while Google authentication is disabled")
	void refusesOidcOperationsWhenDisabled() {
		Fixture fixture = fixture(new GoogleOidcProperties());
		GoogleOidcProperties properties = new GoogleOidcProperties();
		GoogleAuthenticationAvailabilityPort availability =
				new GoogleOidcConfiguration().googleAuthenticationAvailabilityPort(properties);

		assertThat(availability.isEnabled()).isFalse();
		properties.setEnabled(true);
		assertThat(availability.isEnabled()).isTrue();
		assertThatThrownBy(() -> fixture.adapter().createAuthorizationUrl(
				"saved-oidc-state",
				EXPECTED_NONCE,
				CLIENT_CHALLENGE))
				.isInstanceOf(GoogleOidcProviderUnavailableException.class);
		fixture.server().verify();
	}

	private static Stream<Arguments> nonCacheableCacheControlHeaders() {
		return Stream.of(
				Arguments.of("no-store after max-age", new String[] {"public, max-age=3600, no-store"}, "30"),
				Arguments.of("no-cache after max-age", new String[] {"public, max-age=3600, no-cache"}, "30"),
				Arguments.of("no-store in a later header", new String[] {"public, max-age=3600", "no-store"}, "30"),
				Arguments.of("no-cache in a later header", new String[] {"public, max-age=3600", "no-cache"}, "30"),
				Arguments.of("no-store with a negative Age", new String[] {"no-store"}, "-3600"));
	}

	private static Stream<Arguments> invalidIdentityClaims() {
		return Stream.of(
				Arguments.of("issuer", claims("https://attacker.example.com", CLIENT_ID, SUBJECT, EMAIL, true,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("audience", claims("https://accounts.google.com", "another-client", SUBJECT, EMAIL, true,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("additional audience", new JwtClaims(
						"https://accounts.google.com", List.of(CLIENT_ID, "untrusted-client"), SUBJECT, EMAIL, true,
						EXPECTED_NONCE, CLIENT_ID, Instant.now().plusSeconds(300))),
				Arguments.of("expiration", claims("https://accounts.google.com", CLIENT_ID, SUBJECT, EMAIL, true,
						EXPECTED_NONCE, Instant.now().minusSeconds(30))),
				Arguments.of("nonce", claims("https://accounts.google.com", CLIENT_ID, SUBJECT, EMAIL, true,
						"different-nonce", Instant.now().plusSeconds(300))),
				Arguments.of("subject", claims("https://accounts.google.com", CLIENT_ID, " ", EMAIL, true,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("email verification", claims("https://accounts.google.com", CLIENT_ID, SUBJECT, EMAIL, false,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("email", claims("https://accounts.google.com", CLIENT_ID, SUBJECT, "", true,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("nonce type", claims("https://accounts.google.com", CLIENT_ID, SUBJECT, EMAIL, true,
						42, Instant.now().plusSeconds(300))),
				Arguments.of("email type", claims("https://accounts.google.com", CLIENT_ID, SUBJECT, 42, true,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("email verification type", claims("https://accounts.google.com", CLIENT_ID, SUBJECT, EMAIL, 42,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("subject type", claims("https://accounts.google.com", CLIENT_ID, List.of(SUBJECT), EMAIL, true,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("issuer type", claims(List.of("https://accounts.google.com"), CLIENT_ID, SUBJECT, EMAIL, true,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("expiration type", claims("https://accounts.google.com", CLIENT_ID, SUBJECT, EMAIL, true,
						EXPECTED_NONCE, "not-an-expiration")),
				Arguments.of("audience type", claims("https://accounts.google.com", 42, SUBJECT, EMAIL, true,
						EXPECTED_NONCE, Instant.now().plusSeconds(300))),
				Arguments.of("azp type", new JwtClaims(
						"https://accounts.google.com", CLIENT_ID, SUBJECT, EMAIL, true,
						EXPECTED_NONCE, 42, Instant.now().plusSeconds(300))));
	}

	private static JwtClaims validClaims(String nonce) {
		return claims("https://accounts.google.com", CLIENT_ID, SUBJECT, EMAIL, "true",
				nonce, Instant.now().plusSeconds(300));
	}

	private static JwtClaims claims(
			Object issuer,
			Object audience,
			Object subject,
			Object email,
			Object emailVerified,
		Object nonce,
		Object expiration) {
		return new JwtClaims(issuer, audience, subject, email, emailVerified, nonce, null, expiration);
	}

	private static Fixture fixture(GoogleOidcProperties properties) {
		RestClient.Builder builder = RestClient.builder();
		MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
		return new Fixture(
				new GoogleOidcAuthenticationAdapter(properties, builder.build(), OBJECT_MAPPER),
				server);
	}

	private static GoogleOidcProperties enabledProperties() {
		GoogleOidcProperties properties = new GoogleOidcProperties();
		properties.setEnabled(true);
		properties.setClientId(CLIENT_ID);
		properties.setClientSecret(CLIENT_SECRET);
		properties.setBackendCallbackUri(BACKEND_CALLBACK_URI);
		properties.validate();
		return properties;
	}

	private static void expectDiscovery(MockRestServiceServer server) {
		server.expect(requestTo(DISCOVERY_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(discoveryDocument(), MediaType.APPLICATION_JSON)
						.header("Cache-Control", "public, max-age=600"));
	}

	private static void expectDiscoveryWithCacheControl(
			MockRestServiceServer server,
			ExpectedCount expectedCount,
			String age,
			String... cacheControlHeaders) {
		server.expect(expectedCount, requestTo(DISCOVERY_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(discoveryDocument(), MediaType.APPLICATION_JSON)
						.header("Cache-Control", cacheControlHeaders)
						.header("Age", age));
	}

	private static void expectTokenExchange(
			MockRestServiceServer server,
			String idToken,
			String providerCode,
			String serverVerifier) {
		server.expect(requestTo(TOKEN_ENDPOINT))
				.andExpect(method(HttpMethod.POST))
				.andExpect(content().formData(tokenForm(providerCode, serverVerifier)))
				.andRespond(withSuccess(tokenResponse(idToken), MediaType.APPLICATION_JSON));
	}

	private static MultiValueMap<String, String> tokenForm(String providerCode, String serverVerifier) {
		MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
		form.add("grant_type", "authorization_code");
		form.add("code", providerCode);
		form.add("client_id", CLIENT_ID);
		form.add("client_secret", CLIENT_SECRET);
		form.add("redirect_uri", BACKEND_CALLBACK_URI);
		form.add("code_verifier", serverVerifier);
		return form;
	}

	private static void expectJwks(MockRestServiceServer server, String jwks) {
		server.expect(requestTo(JWKS_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(jwks, MediaType.APPLICATION_JSON)
						.header("Cache-Control", "public, max-age=3600"));
	}

	private static void expectJwksWithCacheControl(
			MockRestServiceServer server,
			String jwks,
			String age,
			String... cacheControlHeaders) {
		server.expect(requestTo(JWKS_URI))
				.andExpect(method(HttpMethod.GET))
				.andRespond(withSuccess(jwks, MediaType.APPLICATION_JSON)
						.header("Cache-Control", cacheControlHeaders)
						.header("Age", age));
	}

	private static void awaitLatch(CountDownLatch latch) throws IOException {
		try {
			if (!latch.await(5, TimeUnit.SECONDS)) {
				throw new IOException("Timed out waiting for a test coordination latch.");
			}
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while waiting for a test coordination latch.", exception);
		}
	}

	private static ExecutorService trackedExecutor(int count, List<Thread> workers) {
		return Executors.newFixedThreadPool(count, task -> {
			Thread worker = new Thread(task);
			workers.add(worker);
			return worker;
		});
	}

	private static void awaitRefreshWaiters(List<Thread> workers, int expected) {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
		while (System.nanoTime() < deadline) {
			long waiting = workers.stream()
					.filter(worker -> worker.getState() == Thread.State.WAITING)
					.filter(worker -> Arrays.stream(worker.getStackTrace()).anyMatch(frame ->
							frame.getClassName().equals(GoogleOidcAuthenticationAdapter.class.getName())
									&& frame.getMethodName().equals("awaitRefresh")))
					.count();
			if (waiting >= expected) {
				return;
			}
			LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
		}
		throw new AssertionError("Concurrent refresh callers did not wait for the shared result.");
	}

	private static void awaitBarrier(CyclicBarrier barrier) throws IOException {
		try {
			barrier.await(5, TimeUnit.SECONDS);
		} catch (InterruptedException exception) {
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while waiting for concurrent token responses.", exception);
		} catch (BrokenBarrierException | TimeoutException exception) {
			throw new IOException("Concurrent token responses did not reach their barrier.", exception);
		}
	}

	private static String discoveryDocument() {
		return json(Map.of(
				"issuer", "https://accounts.google.com",
				"authorization_endpoint", AUTHORIZATION_ENDPOINT,
				"token_endpoint", TOKEN_ENDPOINT,
				"jwks_uri", JWKS_URI));
	}

	private static String tokenResponse(String idToken) {
		return json(Map.of(
				"access_token", "test-access-token-never-returned",
				"expires_in", 3600,
				"id_token", idToken,
				"token_type", "Bearer"));
	}

	private static String jwksJson(String keyId, KeyPair keyPair) {
		RSAPublicKey publicKey = (RSAPublicKey) keyPair.getPublic();
		return json(Map.of(
				"keys", List.of(Map.of(
						"kty", "RSA",
						"alg", "RS256",
						"use", "sig",
						"kid", keyId,
						"n", base64UrlUnsigned(publicKey.getModulus()),
						"e", base64UrlUnsigned(publicKey.getPublicExponent())))));
	}

	private static String signedIdToken(KeyPair keyPair, String keyId, JwtClaims claims) {
		Map<String, Object> claimValues = new java.util.LinkedHashMap<>();
		claimValues.put("iss", claims.issuer());
		claimValues.put("aud", claims.audience());
		claimValues.put("sub", claims.subject());
		claimValues.put("email", claims.email());
		claimValues.put("email_verified", claims.emailVerified());
		claimValues.put("nonce", claims.nonce());
		if (claims.azp() != null) claimValues.put("azp", claims.azp());
		Object expiration = claims.expiration();
		claimValues.put("exp", expiration instanceof Instant instant ? Date.from(instant) : expiration);
		return Jwts.builder()
				.setHeaderParam("kid", keyId)
				.addClaims(claimValues)
				.signWith(keyPair.getPrivate(), SignatureAlgorithm.RS256)
				.compact();
	}

	private static String base64UrlUnsigned(BigInteger value) {
		byte[] bytes = value.toByteArray();
		if (bytes.length > 1 && bytes[0] == 0) {
			bytes = Arrays.copyOfRange(bytes, 1, bytes.length);
		}
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	private static String json(Object value) {
		try {
			return OBJECT_MAPPER.writeValueAsString(value);
		} catch (JsonProcessingException exception) {
			throw new IllegalStateException(exception);
		}
	}

	private static KeyPair createRsaKeyPair() {
		try {
			KeyPairGenerator keyPairGenerator = KeyPairGenerator.getInstance("RSA");
			keyPairGenerator.initialize(2048);
			return keyPairGenerator.generateKeyPair();
		} catch (Exception exception) {
			throw new ExceptionInInitializerError(exception);
		}
	}

	private record Fixture(GoogleOidcAuthenticationAdapter adapter, MockRestServiceServer server) {
	}

	private record JwtClaims(
			Object issuer,
			Object audience,
			Object subject,
			Object email,
			Object emailVerified,
			Object nonce,
			Object azp,
			Object expiration) {
	}
}
