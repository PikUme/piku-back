package com.pikume.back.user.auth.application.service;

import com.pikume.back.user.auth.application.port.in.LogoutUseCase;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.fixture.AgreementTestImages;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import com.pikume.back.user.auth.application.port.out.RevokeDevicePushTokenPort;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

@Testcontainers
@SpringJUnitConfig(RefreshLogoutMySqlTest.Config.class)
@Tag("mysql-migration")
class RefreshLogoutMySqlTest {
	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(AgreementTestImages.MYSQL)
			.withDatabaseName("logout_test").withUsername("test").withPassword("test");

	@Autowired private LogoutUseCase logout;
	@Autowired private RefreshSessionPort sessions;
	@Autowired private JdbcTemplate jdbc;
	@Autowired private TestPushTokens push;

	@BeforeEach
	void prepare() {
		jdbc.update("DELETE FROM fcm");
		jdbc.update("DELETE FROM refresh_sessions");
		jdbc.update("DELETE FROM users");
		jdbc.update("INSERT INTO users (id, email, nickname, password, character_id) VALUES (?, ?, ?, ?, ?)",
				"user-a", "user-a@example.com", "user-a", "hash", 1);
		jdbc.update("INSERT INTO fcm (user_id, device_id, token) VALUES (?, ?, ?)", "user-a", "phone", "push");
		push.fail = false;
		push.calls = 0;
	}

	@Test
	void reusedFamilyStillCleansPushOnExplicitLogout() {
		sessions.startSession("user-a", "phone", token("a"));
		assertThat(sessions.rotate(token("a"), token("b"))).isPresent();
		assertThat(sessions.rotate(token("a"), token("c"))).isEmpty();

		logout.logoutWithRefreshToken(token("b"), "phone");

		assertThat(push.calls).isEqualTo(1);
		assertThat(pushCount()).isZero();
		assertThat(sessions.rotate(token("b"), token("d"))).isEmpty();
	}

	@Test
	void expiredFamilyStillCleansPushOnExplicitLogout() {
		sessions.startSession("user-a", "phone", token("a"));
		jdbc.update("UPDATE refresh_sessions SET expires_at = 1");

		logout.logoutWithRefreshToken(token("a"), null);

		assertThat(push.calls).isEqualTo(1);
		assertThat(pushCount()).isZero();
	}

	@Test
	void delayedLogoutPreservesNewLoginAndMismatchedDevice() {
		sessions.startSession("user-a", "phone", token("a"));
		sessions.startSession("user-a", "phone", token("b"));

		logout.logoutWithRefreshToken(token("a"), "other");
		logout.logoutWithRefreshToken(token("unknown"), "phone");
		logout.logoutWithRefreshToken(token("a"), "phone");

		assertThat(push.calls).isZero();
		assertThat(pushCount()).isEqualTo(1);
		assertThat(sessions.rotate(token("b"), token("c"))).isPresent();
	}

	@Test
	void pushFailureRollsBackCleanupWithoutRollingBackLogout() {
		sessions.startSession("user-a", "phone", token("a"));
		push.fail = true;

		logout.logoutWithRefreshToken(token("a"), "phone");

		assertThat(push.calls).isEqualTo(1);
		assertThat(pushCount()).isEqualTo(1);
		assertThat(sessions.rotate(token("a"), token("b"))).isEmpty();
	}

	private int pushCount() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM fcm WHERE user_id = 'user-a' AND device_id = 'phone'", Integer.class);
	}

	private static String token(String text) {
		byte[] bytes = new byte[32];
		byte[] input = text.getBytes(StandardCharsets.US_ASCII);
		System.arraycopy(input, 0, bytes, 0, input.length);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	static class TestPushTokens implements RevokeDevicePushTokenPort {
		private final JdbcTemplate jdbc;
		int calls;
		boolean fail;

		TestPushTokens(JdbcTemplate jdbc) { this.jdbc = jdbc; }

		@Override
		public void revokeDevicePushToken(String userId, String deviceId) {
			calls++;
			jdbc.update("DELETE FROM fcm WHERE user_id = ? AND device_id = ?", userId, deviceId);
			if (fail) throw new IllegalStateException("test push failure");
		}
	}

	@Configuration
	@EnableTransactionManagement
	@ComponentScan("com.pikume.back.security.adapter.out.persistence")
	@Import({UserSessionService.class, DevicePushTokenCleanupService.class})
	static class Config {
		@Bean
		DataSource dataSource() {
			return new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		}

		@Bean
		JdbcTemplate jdbcTemplate(DataSource source) {
			Flyway.configure().dataSource(source).load().migrate();
			return new JdbcTemplate(source);
		}

		@Bean
		PlatformTransactionManager transactionManager(DataSource source) {
			return new DataSourceTransactionManager(source);
		}

		@Bean
		AuthenticationTokenPort tokens() { return mock(AuthenticationTokenPort.class); }

		@Bean
		TestPushTokens push(JdbcTemplate jdbc) { return new TestPushTokens(jdbc); }
	}
}
