package com.pikume.back.security.adapter.out.persistence;

import com.pikume.back.fixture.AgreementTestImages;
import com.pikume.back.user.auth.application.exception.RefreshSessionStoreUnavailableException;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class RefreshTokenRedisTest {
	@Container
	private static final GenericContainer<?> REDIS = new GenericContainer<>(AgreementTestImages.REDIS).withExposedPorts(6379);
	private static LettuceConnectionFactory connections;
	private static StringRedisTemplate redis;
	private static RefreshTokenPersistenceAdapter sessions;

	@BeforeAll
	static void connect() {
		connections = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
		connections.afterPropertiesSet();
		redis = new StringRedisTemplate(connections);
		redis.afterPropertiesSet();
		sessions = new RefreshTokenPersistenceAdapter(redis);
	}

	@AfterAll
	static void close() {
		if (connections != null) connections.destroy();
	}

	@BeforeEach
	void clear() {
		redis.execute((RedisCallback<String>) connection -> { connection.serverCommands().flushDb(); return "OK"; });
	}

	@Test
	void rotatesAndRevokesOnlyTheReusedFamily() {
		start("user", "Phone:one", "sid-a", "a");
		start("user", "phone:one", "sid-b", "b");
		start("other", "Phone:one", "sid-c", "c");
		var first = rotate("a", "d").orElseThrow();
		assertThat(first.sessionId()).isEqualTo("sid-a");
		assertThat(first.expiresInSeconds()).isBetween(604790L, 604800L);
		assertThat(rotate("d", "e")).isPresent();
		assertThat(rotate("a", "f")).isEmpty();
		assertThat(rotate("e", "g")).isEmpty();
		assertThat(rotate("b", "h")).isPresent();
		assertThat(rotate("c", "i")).isPresent();
		assertThat(redis.keys("user-refresh:v1:*")).noneMatch(key -> key.contains(token("a")));
	}

	@Test
	void reloginAndLogoutPreserveNewFamilyAndRequireMatchingDevice() {
		start("user", "phone", "old", "a");
		assertThat(rotate("a", "b")).isPresent();
		start("user", "phone", "new", "c");
		assertThat(sessions.revokeWeb("user", "old", "phone", token("a"), false)).isEmpty();
		assertThat(sessions.revokeWeb("user", "new", "phone", token("a"), false)).isEmpty();
		assertThat(sessions.revokeByToken(token("a"), "wrong")).isEmpty();
		assertThat(sessions.revokeByToken(token("a"), "")).isEmpty();
		assertThat(sessions.revokeByToken(token("a"), "  ")).isEmpty();
		assertThat(sessions.revokeByToken(token("a"), null)).isPresent();
		assertThat(rotate("c", "d")).isPresent();
		assertThat(sessions.revokeWeb("user", "new", null, token("c"), true)).isPresent();
		assertThat(rotate("d", "e")).isPresent();
		assertThat(sessions.revokeWeb("user", "new", null, token("c"), false)).isPresent();
		assertThat(rotate("e", "f")).isEmpty();
	}

	@Test
	void collisionDoesNotConsumeCurrentToken() {
		start("user", "phone", "one", "a");
		start("other", "phone", "two", "b");
		assertThatThrownBy(() -> rotate("a", "b")).isInstanceOf(RefreshSessionStoreUnavailableException.class);
		assertThat(rotate("a", "c")).isPresent();
	}

	@Test
	void concurrentRotationHasOneWinnerAndRevokesSuccessor() throws Exception {
		start("user", "phone", "sid", "a");
		var executor = Executors.newFixedThreadPool(2);
		var ready = new CountDownLatch(2);
		var go = new CountDownLatch(1);
		try {
			var one = executor.submit(() -> { ready.countDown(); go.await(); return rotate("a", "b"); });
			var two = executor.submit(() -> { ready.countDown(); go.await(); return rotate("a", "c"); });
			assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
			go.countDown();
			boolean first = one.get(10, TimeUnit.SECONDS).isPresent();
			boolean second = two.get(10, TimeUnit.SECONDS).isPresent();
			assertThat(first ^ second).isTrue();
			assertThat(rotate(first ? "b" : "c", "d")).isEmpty();
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void logoutAndRotationCannotResurrectFamily() throws Exception {
		start("user", "phone", "sid", "a");
		var executor = Executors.newFixedThreadPool(2);
		var go = new CountDownLatch(1);
		try {
			var rotate = executor.submit(() -> { go.await(); return rotate("a", "b"); });
			var logout = executor.submit(() -> { go.await(); return sessions.revokeByToken(token("a"), "phone"); });
			go.countDown();
			rotate.get(10, TimeUnit.SECONDS);
			assertThat(logout.get(10, TimeUnit.SECONDS)).isPresent();
			assertThat(rotate("b", "c")).isEmpty();
			assertThat(rotate("a", "c")).isEmpty();
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void independentLoginsAndAbsoluteExpiry() throws Exception {
		var executor = Executors.newFixedThreadPool(3);
		try {
			var a = executor.submit(() -> { start("user", "Phone", "a", "a"); return true; });
			var b = executor.submit(() -> { start("user", "phone", "b", "b"); return true; });
			var c = executor.submit(() -> { start("other", "Phone", "c", "c"); return true; });
			assertThat(List.of(a.get(), b.get(), c.get())).containsOnly(true);
			var keys = redis.keys("user-refresh:v1:*");
			long expiry = keys.stream().mapToLong(key -> redis.getExpire(key)).min().orElseThrow();
			assertThat(expiry).isBetween(604790L, 604800L);
			assertThat(rotate("a", "d")).isPresent();
			keys.forEach(key -> redis.expireAt(key, new java.util.Date(0)));
			assertThat(rotate("b", "e")).isEmpty();
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void anotherRedisProcessRejectsRestoredSnapshot() {
		start("user", "phone", "sid", "a");
		assertThat(rotate("a", "b")).isPresent();
		try (var restored = new GenericContainer<>(AgreementTestImages.REDIS).withExposedPorts(6379)) {
			restored.start();
			var factory = new LettuceConnectionFactory(restored.getHost(), restored.getMappedPort(6379));
			factory.afterPropertiesSet();
			try {
				var copy = new StringRedisTemplate(factory);
				copy.afterPropertiesSet();
				var keys = redis.keys("user-refresh:v1:*");
				assertThat(keys).isNotEmpty();
				for (String key : keys) {
					long ttl = redis.getExpire(key, TimeUnit.MILLISECONDS);
					copy.opsForValue().set(key, redis.opsForValue().get(key), java.time.Duration.ofMillis(ttl));
				}
				var afterRestart = new RefreshTokenPersistenceAdapter(copy);
				assertThat(afterRestart.rotate(token("b"), token("c"))).isEmpty();
				assertThat(afterRestart.revokeByToken(token("a"), null)).isEmpty();
				afterRestart.startSession("user", "phone", "fresh", token("fresh"));
				assertThat(afterRestart.rotate(token("fresh"), token("next"))).isPresent();
			} finally {
				factory.destroy();
			}
		}
	}

	@Test
	void rotationKeepsTheOriginalAbsoluteExpiry() throws Exception {
		start("user", "phone", "sid", "a");
		var original = redis.keys("user-refresh:v1:*");
		long expiry = expiresAt(original.iterator().next());
		assertThat(original).allMatch(key -> expiresAt(key) == expiry);
		long startSecond = redisSecond();
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
		while (redisSecond() == startSecond && System.nanoTime() < deadline) Thread.sleep(50);
		assertThat(redisSecond()).isGreaterThan(startSecond);

		assertThat(rotate("a", "b")).isPresent();
		assertThat(rotate("b", "c")).isPresent();
		assertThat(redis.keys("user-refresh:v1:*")).allMatch(key -> expiresAt(key) == expiry);
	}

	private static long redisSecond() {
		var script = new org.springframework.data.redis.core.script.DefaultRedisScript<>(
				"return tonumber(redis.call('TIME')[1])", Long.class);
		return redis.execute(script, List.of());
	}

	private static long expiresAt(String key) {
		var script = new org.springframework.data.redis.core.script.DefaultRedisScript<>(
				"return redis.call('EXPIRETIME', KEYS[1])", Long.class);
		return redis.execute(script, List.of(key));
	}

	private static void start(String user, String device, String sid, String value) {
		sessions.startSession(user, device, sid, token(value));
	}
	private static java.util.Optional<RefreshSessionPort.Rotation> rotate(String old, String next) {
		return sessions.rotate(token(old), token(next));
	}
	private static String token(String value) {
		byte[] bytes = new byte[32];
		byte[] input = value.getBytes(StandardCharsets.US_ASCII);
		System.arraycopy(input, 0, bytes, 0, input.length);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
