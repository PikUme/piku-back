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
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Map;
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
	}

	@Test
	@DisplayName("운영 점검 SQL은 이관과 재기동을 검증하고 구버전 쓰기 및 이력 변경을 탐지한다")
	void verifiesDeploymentAndDetectsLegacyWritesAndChangedHistory() throws SQLException, java.io.IOException {
		Timestamp createdAt = Timestamp.valueOf("2022-08-09 10:11:12.123456");
		insertUser("legacy-user", "legacy@example.com", "legacy", "hash", createdAt, null);
		insertUser("deleted-user", "deleted@example.com", "deleted", "hash", createdAt, createdAt);
		insertUser("undated-user", "undated@example.com", "undated", "hash", null, null);

		try (var connection = dataSource.getConnection()) {
			var session = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
			runScript(connection, "capture-users.sql");
			migrateToLatest();
			assertThat(violations(session, "verify-backfill.sql")).isEmpty();
			runScript(connection, "capture-history.sql");
			assertThat(violations(session, "verify-history.sql")).isEmpty();
			assertCounts(session, "history-counts.sql", 2, 2, 2, 2);

			var history = jdbcTemplate.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank");
			assertThat(Flyway.configure().dataSource(dataSource).load().migrate().migrationsExecuted).isZero();
			assertThat(jdbcTemplate.queryForList("SELECT * FROM flyway_schema_history ORDER BY installed_rank"))
					.isEqualTo(history);
			assertThat(violations(session, "verify-history.sql")).isEmpty();

			// New consent is collected after the first deployment and before rollback.
			insertUser("new-user", "new-user@example.com", "new-user", "hash", createdAt, null);
			Timestamp acceptedAt = Timestamp.valueOf("2026-01-01 00:00:00.123456");
			insertAgreement("new-user", "TERMS", "2025-07-24", acceptedAt);
			insertAgreement("new-user", "PRIVACY", "2025-07-24", acceptedAt);
			assertThat(violations(session, "verify-history.sql")).isEmpty();
			assertCounts(session, "history-counts.sql", 2, 2, 2, 4);
			runScript(connection, "capture-restart-history.sql");
			assertCounts(session, "restart-counts.sql", 4, 4, 4, 4);
			assertThat(Flyway.configure().dataSource(dataSource).load().migrate().migrationsExecuted).isZero();
			assertThat(violations(session, "verify-restart-history.sql")).isEmpty();
			jdbcTemplate.update("UPDATE user_agreements SET accepted_at = ? WHERE user_id = ?",
					Timestamp.valueOf("2026-01-02 00:00:00"), "new-user");
			assertThat(violations(session, "verify-restart-history.sql")).containsExactly(
					Map.of("user_id", "new-user", "violation", "changed_or_missing_restart_history"),
					Map.of("user_id", "new-user", "violation", "changed_or_missing_restart_history"));
			assertCounts(session, "restart-counts.sql", 4, 4, 2, 4);
			jdbcTemplate.update("UPDATE user_agreements SET accepted_at = ? WHERE user_id = ?", acceptedAt, "new-user");
			// MySQL's default collation is case-insensitive. The audit must compare exact keys.
			jdbcTemplate.update("UPDATE user_agreements SET agreement_type = 'terms' WHERE user_id = ? AND agreement_type = 'TERMS'", "legacy-user");
			assertThat(violations(session, "verify-history.sql")).contains(
					Map.of("user_id", "legacy-user", "violation", "changed_or_missing_history"),
					Map.of("user_id", "legacy-user", "violation", "missing_or_inconsistent_required_pair"));
			assertThat(violations(session, "verify-restart-history.sql")).contains(
					Map.of("user_id", "legacy-user", "violation", "changed_or_missing_restart_history"));
			jdbcTemplate.update("UPDATE user_agreements SET agreement_type = 'TERMS' WHERE user_id = ? AND BINARY agreement_type = BINARY 'terms'", "legacy-user");
			assertThat(violations(session, "verify-restart-history.sql")).isEmpty();

			// A separate signup occurs after the restart checkpoint.
			insertUser("post-restart-user", "post-restart@example.com", "post-restart", "hash", createdAt, null);
			Timestamp postRestartAcceptedAt = Timestamp.valueOf("2026-01-03 00:00:00.654321");
			insertAgreement("post-restart-user", "TERMS", "2025-07-24", postRestartAcceptedAt);
			insertAgreement("post-restart-user", "PRIVACY", "2025-07-24", postRestartAcceptedAt);
			assertAgreementPair("post-restart-user", postRestartAcceptedAt);
			assertThat(violations(session, "verify-history.sql")).isEmpty();
			assertThat(violations(session, "verify-restart-history.sql")).isEmpty();
			assertCounts(session, "restart-counts.sql", 4, 4, 4, 6);

			runScript(connection, "capture-rollback-history.sql");
			assertCounts(session, "rollback-counts.sql", 6, 6, 6, 6);
			assertThat(violations(session, "verify-rollback-history.sql")).isEmpty();
			jdbcTemplate.update("UPDATE user_agreements SET accepted_at = ? WHERE user_id = ?",
					Timestamp.valueOf("2026-01-04 00:00:00"), "post-restart-user");
			assertThat(violations(session, "verify-history.sql")).isEmpty();
			assertThat(violations(session, "verify-restart-history.sql")).isEmpty();
			assertCounts(session, "restart-counts.sql", 4, 4, 4, 6);
			assertThat(violations(session, "verify-rollback-history.sql")).containsExactly(
					Map.of("user_id", "post-restart-user", "violation", "changed_or_missing_rollback_history"),
					Map.of("user_id", "post-restart-user", "violation", "changed_or_missing_rollback_history"));
			assertCounts(session, "rollback-counts.sql", 6, 6, 4, 6);
			jdbcTemplate.update("UPDATE user_agreements SET accepted_at = ? WHERE user_id = ?", postRestartAcceptedAt, "post-restart-user");
			assertThat(violations(session, "verify-rollback-history.sql")).isEmpty();
			assertCounts(session, "rollback-counts.sql", 6, 6, 6, 6);

			// Simulate an old server creating a user without recording consent.
			insertUser("old-server-user", "old@example.com", "old", "hash", createdAt, null);
			assertThat(violations(session, "verify-history.sql")).containsExactly(
					Map.of("user_id", "old-server-user", "violation", "missing_or_inconsistent_required_pair"));
			assertThat(agreementCount("old-server-user")).isZero();
			insertUser("undated-new-user", "new@example.com", "new", "hash", null, null);
			assertThat(violations(session, "verify-history.sql")).contains(
					Map.of("user_id", "undated-new-user", "violation", "missing_or_inconsistent_required_pair"));

			// A changed first acceptance must be detected even if the pair is changed together.
			jdbcTemplate.update("UPDATE user_agreements SET accepted_at = ? WHERE user_id = ?",
					Timestamp.valueOf("2023-01-01 00:00:00"), "legacy-user");
			assertThat(violations(session, "verify-history.sql")).contains(
					Map.of("user_id", "legacy-user", "violation", "changed_or_missing_history"));
			assertThat(violations(session, "verify-backfill.sql")).contains(
					Map.of("user_id", "legacy-user", "violation", "missing_or_changed_backfill"));
		}
	}

	private void assertCounts(JdbcTemplate session, String filename, long captured, long keys,
			long timestamps, long current) throws java.io.IOException {
		var counts = session.queryForMap(java.nio.file.Files.readString(java.nio.file.Path.of("scripts/agreements", filename)));
		assertThat(((Number) counts.get("captured_rows")).longValue()).isEqualTo(captured);
		assertThat(((Number) counts.get("preserved_keys")).longValue()).isEqualTo(keys);
		assertThat(((Number) counts.get("preserved_timestamps")).longValue()).isEqualTo(timestamps);
		assertThat(((Number) counts.get("current_rows")).longValue()).isEqualTo(current);
	}

	private void runScript(java.sql.Connection connection, String filename) {
		ScriptUtils.executeSqlScript(connection, new FileSystemResource("scripts/agreements/" + filename));
	}

	private List<Map<String, Object>> violations(JdbcTemplate session, String filename) throws java.io.IOException {
		return session.queryForList(java.nio.file.Files.readString(java.nio.file.Path.of("scripts/agreements", filename)));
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
