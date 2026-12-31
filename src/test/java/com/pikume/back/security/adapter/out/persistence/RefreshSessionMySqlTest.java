package com.pikume.back.security.adapter.out.persistence;

import com.pikume.back.fixture.AgreementTestImages;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@Tag("mysql-migration")
class RefreshSessionMySqlTest {
	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer(AgreementTestImages.MYSQL)
			.withDatabaseName("refresh_test").withUsername("test").withPassword("test");

	@Test
	void migratesLegacyDataWithoutCreatingSessionTables() {
		var source = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		var jdbc = new JdbcTemplate(source);
		Flyway.configure().dataSource(source).target("15.1").load().migrate();
		jdbc.update("INSERT INTO users (id, email, nickname, password, character_id) VALUES (?, ?, ?, ?, ?)",
				"legacy-user", "legacy@example.com", "legacy-user", "hash", 1);
		jdbc.update("INSERT INTO user_agreements (user_id, agreement_type, agreement_version, accepted_at) VALUES (?, ?, ?, CURRENT_TIMESTAMP)",
				"legacy-user", "TERMS", "2025-07-24");
		jdbc.update("INSERT INTO refresh_tokens (refresh_key, refresh_token, user_id) VALUES (?, ?, ?)",
				"legacy", "legacy-value", "legacy-user");
		jdbc.update("INSERT INTO fcm (user_id, device_id, token) VALUES (?, ?, ?)", "legacy-user", "Phone", "push");

		Flyway.configure().dataSource(source).load().migrate();

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE id = 'legacy-user'", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_agreements WHERE user_id = 'legacy-user'", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fcm WHERE user_id = 'legacy-user' AND registration_id IS NOT NULL", Integer.class)).isEqualTo(1);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN ('refresh_tokens','refresh_sessions','refresh_session_tokens')", Integer.class)).isZero();
		assertThat(jdbc.queryForObject("SELECT COLLATION_NAME FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 'fcm' AND column_name = 'device_id'", String.class))
				.isEqualTo("utf8mb4_bin");
	}
}
