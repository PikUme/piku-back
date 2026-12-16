package com.pikume.back.user.auth.adapter.out.cache;

import com.pikume.back.user.auth.application.dto.GoogleAuthenticationProofResult;
import com.pikume.back.user.auth.application.exception.GoogleAuthException;
import com.pikume.back.user.auth.application.model.GoogleOidcIdentity;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.data.redis.connection.DataType;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;

@Testcontainers
@DisplayName("Redis Google authentication store")
class RedisGoogleAuthenticationStoreAdapterIntegrationTest {

	private static final String GOOGLE_AUTH_PREFIX = "google-auth:{auth}:";
	private static final DefaultRedisScript<Long> PEXPIRETIME = new DefaultRedisScript<>(
			"return redis.call('PEXPIRETIME', KEYS[1])", Long.class);
	private static final DefaultRedisScript<Long> EXPIRE_NOW = new DefaultRedisScript<>(
			"return redis.call('PEXPIRE', KEYS[1], 0)", Long.class);

	@Container
	private static final GenericContainer<?> REDIS =
			new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	private static LettuceConnectionFactory redisConnection;
	private static StringRedisTemplate redis;

	@BeforeAll
	static void connectRedis() {
		redisConnection = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
		redisConnection.afterPropertiesSet();
		redis = new StringRedisTemplate(redisConnection);
		redis.afterPropertiesSet();
	}

	@AfterAll
	static void closeRedis() {
		if (redisConnection != null) redisConnection.destroy();
	}

	@BeforeEach
	void clearRedis() {
		redis.getConnectionFactory().getConnection().serverCommands().flushDb();
	}

