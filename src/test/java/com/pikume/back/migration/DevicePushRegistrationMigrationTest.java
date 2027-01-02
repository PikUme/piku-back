package com.pikume.back.migration;

import com.pikume.back.fixture.AgreementTestImages;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@Tag("mysql-migration")
class DevicePushRegistrationMigrationTest {
	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer(AgreementTestImages.MYSQL)
			.withDatabaseName("push_migration").withUsername("test").withPassword("test");

	@Test
	void preservesExistingUsersAndRegistrationsWhenDeviceIdsBecomeCaseSensitive() {
		var dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		var jdbc = new JdbcTemplate(dataSource);
		Flyway.configure().dataSource(dataSource).target(MigrationVersion.fromVersion("15.2")).load().migrate();
		jdbc.update("INSERT INTO characters (image_url, type) VALUES ('test.webp', 'FIXED')");
		Long characterId = jdbc.queryForObject("SELECT id FROM characters WHERE image_url = 'test.webp'", Long.class);
		jdbc.update("INSERT INTO users (id, email, nickname, character_id) VALUES (?, ?, ?, ?)",
				"user-1", "user-1@example.test", "user-1", characterId);
		jdbc.update("INSERT INTO fcm (user_id, device_id, token) VALUES (?, ?, ?), (?, ?, ?), (?, ?, ?)",
				"user-1", "Phone", "same", "user-1", "phone", "other", "user-1", "Phone", "same");
		var users = jdbc.queryForList("SELECT * FROM users ORDER BY id");
		var registrations = jdbc.queryForList("SELECT * FROM fcm ORDER BY id");

		Flyway.configure().dataSource(dataSource).load().migrate();

		assertThat(jdbc.queryForList("SELECT * FROM users ORDER BY id")).isEqualTo(users);
		assertThat(jdbc.queryForList("SELECT * FROM fcm ORDER BY id")).isEqualTo(registrations);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fcm WHERE user_id = 'user-1' AND device_id = 'Phone'",
				Integer.class)).isEqualTo(2);
		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fcm WHERE user_id = 'user-1' AND device_id = 'phone'",
				Integer.class)).isEqualTo(1);
	}
}
