package com.pikume.back.security.adapter.out.persistence;

import com.pikume.back.fixture.AgreementTestImages;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@Tag("mysql-migration")
class RefreshSessionMySqlTest {
	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(AgreementTestImages.MYSQL)
			.withDatabaseName("refresh_test").withUsername("test").withPassword("test");

	private static JdbcTemplate jdbc;
	private static TransactionTemplate transactions;
	private static RefreshTokenPersistenceAdapter sessions;

	@BeforeAll
	static void migrateLegacyDatabase() {
		var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		jdbc = new JdbcTemplate(dataSource);
		Flyway.configure().dataSource(dataSource).target("15.1").load().migrate();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE version = '15.1' AND success = 1",
				Integer.class)).isEqualTo(1);
		jdbc.update("INSERT INTO users (id, email, nickname, password, character_id) VALUES (?, ?, ?, ?, ?)",
				"legacy-user", "legacy@example.com", "legacy-user", "hash", 1);
		jdbc.update("INSERT INTO user_agreements (user_id, agreement_type, agreement_version, accepted_at) VALUES (?, ?, ?, CURRENT_TIMESTAMP)",
				"legacy-user", "TERMS", "2025-07-24");
		jdbc.update("INSERT INTO refresh_tokens (refresh_key, refresh_token, user_id) VALUES (?, ?, ?)",
				"legacy", "legacy-value", "legacy-user");
		Flyway.configure().dataSource(dataSource).load().migrate();
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'refresh_tokens'",
				Integer.class)).isZero();
		transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
		transactions.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_READ_COMMITTED);
		sessions = new RefreshTokenPersistenceAdapter(jdbc);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_agreements WHERE user_id = 'legacy-user'",
				Integer.class)).isEqualTo(1);
		start("legacy-user", "phone", "initial");
		assertThat(rotate("initial", "next")).isPresent();
		jdbc.update("DELETE FROM refresh_sessions");
		jdbc.update("DELETE FROM user_agreements WHERE user_id = 'legacy-user'");
		jdbc.update("DELETE FROM users WHERE id = 'legacy-user'");
	}

	@BeforeEach
	void prepareUsers() {
		jdbc.update("DELETE FROM refresh_sessions");
		jdbc.update("DELETE FROM users");
		for (String id : new String[]{"user-a", "user-b"}) {
			jdbc.update("INSERT INTO users (id, email, nickname, password, character_id) VALUES (?, ?, ?, ?, ?)",
					id, id + "@example.com", id, "hash", 1);
		}
	}

	@Test
	void rotatesAndRevokesOnlyTheReusedFamily() throws Exception {
		start("user-a", "phone", "a");
		start("user-a", "tablet", "b");
		start("user-b", "phone", "c");
		var rotated = rotate("a", "d").orElseThrow();
		assertThat(rotated.userId()).isEqualTo("user-a");
		assertThat(rotated.expiresInSeconds()).isBetween(604790L, 604800L);
		assertThat(rotate("d", "e")).isPresent();
		assertThat(rotate("a", "f")).isEmpty();
		assertThat(rotate("e", "g")).isEmpty();
		assertThat(rotate("b", "h")).isPresent();
		assertThat(rotate("c", "i")).isPresent();
		String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
				.digest(token("a").getBytes(StandardCharsets.US_ASCII)));
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_session_tokens WHERE token_hash = ?",
				Integer.class, hash)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_session_tokens WHERE token_hash = ?",
				Integer.class, token("a"))).isZero();
	}

	@Test
	void reloginAndConsumedTokenLogoutPreserveNewFamilyAndOtherDevices() {
		start("user-a", "phone", "a");
		start("user-a", "tablet", "b");
		assertThat(rotate("a", "c")).isPresent();
		assertThat(inTransaction(() -> sessions.revokeByToken(token("a"), "wrong"))).isEmpty();
		assertThat(inTransaction(() -> sessions.revokeByToken(token("a"), null))).contains(new RefreshSessionPort.RevokedSession("user-a", "phone"));
		assertThat(rotate("c", "d")).isEmpty();
		start("user-a", "phone", "e");
		assertThat(inTransaction(() -> sessions.revokeByToken(token("a"), "phone")))
				.contains(new RefreshSessionPort.RevokedSession("user-a", "phone"));
		assertThat(inTransaction(() -> sessions.lockAndHasActiveSession("user-a", "phone"))).isTrue();
		assertThat(rotate("e", "f")).isPresent();
		assertThat(rotate("b", "g")).isPresent();
		start("user-a", "phone", "h");
		assertThat(rotate("f", "i")).isEmpty();
		assertThat(rotate("h", "j")).isPresent();
	}

	@Test
	void expiresAndCleansHistory() {
		start("user-a", "phone", "a");
		assertThat(rotate("a", "b")).isPresent();
		jdbc.update("UPDATE refresh_sessions SET expires_at = ?",
				Instant.now().getEpochSecond() - 1);
		assertThat(rotate("b", "c")).isEmpty();
		inTransaction(() -> { sessions.deleteExpiredSessions(); return null; });
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_session_tokens", Integer.class)).isZero();
	}

	@Test
	void failedInsertRollsBackConsumption() {
		start("user-a", "phone", "a");
		start("user-b", "phone", "b");
		assertThatThrownBy(() -> rotate("a", "b")).isInstanceOf(DuplicateKeyException.class);
		assertThat(rotate("a", "c")).isPresent();
	}

	@Test
	void deviceIdsAreCaseSensitiveForSessionsAndPushTokens() {
		start("user-a", "PhoneA", "a");
		start("user-a", "phonea", "b");
		jdbc.update("DELETE FROM fcm");
		jdbc.update("INSERT INTO fcm (user_id, device_id, token) VALUES (?, ?, ?)", "user-a", "PhoneA", "one");
		jdbc.update("INSERT INTO fcm (user_id, device_id, token) VALUES (?, ?, ?)", "user-a", "phonea", "two");
		inTransaction(() -> { sessions.revokeDevice("user-a", "PhoneA"); return null; });
		assertThat(inTransaction(() -> sessions.lockAndHasActiveSession("user-a", "PhoneA"))).isFalse();
		assertThat(inTransaction(() -> sessions.lockAndHasActiveSession("user-a", "phonea"))).isTrue();
		assertThat(jdbc.update("DELETE FROM fcm WHERE user_id = ? AND device_id = ?", "user-a", "PhoneA")).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT device_id FROM fcm WHERE user_id = ?", String.class, "user-a"))
				.isEqualTo("phonea");
		assertThat(rotate("a", "c")).isEmpty();
		assertThat(rotate("b", "d")).isPresent();
	}

	@Test
	void committedLogoutSurvivesPushFailureAndCleanupPreservesRelogin() {
		start("user-a", "phone", "a");
		inTransaction(() -> { sessions.revokeDevice("user-a", "phone"); return null; });
		assertThatThrownBy(() -> inTransaction(() -> {
			if (!sessions.lockAndHasActiveSession("user-a", "phone")) throw new IllegalStateException("push unavailable");
			return null;
		})).isInstanceOf(IllegalStateException.class);
		assertThat(rotate("a", "b")).isEmpty();
		start("user-a", "phone", "c");
		assertThat(inTransaction(() -> sessions.lockAndHasActiveSession("user-a", "phone"))).isTrue();
		assertThat(rotate("c", "d")).isPresent();
	}

	@Test
	void concurrentFirstLoginsForDifferentAccountsAndDevicesSucceed() throws Exception {
		var executor = Executors.newFixedThreadPool(3);
		try {
			for (int round = 0; round < 20; round++) {
				jdbc.update("DELETE FROM refresh_sessions");
				var ready = new CountDownLatch(3);
				var go = new CountDownLatch(1);
				var first = executor.submit(() -> { ready.countDown(); go.await(); start("user-a", "web", "a"); return true; });
				var second = executor.submit(() -> { ready.countDown(); go.await(); start("user-b", "app", "b"); return true; });
				var third = executor.submit(() -> { ready.countDown(); go.await(); start("user-a", "app", "c"); return true; });
				assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
				go.countDown();
				assertThat(first.get(15, TimeUnit.SECONDS)).isTrue();
				assertThat(second.get(15, TimeUnit.SECONDS)).isTrue();
				assertThat(third.get(15, TimeUnit.SECONDS)).isTrue();
				assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM refresh_sessions WHERE revoked = false", Integer.class)).isEqualTo(3);
			}
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void concurrentRotationHasOneWinnerAndRevokesItsSuccessor() throws Exception {
		start("user-a", "phone", "a");
		start("user-b", "phone", "other");
		var ready = new CountDownLatch(2);
		var go = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			var first = executor.submit(() -> { ready.countDown(); go.await(); return rotate("a", "b"); });
			var second = executor.submit(() -> { ready.countDown(); go.await(); return rotate("a", "c"); });
			assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
			go.countDown();
			var one = first.get(15, TimeUnit.SECONDS);
			var two = second.get(15, TimeUnit.SECONDS);
			assertThat(one.isPresent() ^ two.isPresent()).isTrue();
			assertThat(rotate(one.isPresent() ? "b" : "c", "d")).isEmpty();
			assertThat(rotate("other", "other-next")).isPresent();
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void logoutAndRotationCannotResurrectSession() throws Exception {
		start("user-a", "phone", "a");
		var go = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			var rotation = executor.submit(() -> { go.await(); return rotate("a", "b"); });
			var logout = executor.submit(() -> { go.await(); return inTransaction(() -> sessions.revokeByToken(token("a"), "phone")); });
			go.countDown();
			rotation.get(15, TimeUnit.SECONDS);
			logout.get(15, TimeUnit.SECONDS);
			assertThat(rotate("b", "c")).isEmpty();
		} finally {
			executor.shutdownNow();
		}
	}

	private static void start(String user, String device, String token) {
		inTransaction(() -> { sessions.startSession(user, device, token(token)); return null; });
	}

	private static Optional<RefreshSessionPort.Rotation> rotate(String oldToken, String newToken) {
		return inTransaction(() -> sessions.rotate(token(oldToken), token(newToken)));
	}

	private static <T> T inTransaction(Callable<T> action) {
		return transactions.execute(status -> {
			try { return action.call(); }
			catch (RuntimeException exception) { throw exception; }
			catch (Exception exception) { throw new IllegalStateException(exception); }
		});
	}

	private static String token(String value) {
		byte[] bytes = new byte[32];
		byte[] input = value.getBytes(StandardCharsets.UTF_8);
		System.arraycopy(input, 0, bytes, 0, input.length);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}
}
