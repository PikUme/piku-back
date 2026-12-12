package com.pikume.back.user.adapter.out.persistence;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
@Tag("mysql-migration")
@DisplayName("V16 Google 인증 기반 마이그레이션")
class GoogleAuthFoundationMigrationIntegrationTest {

	private static final String FIRST_USER_ID = "google-migration-user-1";
	private static final String SECOND_USER_ID = "google-migration-user-2";

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
			.withDatabaseName("google_auth_migration_test")
			.withUsername("test")
			.withPassword("test");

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
	@DisplayName("기존 회원은 가입 완료로 유지하고 동의 기록과 refresh row를 보존한다")
	void preservesExistingUsersAndRefreshRowsWithoutAddingSessionColumns() {
		Timestamp firstCreatedAt = Timestamp.valueOf("2022-08-09 10:11:12.123456");
		Timestamp secondCreatedAt = Timestamp.valueOf("2024-01-02 03:04:05.654321");
		insertUser(FIRST_USER_ID, "google-migration-1@example.com", "migration-user-1", null, firstCreatedAt);
		insertUser(SECOND_USER_ID, "google-migration-2@example.com", "migration-user-2", "existing-password-hash",
				secondCreatedAt);
		insertRefreshToken("refresh-key-device-1", "existing-refresh-token-1", FIRST_USER_ID);
		insertRefreshToken("refresh-key-device-2", "existing-refresh-token-2", SECOND_USER_ID);

		UserSnapshot firstUserBefore = userSnapshot(FIRST_USER_ID);
		UserSnapshot secondUserBefore = userSnapshot(SECOND_USER_ID);
		LegacyRefreshRow firstRefreshBefore = legacyRefreshRow("refresh-key-device-1");
		LegacyRefreshRow secondRefreshBefore = legacyRefreshRow("refresh-key-device-2");
		migrateToVersion15_1();
		List<UserAgreementSnapshot> agreementsBefore = agreementSnapshots();

		migrateToVersion16();

		assertThat(userSnapshot(FIRST_USER_ID)).isEqualTo(firstUserBefore);
		assertThat(userSnapshot(SECOND_USER_ID)).isEqualTo(secondUserBefore);
		assertThat(firstUserBefore.password()).isNull();
		assertThat(nullableValue("users", "password")).isEqualTo("YES");
		assertThat(legacyRefreshRow("refresh-key-device-1")).isEqualTo(firstRefreshBefore);
		assertThat(legacyRefreshRow("refresh-key-device-2")).isEqualTo(secondRefreshBefore);
		assertThat(agreementSnapshots()).isEqualTo(agreementsBefore);
		assertThat(agreementsBefore).hasSize(4);
		assertThat(agreementSnapshots()).extracting(UserAgreementSnapshot::acceptedAt)
				.containsExactlyInAnyOrder(firstCreatedAt, firstCreatedAt, secondCreatedAt, secondCreatedAt);
		assertThat(columnExists("refresh_tokens", "session_context_id")).isFalse();
		assertThat(jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM users WHERE onboarding_required = FALSE", Integer.class)).isEqualTo(2);
		assertThat(nullableValue("users", "onboarding_required")).isEqualTo("NO");
		assertThat(columnExists("users", "terms_accepted_at")).isFalse();
		assertThat(columnExists("users", "privacy_accepted_at")).isFalse();
		assertThat(tableExists("google_signup_tokens")).isFalse();
		assertThat(tableExists("google_auth_attempts")).isFalse();
	}

	@Test
	@DisplayName("Google sub 고유 제약은 대소문자를 구분하고 회원당 연결 하나만 허용한다")
	void enforcesGoogleIdentityUniquenessWithCaseSensitiveSub() {
		insertUser(FIRST_USER_ID, "google-migration-1@example.com", "migration-user-1", null);
		insertUser(SECOND_USER_ID, "google-migration-2@example.com", "migration-user-2", "hash");
		migrateToVersion16();

		insertGoogleLink(FIRST_USER_ID, "Google-Sub-A", "first-google@example.com", "link-version-1");
		assertThatThrownBy(() -> insertGoogleLink(FIRST_USER_ID, "Another-Sub",
				"same-member@example.com", "link-version-2"))
				.isInstanceOf(DuplicateKeyException.class);
		assertThat(googleLinkSnapshot(FIRST_USER_ID).googleSub()).isEqualTo("Google-Sub-A");
		assertThatThrownBy(() -> insertGoogleLink(SECOND_USER_ID, "Google-Sub-A",
				"duplicate@example.com", "link-version-3"))
				.isInstanceOf(DuplicateKeyException.class);

		insertGoogleLink(SECOND_USER_ID, "google-sub-a", "second-google@example.com", "link-version-4");
		assertThat(googleLinkCount()).isEqualTo(2);
		assertThat(googleLinkSnapshot(SECOND_USER_ID).googleSub()).isEqualTo("google-sub-a");
		assertThat(columnCollation("user_google_links", "google_sub")).isEqualTo("utf8mb4_0900_as_cs");
	}

	@Test
	@DisplayName("V16은 필요한 컬럼 설명을 SQL 주석으로만 제공하고 임시 자격 테이블을 만들지 않는다")
	void doesNotStoreCommentsForColumnsAddedByV16() {
		migrateToVersion16();

		assertThat(hasColumnComment("users", "onboarding_required")).isFalse();
		for (String table : List.of("user_google_links")) {
			assertThat(columnNames(table)).allSatisfy(column ->
					assertThat(hasColumnComment(table, column)).as(table + "." + column + " comment").isFalse());
		}

		assertThat(tableExists("google_auth_attempts")).isFalse();
		assertThat(tableExists("google_signup_tokens")).isFalse();
		assertThat(columnExists("users", "terms_accepted_at")).isFalse();
		assertThat(columnExists("users", "privacy_accepted_at")).isFalse();
		assertThat(columnExists("user_google_links", "created_at")).isTrue();
		assertThat(columnExists("user_google_links", "updated_at")).isTrue();
	}

	private void migrateToVersion16() {
		Flyway.configure().dataSource(dataSource).load().migrate();
	}

	private void migrateToVersion15_1() {
		Flyway.configure().dataSource(dataSource).target(MigrationVersion.fromVersion("15.1")).load().migrate();
	}

	private void insertUser(String userId, String email, String nickname, String password) {
		jdbcTemplate.update(
				"INSERT INTO users (id, email, nickname, password, character_id) VALUES (?, ?, ?, ?, 1)",
				userId, email, nickname, password);
	}

	private void insertUser(String userId, String email, String nickname, String password, Timestamp createdAt) {
		jdbcTemplate.update(
				"INSERT INTO users (id, email, nickname, password, character_id, created_at) VALUES (?, ?, ?, ?, 1, ?)",
				userId, email, nickname, password, createdAt);
	}

	private void insertRefreshToken(String refreshKey, String refreshToken, String userId) {
		jdbcTemplate.update(
				"INSERT INTO refresh_tokens (refresh_key, refresh_token, user_id) VALUES (?, ?, ?)",
				refreshKey, refreshToken, userId);
	}

	private void insertGoogleLink(String userId, String googleSub, String googleEmail, String googleLinkVersion) {
		jdbcTemplate.update("""
				INSERT INTO user_google_links (user_id, google_sub, google_email, google_link_version)
				VALUES (?, ?, ?, ?)
				""", userId, googleSub, googleEmail, googleLinkVersion);
	}

	private UserSnapshot userSnapshot(String userId) {
		return jdbcTemplate.queryForObject("""
				SELECT id, email, nickname, password, character_id, created_at, updated_at, deleted_at
				FROM users
				WHERE id = ?
				""", (resultSet, rowNumber) -> new UserSnapshot(
				resultSet.getString("id"),
				resultSet.getString("email"),
				resultSet.getString("nickname"),
				resultSet.getString("password"),
				resultSet.getLong("character_id"),
				resultSet.getTimestamp("created_at"),
				resultSet.getTimestamp("updated_at"),
				resultSet.getTimestamp("deleted_at")), userId);
	}

	private List<UserAgreementSnapshot> agreementSnapshots() {
		return jdbcTemplate.query("""
				SELECT user_id, agreement_type, agreement_version, accepted_at
				FROM user_agreements
				ORDER BY user_id, agreement_type, agreement_version
				""", (resultSet, rowNumber) -> new UserAgreementSnapshot(
				resultSet.getString("user_id"),
				resultSet.getString("agreement_type"),
				resultSet.getString("agreement_version"),
				resultSet.getTimestamp("accepted_at")));
	}

	private LegacyRefreshRow legacyRefreshRow(String refreshKey) {
		return jdbcTemplate.queryForObject("""
				SELECT refresh_key, refresh_token, user_id
				FROM refresh_tokens
				WHERE refresh_key = ?
				""", (resultSet, rowNumber) -> new LegacyRefreshRow(
				resultSet.getString("refresh_key"),
				resultSet.getString("refresh_token"),
				resultSet.getString("user_id")), refreshKey);
	}

	private GoogleLinkSnapshot googleLinkSnapshot(String userId) {
		return jdbcTemplate.queryForObject("""
				SELECT user_id, google_sub, google_email, google_link_version
				FROM user_google_links
				WHERE user_id = ?
				""", (resultSet, rowNumber) -> new GoogleLinkSnapshot(
				resultSet.getString("user_id"),
				resultSet.getString("google_sub"),
				resultSet.getString("google_email"),
				resultSet.getString("google_link_version")), userId);
	}

	private List<String> columnNames(String tableName) {
		return jdbcTemplate.query("""
				SELECT COLUMN_NAME
				FROM information_schema.COLUMNS
				WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?
				ORDER BY ORDINAL_POSITION
				""", (resultSet, rowNumber) -> resultSet.getString("COLUMN_NAME"), tableName);
	}

	private boolean hasColumnComment(String tableName, String columnName) {
		return jdbcTemplate.queryForObject("""
				SELECT COLUMN_COMMENT <> ''
				FROM information_schema.COLUMNS
				WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?
				""", Boolean.class, tableName, columnName);
	}

	private boolean columnExists(String tableName, String columnName) {
		return jdbcTemplate.queryForObject("""
				SELECT COUNT(*) > 0
				FROM information_schema.COLUMNS
				WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ? AND COLUMN_NAME = ?
				""", Boolean.class, tableName, columnName);
	}

	private boolean tableExists(String tableName) {
		return jdbcTemplate.queryForObject("""
				SELECT COUNT(*) > 0
				FROM information_schema.TABLES
				WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = ?
				""", Boolean.class, tableName);
	}

	private int googleLinkCount() {
		return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_google_links", Integer.class);
	}

	private String nullableValue(String tableName, String columnName) {
		return jdbcTemplate.queryForObject("""
				SELECT IS_NULLABLE
				FROM information_schema.COLUMNS
				WHERE TABLE_SCHEMA = DATABASE()
				  AND TABLE_NAME = ?
				  AND COLUMN_NAME = ?
				""", String.class, tableName, columnName);
	}

	private String columnCollation(String tableName, String columnName) {
		return jdbcTemplate.queryForObject("""
				SELECT COLLATION_NAME
				FROM information_schema.COLUMNS
				WHERE TABLE_SCHEMA = DATABASE()
				  AND TABLE_NAME = ?
				  AND COLUMN_NAME = ?
				""", String.class, tableName, columnName);
	}

	private record UserSnapshot(String id, String email, String nickname, String password, long characterId,
			Timestamp createdAt, Timestamp updatedAt, Timestamp deletedAt) { }
	private record LegacyRefreshRow(String refreshKey, String refreshToken, String userId) { }
	private record GoogleLinkSnapshot(String userId, String googleSub, String googleEmail, String googleLinkVersion) { }
	private record UserAgreementSnapshot(String userId, String agreementType, String agreementVersion,
			Timestamp acceptedAt) { }
}
