package com.pikume.back.migration;

import com.pikume.back.fixture.AgreementTestImages;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.HashSet;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@Tag("mysql-migration")
class RefreshSessionMigrationTest {
	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(AgreementTestImages.MYSQL)
			.withDatabaseName("pikume")
			.withUsername("pikume")
			.withPassword("pikume");

	@Test
	void removesOnlyLegacyRefreshTokensAndPreservesExistingUsers() {
		var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		var jdbc = new JdbcTemplate(dataSource);
		Flyway.configure().dataSource(dataSource).target("15.1").load().migrate();
		jdbc.update("""
				INSERT INTO users (id, email, nickname, password, character_id, created_at)
				VALUES ('legacy-user', 'legacy@example.com', 'legacy', 'hash', 42, '2025-07-24 00:00:00')
				""");
		jdbc.update("INSERT INTO refresh_tokens (refresh_key, refresh_token, user_id) VALUES (?, ?, ?)",
				"legacy-key", "legacy-token", "legacy-user");
		var users = jdbc.queryForList("SELECT * FROM users ORDER BY id");
		var tables = new HashSet<>(jdbc.queryForList("""
				SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE()
				""", String.class));
		tables.remove("refresh_tokens");

		assertThat(Flyway.configure().dataSource(dataSource).target("15.2").load().migrate().migrationsExecuted).isEqualTo(1);
		assertThat(jdbc.queryForList("""
				SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA = DATABASE()
				""", String.class)).containsExactlyInAnyOrderElementsOf(tables);
		assertThat(jdbc.queryForList("SELECT * FROM users ORDER BY id")).isEqualTo(users);
		assertThat(Flyway.configure().dataSource(dataSource).target("15.2").load().migrate().migrationsExecuted).isZero();
	}
}
