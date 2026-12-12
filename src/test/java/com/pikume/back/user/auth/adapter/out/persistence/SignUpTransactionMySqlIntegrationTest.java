package com.pikume.back.user.auth.adapter.out.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.pikume.back.user.adapter.out.persistence.UserJpaRepository;
import com.pikume.back.user.adapter.out.persistence.UserAgreementPersistenceAdapter;
import com.pikume.back.user.adapter.out.persistence.UserPersistenceAdapter;
import com.pikume.back.user.auth.application.port.out.SignUpTransactionPort;
import com.pikume.back.user.application.port.out.RecordUserAgreementsPort;
import com.pikume.back.user.domain.User;
import com.pikume.back.user.domain.UserAgreementAcceptance;
import com.pikume.back.user.domain.exception.EmailAlreadyExistsException;
import com.pikume.back.user.domain.vo.Email;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.time.Clock;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

@DataJpaTest(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@Testcontainers
@Import({UserPersistenceAdapter.class, UserAgreementPersistenceAdapter.class, SignUpTransactionAdapter.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SignUpTransactionMySqlIntegrationTest {

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
			.withDatabaseName("email_signup_test")
			.withUsername("test")
			.withPassword("test");

	@DynamicPropertySource
	static void configureDataSource(DynamicPropertyRegistry properties) {
		properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
		properties.add("spring.datasource.username", MYSQL::getUsername);
		properties.add("spring.datasource.password", MYSQL::getPassword);
		properties.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
		properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.MySQLDialect");
		properties.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.MySQLDialect");
	}

	@Autowired
	private SignUpTransactionPort transactions;
	@Autowired
	private UserJpaRepository users;
	@Autowired
	private RecordUserAgreementsPort agreements;
	@Autowired
	private UserPersistenceAdapter userPersistence;
	@Autowired
	private JdbcTemplate jdbcTemplate;

	@BeforeEach
	void clearUsers() {
		jdbcTemplate.update("DELETE FROM user_agreements");
		users.deleteAllInBatch();
	}

	@Test
	void registerReturnsOnlyAfterMysqlCommit() {
		User saved = register(user("commit@example.com", "commit-nickname"));

		assertThat(saved.getId()).isNotBlank();
		assertThat(users.findByEmail(new Email("commit@example.com"))).isPresent();
	}

	@Test
	void databaseFailureRollsBackTheSignupTransaction() {
		register(user("duplicate@example.com", "first-nickname"));

		assertThatThrownBy(() -> register(user("duplicate@example.com", "second-nickname")))
				.isInstanceOf(EmailAlreadyExistsException.class);
		assertThat(users.count()).isEqualTo(1);
	}

	@Test
	void registerWritesBothAgreementsWithTheSameUtcTimestamp() {
		UserAgreementAcceptance acceptance = acceptanceAt(LocalDateTime.of(2026, 12, 12, 2, 30, 15, 123_000_000));

		User saved = transactions.register(user("agreement@example.com", "agreement-nickname"), acceptance);

		List<String> types = jdbcTemplate.queryForList(
				"SELECT agreement_type FROM user_agreements WHERE user_id = ? ORDER BY agreement_type",
				String.class, saved.getId());
		List<LocalDateTime> timestamps = jdbcTemplate.queryForList(
				"SELECT accepted_at FROM user_agreements WHERE user_id = ?",
				LocalDateTime.class, saved.getId());
		List<String> versions = jdbcTemplate.queryForList(
				"SELECT agreement_version FROM user_agreements WHERE user_id = ?",
				String.class, saved.getId());

		assertThat(types).containsExactly("PRIVACY", "TERMS");
		assertThat(versions).containsOnly("2025-07-24");
		assertThat(timestamps).containsExactly(acceptance.acceptedAt(), acceptance.acceptedAt());
	}

	@Test
	void agreementInsertFailureOnSecondRowRollsBackUserAndFirstAgreement() {
		jdbcTemplate.execute("ALTER TABLE user_agreements ADD CONSTRAINT chk_fail_privacy_agreement "
				+ "CHECK (agreement_type <> 'PRIVACY')");

		try {
			assertThatThrownBy(() -> transactions.register(
					user("rollback-agreement@example.com", "rollback-agreement"),
					UserAgreementAcceptance.forSignup(true, true)))
					.satisfies(exception -> assertThat(rootCause(exception).getMessage())
							.contains("chk_fail_privacy_agreement"));

			assertThat(users.count()).isZero();
			assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_agreements", Integer.class)).isZero();
		} finally {
			jdbcTemplate.execute("ALTER TABLE user_agreements DROP CHECK chk_fail_privacy_agreement");
		}
	}

	@Test
	void repeatedAgreementVersionKeepsItsFirstAcceptedAt() {
		User saved = userPersistence.recordUserAccount(user("repeat-agreement@example.com", "repeat-agreement"));
		LocalDateTime pastAcceptedAt = LocalDateTime.of(2024, 6, 1, 9, 15);
		jdbcTemplate.update("""
				INSERT INTO user_agreements (user_id, agreement_type, agreement_version, accepted_at)
				VALUES (?, 'TERMS', '2024-06-01', ?), (?, 'PRIVACY', '2024-06-01', ?)
				""", saved.getId(), pastAcceptedAt, saved.getId(), pastAcceptedAt);

		UserAgreementAcceptance firstCurrentAcceptance = acceptanceAt(LocalDateTime.of(2026, 12, 12, 3, 0));
		UserAgreementAcceptance repeatedCurrentAcceptance =
				acceptanceAt(firstCurrentAcceptance.acceptedAt().plusDays(1));
		agreements.recordAgreements(firstCurrentAcceptance.forUser(saved.getId()));
		agreements.recordAgreements(repeatedCurrentAcceptance.forUser(saved.getId()));

		assertThat(jdbcTemplate.queryForList(
				"SELECT agreement_type FROM user_agreements WHERE user_id = ? ORDER BY agreement_type, agreement_version",
				String.class, saved.getId())).containsExactly("PRIVACY", "PRIVACY", "TERMS", "TERMS");
		assertThat(jdbcTemplate.queryForList(
				"SELECT agreement_version FROM user_agreements WHERE user_id = ? ORDER BY agreement_type, agreement_version",
				String.class, saved.getId()))
				.containsExactly("2024-06-01", "2025-07-24", "2024-06-01", "2025-07-24");
		assertThat(jdbcTemplate.queryForList(
				"SELECT accepted_at FROM user_agreements WHERE user_id = ? ORDER BY agreement_type, agreement_version",
				LocalDateTime.class, saved.getId()))
				.containsExactly(pastAcceptedAt, firstCurrentAcceptance.acceptedAt(),
						pastAcceptedAt, firstCurrentAcceptance.acceptedAt());
		assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_agreements", Integer.class)).isEqualTo(4);
	}

	@Test
	void concurrentDuplicateAgreementWritesKeepOneInitialTimestampPerType() throws Exception {
		UserAgreementAcceptance firstAcceptance = acceptanceAt(LocalDateTime.of(2026, 12, 12, 3, 30));
		User saved = transactions.register(user("concurrent-agreement@example.com", "concurrent-agreement"),
				firstAcceptance);
		CountDownLatch start = new CountDownLatch(1);
		ExecutorService executor = Executors.newFixedThreadPool(2);

		try {
			var first = executor.submit(() -> {
				recordAfter(start, saved.getId(), acceptanceAt(firstAcceptance.acceptedAt().plusDays(1)));
				return null;
			});
			var second = executor.submit(() -> {
				recordAfter(start, saved.getId(), acceptanceAt(firstAcceptance.acceptedAt().plusDays(2)));
				return null;
			});
			start.countDown();
			first.get(5, TimeUnit.SECONDS);
			second.get(5, TimeUnit.SECONDS);
		} finally {
			executor.shutdownNow();
		}

		assertThat(jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM user_agreements WHERE user_id = ?", Integer.class, saved.getId())).isEqualTo(2);
		assertThat(jdbcTemplate.queryForList(
				"SELECT accepted_at FROM user_agreements WHERE user_id = ?",
				LocalDateTime.class, saved.getId())).containsOnly(firstAcceptance.acceptedAt());
	}

	private void recordAfter(CountDownLatch start, String userId, UserAgreementAcceptance acceptance) throws Exception {
		if (!start.await(5, TimeUnit.SECONDS)) {
			throw new IllegalStateException("Agreement write did not start");
		}
		agreements.recordAgreements(acceptance.forUser(userId));
	}

	private static Throwable rootCause(Throwable throwable) {
		Throwable current = throwable;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current;
	}

	private User register(User user) {
		return transactions.register(user, UserAgreementAcceptance.forSignup(true, true));
	}

	private static UserAgreementAcceptance acceptanceAt(LocalDateTime acceptedAt) {
		Clock clock = Clock.fixed(acceptedAt.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
		return UserAgreementAcceptance.forSignup(true, true, clock);
	}

	private static User user(String email, String nickname) {
		return new User(email, "password-hash", nickname, 1L);
	}
}