	@Test
	@DisplayName("각 인증 단계와 조회 키는 해당 UTC 만료 시각을 따르고 원문 자격을 저장하지 않는다")
	void storesHashedCredentialsWithStageSpecificUtcExpiry() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);

		assertExpiryAt("attempt", epochMillis(flow.attemptExpiresAt()), 1_000);
		assertExpiryAt("oidc", epochMillis(flow.attemptExpiresAt()), 1_000);
		assertRedisDoesNotContain(
				flow.oidcState(), flow.clientVerifier(), GoogleAuthenticationRedisTestFixture.PROVIDER_CODE);

		long callbackExpiryLowerBound = Instant.now().plusSeconds(60).toEpochMilli() - 100;
		fixture.complete(flow);
		long callbackExpiryUpperBound = Instant.now().plusSeconds(60).toEpochMilli() + 100;
		assertExpiryBetween("completion", callbackExpiryLowerBound, callbackExpiryUpperBound);
		assertExpiryBetween("active", callbackExpiryLowerBound, callbackExpiryUpperBound);
		assertThat(fixture.oidc.exchangedProviderCode)
				.isEqualTo(GoogleAuthenticationRedisTestFixture.PROVIDER_CODE);
		assertThat(fixture.oidc.exchangedOidcPkceVerifier).isNotBlank();
		assertThat(fixture.oidc.exchangedNonce).isEqualTo(fixture.oidc.nonce);

		assertThat(fixture.clientCallback.successRedirectCount).isEqualTo(1);
		assertThat(fixture.clientCallback.errorRedirectCount).isZero();
		assertThatThrownBy(() -> fixture.lifecycle.handle(
					flow.oidcState(), GoogleAuthenticationRedisTestFixture.PROVIDER_CODE, null))
				.isInstanceOfSatisfying(GoogleAuthException.class,
						exception -> assertThat(exception.code()).isEqualTo("GOOGLE_INVALID_REQUEST"));
		assertThat(fixture.clientCallback.successRedirectCount).isEqualTo(1);
		assertThat(fixture.clientCallback.errorRedirectCount).isZero();
		String completionCode = fixture.clientCallback.completionCode;
		assertThat(completionCode).isNotBlank();
		assertThat(fixture.clientCallback.clientState).isEqualTo(flow.clientState());
		assertRedisDoesNotContain(flow.oidcState(), flow.clientVerifier(),
				GoogleAuthenticationRedisTestFixture.PROVIDER_CODE, completionCode);

		GoogleAuthenticationProofResult proof = fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LOGIN, null);
		assertExpiryAt("proof", epochMillis(proof.expiresAt()), 1_000);
		assertExpiryAt("active", epochMillis(proof.expiresAt()), 1_000);
		assertRedisDoesNotContain(flow.oidcState(), flow.clientVerifier(),
				GoogleAuthenticationRedisTestFixture.PROVIDER_CODE, completionCode, proof.googleProofToken());

		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isPresent();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isPresent();
		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
	}

	@Test
	@DisplayName("다른 verifier·회원·목적·client 요청은 유효 자격을 보존한다")
	void rejectsWrongVerifierMemberPurposeAndClientWithoutConsumingCredentials() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		String userId = "protected-user-a";
		var flow = fixture.start(GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, userId);
		fixture.complete(flow);
		String completionCode = fixture.clientCallback.completionCode;

		assertInvalidCredential(() -> fixture.exchange(
				flow, "wrong-verifier-" + flow.clientVerifier(), GoogleAuthenticationPurpose.LINK, userId));
		assertInvalidCredential(() -> fixture.lifecycle.exchange(
				flow.attemptId(), completionCode, flow.clientVerifier(),
				GoogleAuthenticationPurpose.LINK, "protected-user-b"));
		assertInvalidCredential(() -> fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.INITIAL_PASSWORD, userId));

		GoogleAuthenticationProofResult proof = fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LINK, userId);
		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.MOBILE, userId))
				.isEmpty();
		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB,
				"protected-user-b"))
				.isEmpty();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.INITIAL_PASSWORD,
				GoogleAuthenticationClient.WEB, userId))
				.isEmpty();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK,
				GoogleAuthenticationClient.MOBILE, userId))
				.isEmpty();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK,
				GoogleAuthenticationClient.WEB, "protected-user-b"))
				.isEmpty();
		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, userId))
				.isPresent();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, userId))
				.isPresent();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, userId))
				.isEmpty();
	}

	@Test
	@DisplayName("인증 취소는 완료 증거를 무효화하고 잘못된 verifier는 취소하지 않는다")
	void cancellationInvalidatesActiveProofOnlyAfterVerifierMatches() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		String userId = "protected-user-cancel";
		var flow = fixture.start(GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, userId);
		fixture.complete(flow);
		GoogleAuthenticationProofResult proof = fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LINK, userId);

		assertInvalidCredential(() -> fixture.lifecycle.cancel(
				flow.attemptId(), "wrong-cancel-verifier-" + flow.clientVerifier()));
		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, userId))
				.isPresent();

		fixture.lifecycle.cancel(flow.attemptId(), flow.clientVerifier());

		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, userId))
				.isEmpty();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, userId))
				.isEmpty();
		assertThat(keysFor("proof")).isEmpty();
	}

	@Test
	@DisplayName("기존 시도 키가 만료돼도 완료 코드의 새 만료 시각으로 교환할 수 있다")
	void completionExpiryIsIndependentFromTheOriginalAttemptExpiry() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		long completionExpiryLowerBound = Instant.now().plusSeconds(60).toEpochMilli() - 100;
		fixture.complete(flow);
		long completionExpiryUpperBound = Instant.now().plusSeconds(60).toEpochMilli() + 100;
		assertExpiryBetween("completion", completionExpiryLowerBound, completionExpiryUpperBound);

		assertThat(keysFor("attempt")).isEmpty();
		assertThat(keysFor("completion")).isNotEmpty();

		GoogleAuthenticationProofResult proof = fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LOGIN, null);
		assertExpiryAt("proof", epochMillis(proof.expiresAt()), 1_000);

		expireImmediately("proof");
		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
		assertThat(keysFor("proof")).isEmpty();
	}

	@Test
	@DisplayName("완료 코드 TTL 만료 뒤에는 증거를 교환할 수 없다")
	void expiredCompletionLookupCannotIssueProof() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		fixture.complete(flow);
		String completionCode = fixture.clientCallback.completionCode;

		expireImmediately("completion");
		expireImmediately("active");

		assertInvalidCredential(() -> fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LOGIN, null));
		assertThat(keysFor("completion")).isEmpty();
		assertThat(keysFor("proof")).isEmpty();
		assertThat(completionCode).isNotBlank();
	}

	@ParameterizedTest
	@ValueSource(strings = {"oidc", "attempt"})
	@DisplayName("TTL이 없는 OIDC 또는 시도 키는 남아 있어도 callback을 진행하지 않는다")
	void rejectsCallbackWhenCredentialHasNoExpiry(String stage) {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		String key = persistStage(stage);

		assertThatThrownBy(() -> fixture.complete(flow))
				.isInstanceOfSatisfying(GoogleAuthException.class,
						exception -> assertThat(exception.code()).isEqualTo("GOOGLE_INVALID_REQUEST"));
		assertThat(redis.hasKey(key)).isTrue();
		assertThat(keysFor("completion")).isEmpty();
		assertThat(fixture.oidc.exchangedProviderCode).isNull();
	}

	@Test
	@DisplayName("callback 처리 중 시도 키의 TTL이 사라지면 완료 코드를 발급하지 않는다")
	void rejectsCallbackCompletionWhenAttemptHasNoExpiry() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		String oidcKey = keysFor("oidc").iterator().next();
		String oidcHash = oidcKey.substring((GOOGLE_AUTH_PREFIX + "oidc:").length());
		var attempt = fixture.store.claimCallbackByOidcStateHash(oidcHash).orElseThrow();
		String key = persistStage("attempt");

		assertThat(fixture.store.completeCallback(attempt.getAttemptId(), "completion-hash",
				new GoogleOidcIdentity("subject", "google@example.test"),
				LocalDateTime.now(ZoneOffset.UTC).plusMinutes(1))).isFalse();
		assertThat(redis.hasKey(key)).isTrue();
		assertThat(keysFor("completion")).isEmpty();
	}

	@Test
	@DisplayName("완료 코드 키에 TTL이 없으면 키가 남아 있어도 증거를 발급하지 않는다")
	void rejectsCompletionWithoutExpiry() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		fixture.complete(flow);
		String key = persistStage("completion");

		assertInvalidCredential(() -> fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LOGIN, null));
		assertThat(redis.hasKey(key)).isTrue();
		assertThat(keysFor("proof")).isEmpty();
	}

	@Test
	@DisplayName("TTL이 없는 증거 키는 조회하거나 소비할 수 없다")
	void rejectsProofWithoutExpiry() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		fixture.complete(flow);
		var proof = fixture.exchange(flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LOGIN, null);
		String key = persistStage("proof");

		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
		assertThat(redis.hasKey(key)).isTrue();
	}

	@Test
	@DisplayName("Google 공급자 취소는 완료 코드를 발급하지 않고 시도를 종료한다")
	void providerCancellationTerminatesAttemptWithoutIssuingCredentials() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);

		fixture.lifecycle.handle(flow.oidcState(), null, "access_denied");

		assertThat(fixture.clientCallback.errorCode).isEqualTo("GOOGLE_CANCELLED");
		assertThat(fixture.clientCallback.errorRedirectCount).isEqualTo(1);
		assertThat(fixture.clientCallback.completionCode).isNull();
		assertThat(keysFor("attempt")).isEmpty();
		assertThat(keysFor("completion")).isEmpty();
		assertThatThrownBy(() -> fixture.lifecycle.handle(
					flow.oidcState(), GoogleAuthenticationRedisTestFixture.PROVIDER_CODE, null))
				.isInstanceOfSatisfying(GoogleAuthException.class,
						exception -> assertThat(exception.code()).isEqualTo("GOOGLE_INVALID_REQUEST"));
		assertThat(fixture.clientCallback.errorRedirectCount).isEqualTo(1);
	}

	@Test
	@DisplayName("만료된 OIDC state는 거절하고 앱 callback으로 redirect하지 않는다")
	void expiredOidcStateIsRejectedWithoutRedirecting() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		expireImmediately("oidc");

		assertThatThrownBy(() -> fixture.lifecycle.handle(
					flow.oidcState(), GoogleAuthenticationRedisTestFixture.PROVIDER_CODE, null))
				.isInstanceOfSatisfying(GoogleAuthException.class,
						exception -> assertThat(exception.code()).isEqualTo("GOOGLE_INVALID_REQUEST"));

		assertThat(fixture.clientCallback.successRedirectCount).isZero();
		assertThat(fixture.clientCallback.errorRedirectCount).isZero();
		assertThat(fixture.oidc.exchangedProviderCode).isNull();
	}

	@Test
	@DisplayName("취소와 완료 코드 교환이 경쟁해도 취소 완료 뒤에는 증거를 사용할 수 없다")
	void cancellationWinsAgainstOrRevokesAConcurrentProofExchange() throws Exception {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		String userId = "protected-user-race";
		var flow = fixture.start(GoogleAuthenticationPurpose.LINK, GoogleAuthenticationClient.WEB, userId);
		fixture.complete(flow);
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);

		try {
			Future<java.util.Optional<GoogleAuthenticationProofResult>> exchange = executor.submit(() -> {
				ready.countDown();
				if (!start.await(10, TimeUnit.SECONDS)) {
					throw new IllegalStateException("Timed out waiting for completion-exchange race");
				}
				try {
					return java.util.Optional.of(fixture.exchange(
							flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LINK, userId));
				} catch (GoogleAuthException exception) {
					assertThat(exception.code()).isEqualTo("GOOGLE_CREDENTIAL_INVALID");
					return java.util.Optional.empty();
				}
			});
			Future<Void> cancellation = executor.submit(() -> {
				ready.countDown();
				if (!start.await(10, TimeUnit.SECONDS)) {
					throw new IllegalStateException("Timed out waiting for proof-cancellation race");
				}
				fixture.lifecycle.cancel(flow.attemptId(), flow.clientVerifier());
				return null;
			});

			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			java.util.Optional<GoogleAuthenticationProofResult> proof = exchange.get(15, TimeUnit.SECONDS);
			cancellation.get(15, TimeUnit.SECONDS);

			assertThat(proof).isNotNull();
			proof.ifPresent(result -> assertThat(fixture.credentials.findValid(
					result.googleProofToken(), GoogleAuthenticationPurpose.LINK,
					GoogleAuthenticationClient.WEB, userId)).isEmpty());
			assertThat(keysFor("completion")).isEmpty();
			assertThat(keysFor("proof")).isEmpty();
		} finally {
			start.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	@DisplayName("동일 증거의 동시 소비는 Redis에서 한 번만 성공한다")
	void allowsOnlyOneConcurrentProofConsumption() throws Exception {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		fixture.complete(flow);
		GoogleAuthenticationProofResult proof = fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LOGIN, null);
		CountDownLatch ready = new CountDownLatch(2);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);

		try {
			Future<Boolean> first = executor.submit(() -> consumeAfterSignal(fixture, flow, proof, ready, start));
			Future<Boolean> second = executor.submit(() -> consumeAfterSignal(fixture, flow, proof, ready, start));

			assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
			start.countDown();
			assertThat(List.of(first.get(15, TimeUnit.SECONDS), second.get(15, TimeUnit.SECONDS)))
					.containsExactlyInAnyOrder(true, false);
		} finally {
			start.countDown();
			executor.shutdownNow();
		}

		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
	}

	@Test
	@DisplayName("실행 결과를 잃은 소비 응답은 같은 증거로 재시도할 수 없다")
	void lostRedisConsumptionResponseDoesNotMakeProofRetryable() {
		AtomicBoolean loseNextScriptReply = new AtomicBoolean(false);
		StringRedisTemplate responseLosingRedis = redisWithLostNextScriptReply(redis, loseNextScriptReply);
		GoogleAuthenticationRedisTestFixture fixture =
				new GoogleAuthenticationRedisTestFixture(responseLosingRedis);
		var flow = fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		fixture.complete(flow);
		GoogleAuthenticationProofResult proof = fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LOGIN, null);

		loseNextScriptReply.set(true);
		assertThatThrownBy(() -> fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isInstanceOfSatisfying(GoogleAuthException.class,
						exception -> assertThat(exception.code()).isEqualTo("GOOGLE_UNAVAILABLE"));

		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
	}

	@Test
	@DisplayName("Redis 장애는 인증 시도 발급을 실패 처리한다")
	void unavailableRedisFailsAttemptCreation() {
		LettuceConnectionFactory unavailableConnection = new LettuceConnectionFactory(
				new RedisStandaloneConfiguration("127.0.0.1", 1),
				LettuceClientConfiguration.builder().commandTimeout(Duration.ofMillis(500)).build());
		unavailableConnection.afterPropertiesSet();
		StringRedisTemplate unavailableRedis = new StringRedisTemplate(unavailableConnection);
		unavailableRedis.afterPropertiesSet();
		GoogleAuthenticationRedisTestFixture fixture =
				new GoogleAuthenticationRedisTestFixture(unavailableRedis);

		try {
			assertThatThrownBy(() -> fixture.start(
					GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
					.isInstanceOfSatisfying(GoogleAuthException.class,
							exception -> assertThat(exception.code()).isEqualTo("GOOGLE_UNAVAILABLE"));
			assertThat(keysFor("attempt")).isEmpty();
		} finally {
			unavailableConnection.destroy();
		}
	}

	private static boolean consumeAfterSignal(
			GoogleAuthenticationRedisTestFixture fixture,
			GoogleAuthenticationRedisTestFixture.Flow flow,
			GoogleAuthenticationProofResult proof,
			CountDownLatch ready,
			CountDownLatch start) throws InterruptedException {
		ready.countDown();
		if (!start.await(10, TimeUnit.SECONDS)) {
			throw new IllegalStateException("Timed out waiting for proof-consumption start");
		}
		return fixture.credentials.consume(
				proof.googleProofToken(), flow.purpose(), flow.client(), flow.userId()).isPresent();
	}

	@SuppressWarnings({"rawtypes", "unchecked"})
	private static StringRedisTemplate redisWithLostNextScriptReply(
			StringRedisTemplate delegate,
			AtomicBoolean loseReply) {
		StringRedisTemplate spy = spy(delegate);
		doAnswer(invocation -> {
			Object result = invocation.callRealMethod();
			if (loseReply.compareAndSet(true, false)) {
				throw new RedisConnectionFailureException(
						"Redis applied the script but its response was lost",
						new SocketTimeoutException("Lost the script response"));
			}
			return result;
		}).when(spy).execute(any(RedisScript.class), anyList(), any(Object[].class));
		return spy;
	}

	private void assertInvalidCredential(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
		assertThatThrownBy(action)
				.isInstanceOfSatisfying(GoogleAuthException.class,
						exception -> assertThat(exception.code()).isEqualTo("GOOGLE_CREDENTIAL_INVALID"));
	}

	private void assertExpiryAt(String stage, long expectedEpochMillis, long toleranceMillis) {
		Set<String> keys = keysFor(stage);
		assertThat(keys).isNotEmpty();
		for (String key : keys) {
			Long actualEpochMillis = redis.execute(PEXPIRETIME, List.of(key));
			assertThat(actualEpochMillis)
					.isBetween(expectedEpochMillis - toleranceMillis, expectedEpochMillis + toleranceMillis);
		}
	}

	private void assertExpiryBetween(String stage, long lowerEpochMillis, long upperEpochMillis) {
		Set<String> keys = keysFor(stage);
		assertThat(keys).isNotEmpty();
		for (String key : keys) {
			Long actualEpochMillis = redis.execute(PEXPIRETIME, List.of(key));
			assertThat(actualEpochMillis).isBetween(lowerEpochMillis, upperEpochMillis);
		}
	}

	private String persistStage(String stage) {
		Set<String> keys = keysFor(stage);
		assertThat(keys).hasSize(1);
		String key = keys.iterator().next();
		assertThat(redis.persist(key)).isTrue();
		assertThat(redis.getExpire(key, TimeUnit.MILLISECONDS)).isEqualTo(-1L);
		return key;
	}

	private void expireImmediately(String stage) {
		Set<String> keys = keysFor(stage);
		assertThat(keys).isNotEmpty();
		for (String key : keys) {
			assertThat(redis.execute(EXPIRE_NOW, List.of(key))).isEqualTo(1L);
		}
		assertThat(keysFor(stage)).isEmpty();
	}

	private Set<String> keysFor(String stage) {
		Set<String> keys = redis.keys(GOOGLE_AUTH_PREFIX + stage + ":*");
		return keys == null ? Set.of() : keys;
	}

	private static long epochMillis(java.time.LocalDateTime value) {
		return value.toInstant(ZoneOffset.UTC).toEpochMilli();
	}

	private void assertRedisDoesNotContain(String... values) {
		String snapshot = redisSnapshot();
		for (String value : values) {
			assertThat(snapshot).doesNotContain(value);
		}
	}

	private String redisSnapshot() {
		Set<String> keys = redis.keys(GOOGLE_AUTH_PREFIX + "*");
		if (keys == null || keys.isEmpty()) return "";
		List<String> values = new ArrayList<>();
		for (String key : keys) {
			values.add(key);
			DataType type = redis.type(key);
			if (type == DataType.HASH) {
				Map<Object, Object> fields = redis.opsForHash().entries(key);
				values.add(fields.toString());
			} else if (type == DataType.STRING) {
				values.add(redis.opsForValue().get(key));
			} else if (type == DataType.LIST) {
				values.add(String.valueOf(redis.opsForList().range(key, 0, -1)));
			} else if (type == DataType.SET) {
				values.add(String.valueOf(redis.opsForSet().members(key)));
			} else if (type == DataType.ZSET) {
				values.add(String.valueOf(redis.opsForZSet().rangeWithScores(key, 0, -1)));
			}
		}
		return String.join("|", values);
	}
}
