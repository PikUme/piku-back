package com.pikume.back.user.adapter.out.persistence;

import com.pikume.back.fixture.AgreementTestImages;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers
@Tag("mysql-migration")
@DisplayName("회원 동의 이력 마이그레이션")
class UserAgreementMigrationTest {

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>(AgreementTestImages.MYSQL)
			.withDatabaseName("pikume")
			.withUsername("pikume")
			.withPassword("pikume");

	private DataSource dataSource;
	private JdbcTemplate jdbcTemplate;

	@BeforeEach
	void migrateToVersion15() {
		dataSource = new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
		jdbcTemplate = new JdbcTemplate(dataSource);
		Flyway flyway = Flyway.configure()
				.dataSource(dataSource)
				.cleanDisabled(false)
				.target(MigrationVersion.fromVersion("15"))
				.load();
		flyway.clean();
		flyway.migrate();
	}

	@Test
	@DisplayName("기존 가입 시각으로 동의 이력을 백필하고 탈퇴·시각 누락 계정은 건너뛴다")
	void backfillsAgreementHistoryForEligibleUsersWithoutChangingTheirData() {
		Timestamp firstCreatedAt = Timestamp.valueOf("2022-08-09 10:11:12.123456");
		Timestamp secondCreatedAt = Timestamp.valueOf("2024-01-02 03:04:05.654321");
		Timestamp deletedAt = Timestamp.valueOf("2025-02-03 04:05:06.111222");
		insertUser("legacy-user-a", "legacy-a@example.com", "legacy-a", "stored-hash-a",
				firstCreatedAt, null);
		insertUser("legacy-user-b", "legacy-b@example.com", "legacy-b", "stored-hash-b",
				secondCreatedAt, null);
		insertUser("deleted-user", "deleted@example.com", "deleted", "stored-hash-deleted",
				Timestamp.valueOf("2021-01-01 00:00:00.000001"), deletedAt);
		insertUser("undated-user", "undated@example.com", "undated", "stored-hash-undated", null, null);

		migrateToLatest();

		assertThat(userCount()).isEqualTo(4);
		assertThat(jdbcTemplate.queryForObject("""
				SELECT COUNT(*) FROM users
				WHERE id = 'legacy-user-a'
				  AND email = 'legacy-a@example.com'
				  AND nickname = 'legacy-a'
				  AND password = 'stored-hash-a'
				  AND character_id = 42
				  AND created_at = '2022-08-09 10:11:12.123456'
				""", Integer.class)).isEqualTo(1);
		assertThat(userCreatedAt("legacy-user-b")).isEqualTo(secondCreatedAt);
		assertThat(userDeletedAt("deleted-user")).isEqualTo(deletedAt);

		assertThat(requiredColumns()).containsExactlyInAnyOrder(
				"user_id", "agreement_type", "agreement_version", "accepted_at");
		assertThat(primaryKeyColumns()).containsExactly("user_id", "agreement_type", "agreement_version");
		assertThat(userAgreementForeignKeyCount()).isEqualTo(1);

		assertAgreementPair("legacy-user-a", firstCreatedAt);
		assertAgreementPair("legacy-user-b", secondCreatedAt);
		assertThat(agreementCount("deleted-user")).isZero();
		assertThat(agreementCount("undated-user")).isZero();
		assertThat(totalAgreementCount()).isEqualTo(4);

		insertAgreement("legacy-user-a", "TERMS", "2026-01-01", Timestamp.valueOf("2026-01-01 00:00:01"));
		assertThat(agreementVersions("legacy-user-a", "TERMS"))
				.containsExactly("2025-07-24", "2026-01-01");
		assertThat(agreementCount("legacy-user-a")).isEqualTo(3);
		assertThat(acceptedAt("legacy-user-a", "TERMS", "2025-07-24")).isEqualTo(firstCreatedAt);

		var migrationHistory = jdbcTemplate.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
		var agreementHistory = jdbcTemplate.queryForList("""
				SELECT user_id, agreement_type, agreement_version, accepted_at
				FROM user_agreements ORDER BY user_id, agreement_type, agreement_version
				""");
		assertThat(Flyway.configure().dataSource(dataSource).load().migrate().migrationsExecuted).isZero();
		assertThat(jdbcTemplate.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank"))
				.isEqualTo(migrationHistory);
		assertThat(jdbcTemplate.queryForList("""
				SELECT user_id, agreement_type, agreement_version, accepted_at
				FROM user_agreements ORDER BY user_id, agreement_type, agreement_version
				""")).isEqualTo(agreementHistory);
	}

	private void assertAgreementPair(String userId, Timestamp createdAt) {
		assertThat(agreementCount(userId)).isEqualTo(2);
		assertThat(agreementVersions(userId, "TERMS")).containsExactly("2025-07-24");
		assertThat(agreementVersions(userId, "PRIVACY")).containsExactly("2025-07-24");
		assertThat(acceptedAt(userId, "TERMS", "2025-07-24")).isEqualTo(createdAt);
		assertThat(acceptedAt(userId, "PRIVACY", "2025-07-24")).isEqualTo(createdAt);
	}

	private void migrateToLatest() {
		Flyway.configure().dataSource(dataSource).load().migrate();
	}

	private void insertUser(String userId, String email, String nickname, String password,
			Timestamp createdAt, Timestamp deletedAt) {
		jdbcTemplate.update("""
				INSERT INTO users (id, email, nickname, password, character_id, created_at, deleted_at)
				VALUES (?, ?, ?, ?, 42, ?, ?)
				""", userId, email, nickname, password, createdAt, deletedAt);
	}

	private void insertAgreement(String userId, String type, String version, Timestamp acceptedAt) {
		jdbcTemplate.update("""
				INSERT INTO user_agreements (user_id, agreement_type, agreement_version, accepted_at)
				VALUES (?, ?, ?, ?)
				""", userId, type, version, acceptedAt);
	}

	private int agreementCount(String userId) {
		return jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM user_agreements WHERE user_id = ?", Integer.class, userId);
	}

	private int totalAgreementCount() {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_agreements", Integer.class);
	}

	private int userCount() {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM users", Integer.class);
	}

	private Timestamp userCreatedAt(String userId) {
		return jdbcTemplate.queryForObject("SELECT created_at FROM users WHERE id = ?", Timestamp.class, userId);
	}

	private Timestamp userDeletedAt(String userId) {
		return jdbcTemplate.queryForObject("SELECT deleted_at FROM users WHERE id = ?", Timestamp.class, userId);
	}

	private List<String> requiredColumns() {
		return jdbcTemplate.queryForList("""
				SELECT COLUMN_NAME
				FROM information_schema.COLUMNS
				WHERE TABLE_SCHEMA = DATABASE()
				  AND TABLE_NAME = 'user_agreements'
				  AND IS_NULLABLE = 'NO'
				""", String.class);
	}

	private List<String> primaryKeyColumns() {
		return jdbcTemplate.queryForList("""
				SELECT COLUMN_NAME
				FROM information_schema.KEY_COLUMN_USAGE
				WHERE TABLE_SCHEMA = DATABASE()
				  AND TABLE_NAME = 'user_agreements'
				  AND CONSTRAINT_NAME = 'PRIMARY'
				ORDER BY ORDINAL_POSITION
				""", String.class);
	}

	private int userAgreementForeignKeyCount() {
		return jdbcTemplate.queryForObject("""
				SELECT COUNT(*)
				FROM information_schema.KEY_COLUMN_USAGE
				WHERE TABLE_SCHEMA = DATABASE()
				  AND TABLE_NAME = 'user_agreements'
				  AND COLUMN_NAME = 'user_id'
				  AND REFERENCED_TABLE_NAME = 'users'
				  AND REFERENCED_COLUMN_NAME = 'id'
				""", Integer.class);
	}

	private List<String> agreementVersions(String userId, String type) {
		return jdbcTemplate.queryForList("""
				SELECT agreement_version
				FROM user_agreements
				WHERE user_id = ? AND agreement_type = ?
				ORDER BY agreement_version
				""", String.class, userId, type);
	}

	private Timestamp acceptedAt(String userId, String type, String version) {
		return jdbcTemplate.queryForObject("""
				SELECT accepted_at
				FROM user_agreements
				WHERE user_id = ? AND agreement_type = ? AND agreement_version = ?
				""", Timestamp.class, userId, type, version);
	}
}
