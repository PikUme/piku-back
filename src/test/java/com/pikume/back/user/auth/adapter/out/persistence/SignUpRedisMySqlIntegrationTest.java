package com.pikume.back.user.auth.adapter.out.persistence;

import com.pikume.back.fixture.AgreementTestImages;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.pikume.back.user.adapter.out.persistence.UserAccountPersistenceAdapter;
import com.pikume.back.user.adapter.out.persistence.UserJpaRepository;
import com.pikume.back.user.adapter.out.persistence.UserAgreementPersistenceAdapter;
import com.pikume.back.user.adapter.out.persistence.UserPersistenceAdapter;
import com.pikume.back.user.adapter.out.persistence.MySqlNicknameIdentityAdapter;
import com.pikume.back.user.adapter.out.cache.RedisNicknameReservationAdapter;
import com.pikume.back.user.application.port.out.CheckUserUniquenessPort;
import com.pikume.back.user.application.port.out.LoadUserForPasswordResetPort;
import com.pikume.back.user.application.port.out.RecordUserAccountPort;
import com.pikume.back.user.application.port.out.RecordUserAgreementsPort;
import com.pikume.back.user.application.port.out.NicknameReservationStorePort;
import com.pikume.back.user.application.service.UserProfileCommandService;
import com.pikume.back.user.application.port.out.ResolveFixedCharacterAvatarPort;
import com.pikume.back.user.domain.vo.Nickname;
import com.pikume.back.user.auth.adapter.out.cache.RedisEmailVerificationAdapter;
import com.pikume.back.user.auth.application.exception.AuthErrorCode;
import com.pikume.back.user.auth.application.exception.AuthException;
import com.pikume.back.user.auth.application.port.out.CheckSignUpCharacterSelectionPort;
import com.pikume.back.user.auth.application.port.out.EmailVerificationOperationsAlertPort;
import com.pikume.back.user.auth.application.port.out.EmailVerificationStorePort;
import com.pikume.back.user.auth.application.port.out.IssueVerificationEmailPort;
import com.pikume.back.user.auth.application.port.out.LoadCompletedEmailVerificationPort;
import com.pikume.back.user.auth.application.port.out.LoadVerificationPort;
import com.pikume.back.user.auth.application.port.out.ManageVerificationPort;
import com.pikume.back.user.auth.application.port.out.PasswordProtectionPort;
import com.pikume.back.user.auth.application.port.out.RecordCompletedEmailVerificationPort;
import com.pikume.back.user.auth.application.port.out.SignUpTransactionPort;
import com.pikume.back.user.auth.adapter.out.persistence.SignUpTransactionAdapter;
import com.pikume.back.user.auth.application.service.AuthService;
import com.pikume.back.user.auth.application.service.EmailVerificationService;
import com.pikume.back.user.auth.domain.service.EmailVerificationPolicy;
import com.pikume.back.user.auth.application.dto.SignUpCommand;
import com.pikume.back.user.auth.application.dto.SignupEmailProof;
import com.pikume.back.user.application.dto.NicknameReservationResult;
import com.pikume.back.user.domain.User;
import com.pikume.back.user.domain.UserAgreementAcceptance;
import com.pikume.back.user.domain.exception.NicknameAlreadyExistsException;
import com.pikume.back.user.domain.service.PasswordPolicy;
import com.pikume.back.user.domain.vo.Email;
import java.util.Optional;
import java.util.UUID;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@DataJpaTest(properties = {"spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"})
@Testcontainers
@Import({UserPersistenceAdapter.class, UserAccountPersistenceAdapter.class, UserAgreementPersistenceAdapter.class,
		SignUpTransactionAdapter.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SignUpRedisMySqlIntegrationTest {

	private static final String SIGNUP_TOKEN = "integration-signup-token";

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer(AgreementTestImages.MYSQL)
			.withDatabaseName("email_signup_flow_test")
			.withUsername("test")
			.withPassword("test");
	@Container
	private static final GenericContainer<?> REDIS = new GenericContainer<>(AgreementTestImages.REDIS).withExposedPorts(6379);

	private static LettuceConnectionFactory redisConnection;
	private static StringRedisTemplate redis;

	@DynamicPropertySource
	static void configureDataSource(DynamicPropertyRegistry properties) {
		properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
		properties.add("spring.datasource.username", MYSQL::getUsername);
		properties.add("spring.datasource.password", MYSQL::getPassword);
		properties.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
		properties.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.MySQLDialect");
		properties.add("spring.jpa.properties.hibernate.dialect", () -> "org.hibernate.dialect.MySQLDialect");
	}

	@BeforeAll
	static void connectRedis() {
		redisConnection = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
		redisConnection.afterPropertiesSet();
		redis = new StringRedisTemplate(redisConnection);
		redis.afterPropertiesSet();
	}

	@AfterAll
	static void closeRedis() {
		if (redisConnection != null) {
			redisConnection.destroy();
		}
	}

	@Autowired
	private UserJpaRepository users;
	@Autowired
	private UserAccountPersistenceAdapter accounts;
	@Autowired
	private UserPersistenceAdapter userPersistence;
	@Autowired
	private SignUpTransactionPort transactions;
	@Autowired
	private JdbcTemplate jdbcTemplate;
	@Autowired
	private PlatformTransactionManager transactionManager;

	@BeforeEach
	void clearDatabase() {
		jdbcTemplate.update("DELETE FROM user_agreements");
		users.deleteAllInBatch();
	}

	@AfterEach
	void clearRedis() {
		redis.getConnectionFactory().getConnection().serverCommands().flushDb();
	}

	@Test
	void actualRedisProofIsConsumedOnlyAfterMysqlSignupCommit() {
		String email = "signup-flow@example.com";
		RedisEmailVerificationAdapter store = new RedisEmailVerificationAdapter(redis);
		verifyCode(store, email, "123456");
		reserveSignup(email, "signup-flow-nickname");
		AuthService signup = authService(store, mock(EmailVerificationOperationsAlertPort.class));

		signup.signUp(command(email, "signup-flow-nickname"));

		assertThat(users.findByEmail(new Email(email))).isPresent();
		assertThat(store.loadProof(EmailVerificationService.hash(email), EmailVerificationService.hash(SIGNUP_TOKEN)))
				.isEmpty();
	}

	@Test
	void signupWithAnotherNicknamePreservesReservationAndProof() {
		String email = "replace-hold@example.com";
		RedisEmailVerificationAdapter proofStore = new RedisEmailVerificationAdapter(redis);
		verifyCode(proofStore, email, "123456");
		NicknameReservationStorePort reservations = new RedisNicknameReservationAdapter(redis);
		String owner = "signup:" + EmailVerificationService.hash(email);
		NicknameReservationResult existing = reserveSignup(email, "reserved-a");

		assertThatThrownBy(() -> authService(proofStore, mock(EmailVerificationOperationsAlertPort.class),
				transactions, reservations).signUp(command(email, "signup-b")))
				.isInstanceOf(com.pikume.back.user.application.exception.NicknameReservationRequiredException.class);
		assertThat(users.findByEmail(new Email(email))).isEmpty();
		assertThat(reservations.load(owner)).contains(existing);
		assertThat(proofStore.loadProof(EmailVerificationService.hash(email),
				EmailVerificationService.hash(SIGNUP_TOKEN))).isPresent();
	}

	@Test
	void failedSignupAfterMysqlInsertRollsBackAndPreservesActualRedisHoldAndProof() {
		String email = "rollback-hold@example.com";
		RedisEmailVerificationAdapter proofStore = new RedisEmailVerificationAdapter(redis);
		verifyCode(proofStore, email, "123456");
		NicknameReservationStorePort reservations = new RedisNicknameReservationAdapter(redis);
		String owner = "signup:" + EmailVerificationService.hash(email);
		NicknameReservationResult existing = reserveSignup(email, "rollback-name");
		SignUpTransactionPort insertThenFail = new SignUpTransactionAdapter(new RecordUserAccountPort() {
			@Override
			public User recordUserAccount(User user) {
				userPersistence.recordUserAccount(user);
				throw new IllegalStateException("forced failure after MySQL insert");
			}

			@Override
			public void updateProfileFields(String userId, String nickname, Long characterId) {
				throw new UnsupportedOperationException();
			}
		}, mock(RecordUserAgreementsPort.class), transactionManager);

		assertThatThrownBy(() -> authService(proofStore, mock(EmailVerificationOperationsAlertPort.class),
				insertThenFail, reservations).signUp(command(email, "rollback-name")))
				.isInstanceOf(IllegalStateException.class);

		assertThat(users.findByEmail(new Email(email))).isEmpty();
		assertThat(proofStore.loadProof(EmailVerificationService.hash(email), EmailVerificationService.hash(SIGNUP_TOKEN)))
				.isPresent();
		assertThat(reservations.load(owner)).contains(existing);
	}

	@Test
	void privacyAgreementInsertFailureRollsBackAndAllowsRetryWithTheSameRedisProofAndHold() {
		String email = "privacy-rollback@example.com";
		String nickname = "privacy-rollback";
		RedisEmailVerificationAdapter proofDelegate = new RedisEmailVerificationAdapter(redis);
		verifyCode(proofDelegate, email, "123456");
		String owner = "signup:" + EmailVerificationService.hash(email);
		NicknameReservationStorePort reservationDelegate = new RedisNicknameReservationAdapter(redis);
		String nicknameKey = new MySqlNicknameIdentityAdapter(jdbcTemplate).keyFor(new Nickname(nickname));
		NicknameReservationResult hold = reservationDelegate.reserve(owner, nicknameKey, nickname);
		AtomicBoolean nicknameCleanupObservedCommittedUser = new AtomicBoolean();
		AtomicBoolean proofCleanupObservedCommittedUser = new AtomicBoolean();
		NicknameReservationStorePort observedReservations = new ObservedReservationStore(reservationDelegate, () ->
				nicknameCleanupObservedCommittedUser.set(users.findByEmail(new Email(email)).isPresent()
						&& !org.springframework.transaction.support.TransactionSynchronizationManager
								.isActualTransactionActive()));
		EmailVerificationStorePort observedProofStore = new DelegatingStore(proofDelegate) {
			@Override
			public boolean removeProofIfVersionMatches(String emailKey, String version) {
				proofCleanupObservedCommittedUser.set(users.findByEmail(new Email(email)).isPresent()
						&& !org.springframework.transaction.support.TransactionSynchronizationManager
								.isActualTransactionActive());
				return super.removeProofIfVersionMatches(emailKey, version);
			}
		};
		SignUpCommand signupCommand = command(email, nickname);
		AuthService signup = authService(observedProofStore, mock(EmailVerificationOperationsAlertPort.class),
				transactions, observedReservations);

		jdbcTemplate.execute("ALTER TABLE user_agreements ADD CONSTRAINT chk_fail_privacy_agreement "
				+ "CHECK (agreement_type <> 'PRIVACY')");
		try {
			assertThatThrownBy(() -> signup.signUp(signupCommand))
					.satisfies(exception -> assertThat(rootCause(exception).getMessage())
							.contains("chk_fail_privacy_agreement"));
			assertThat(users.findByEmail(new Email(email))).isEmpty();
			assertThat(users.count()).isZero();
			assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_agreements", Integer.class)).isZero();
			assertThat(proofDelegate.loadProof(EmailVerificationService.hash(email),
					EmailVerificationService.hash(SIGNUP_TOKEN))).isPresent();
			assertThat(reservationDelegate.load(owner)).contains(hold);
		} finally {
			jdbcTemplate.execute("ALTER TABLE user_agreements DROP CHECK chk_fail_privacy_agreement");
		}

		assertThat(proofDelegate.loadProof(EmailVerificationService.hash(email),
				EmailVerificationService.hash(SIGNUP_TOKEN))).isPresent();
		assertThat(reservationDelegate.load(owner)).contains(hold);
		LocalDateTime beforeRetry = LocalDateTime.now(ZoneOffset.UTC);
		signup.signUp(signupCommand);
		LocalDateTime afterRetry = LocalDateTime.now(ZoneOffset.UTC);

		User saved = users.findByEmail(new Email(email)).orElseThrow();
		assertThat(users.count()).isEqualTo(1);
		assertCurrentSignupAgreements(saved.getId(), beforeRetry, afterRetry);
		assertThat(proofDelegate.loadProof(EmailVerificationService.hash(email),
				EmailVerificationService.hash(SIGNUP_TOKEN))).isEmpty();
		assertThat(reservationDelegate.load(owner)).isEmpty();
		assertThat(nicknameCleanupObservedCommittedUser).isTrue();
		assertThat(proofCleanupObservedCommittedUser).isTrue();
	}

	@Test
	void profileReservationBlocksSignupThroughRealRedisWithoutDatabaseMutex() {
		String userId = transactions.register(
				new User("profile-race@example.com", "password-hash", "profile-before", 1L),
				UserAgreementAcceptance.forSignup(true, true)).getId();
		String email = "signup-race@example.com";
		RedisEmailVerificationAdapter proofStore = new RedisEmailVerificationAdapter(redis);
		verifyCode(proofStore, email, "123456");
		NicknameReservationStorePort reservations = new RedisNicknameReservationAdapter(redis);
		UserProfileCommandService profile = new UserProfileCommandService(
				accounts, userPersistence, accounts, mock(ResolveFixedCharacterAvatarPort.class), reservations,
				new MySqlNicknameIdentityAdapter(jdbcTemplate));
		AuthService signup = authService(proofStore, mock(EmailVerificationOperationsAlertPort.class));
		assertThat(profile.reserveIfAvailable("shared-race-name", userId)).isTrue();

		assertThatThrownBy(() -> signup.signUp(command(email, "shared-race-name")))
				.isInstanceOf(AuthException.class);
		assertThat(users.findByEmail(new Email(email))).isEmpty();
		assertThat(reservations.load("user:" + userId)).isPresent();
	}

	@Test
	void signupStartedWithReservationCanCommitAfterExpiryWithoutDeletingNewOwnersHold() throws Exception {
		String emailA = "expiry-a@example.com";
		String emailB = "expiry-b@example.com";
		RedisEmailVerificationAdapter proofA = new RedisEmailVerificationAdapter(redis);
		RedisEmailVerificationAdapter proofB = new RedisEmailVerificationAdapter(redis);
		verifyCode(proofA, emailA, "123456");
		verifyCode(proofB, emailB, "123456");
		NicknameReservationStorePort reservations = new RedisNicknameReservationAdapter(redis);
		String ownerA = "signup:" + EmailVerificationService.hash(emailA);
		String ownerB = "signup:" + EmailVerificationService.hash(emailB);
		String nicknameKey = new MySqlNicknameIdentityAdapter(jdbcTemplate).keyFor(new Nickname("expiry-race"));
		NicknameReservationResult holdA = reservations.reserve(ownerA, nicknameKey, "expiry-race");
		CountDownLatch signupReachedInsert = new CountDownLatch(1);
		CountDownLatch allowInsert = new CountDownLatch(1);
		SignUpTransactionPort delayedInsert = (user, acceptedAt) -> {
			signupReachedInsert.countDown();
			try {
				if (!allowInsert.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Signup insert was not released");
			} catch (InterruptedException exception) {
				Thread.currentThread().interrupt();
				throw new IllegalStateException(exception);
			}
			return transactions.register(user, acceptedAt);
		};
		AuthService signupA = authService(proofA, mock(EmailVerificationOperationsAlertPort.class), delayedInsert,
				reservations);
		var executor = Executors.newSingleThreadExecutor();
		try {
			var signupAResult = executor.submit(() -> signupA.signUp(command(emailA, "expiry-race")));
			assertThat(signupReachedInsert.await(5, TimeUnit.SECONDS)).isTrue();

			String redisOwnerKey = "nickname-reservations:v1:{nickname-holds-v1}:owner:" + ownerA;
			String redisNicknameKey = "nickname-reservations:v1:{nickname-holds-v1}:nickname:" + nicknameKey;
			redis.expire(redisOwnerKey, java.time.Duration.ofMillis(25));
			redis.expire(redisNicknameKey, java.time.Duration.ofMillis(25));
			Thread.sleep(60);
			NicknameReservationResult holdB = reservations.reserve(ownerB, nicknameKey, "expiry-race");
			allowInsert.countDown();
			signupAResult.get(5, TimeUnit.SECONDS);

			assertThat(users.findByEmail(new Email(emailA))).isPresent();
			assertThat(reservations.load(ownerB)).contains(holdB);
			AuthService signupB = authService(proofB, mock(EmailVerificationOperationsAlertPort.class), transactions,
					reservations);
			assertThatThrownBy(() -> signupB.signUp(command(emailB, "expiry-race")))
					.isInstanceOfSatisfying(AuthException.class,
							exception -> assertThat(exception.getErrorCode().name()).isEqualTo("NICKNAME_ALREADY_EXISTS"));
			assertThat(users.findByEmail(new Email(emailB))).isEmpty();
			assertThat(reservations.load(ownerB)).contains(holdB);
		} finally {
			allowInsert.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	void databaseConflictRollsBackSignupAndLeavesActualRedisProofForRetry() {
		String email = "rollback@example.com";
		transactions.register(new User("existing@example.com", "password-hash", "taken-nickname", 1L),
				UserAgreementAcceptance.forSignup(true, true));
		RedisEmailVerificationAdapter store = new RedisEmailVerificationAdapter(redis);
		verifyCode(store, email, "123456");
		AuthService signup = authService(store, mock(EmailVerificationOperationsAlertPort.class));

		assertThatThrownBy(() -> signup.signUp(command(email, "taken-nickname")))
				.isInstanceOf(AuthException.class);
		assertThat(users.findByEmail(new Email(email))).isEmpty();
		assertThat(store.loadProof(EmailVerificationService.hash(email), EmailVerificationService.hash(SIGNUP_TOKEN)))
				.isPresent();
	}

	@Test
	void concurrentSignupWithTheSameVerifiedEmailStoresOnlyTheWinningUsersAgreementHistory() throws Exception {
		String email = "concurrent@example.com";
		RedisEmailVerificationAdapter delegate = new RedisEmailVerificationAdapter(redis);
		verifyCode(delegate, email, "123456");
		var executor = Executors.newFixedThreadPool(2);
		CyclicBarrier start = new CyclicBarrier(2);
		EmailVerificationStorePort bothReadTheProof = new DelegatingStore(delegate) {
			@Override
			public Optional<SignupEmailProof> loadProof(String emailKey, String tokenHash) {
				Optional<SignupEmailProof> proof = super.loadProof(emailKey, tokenHash);
				try {
					start.await(10, TimeUnit.SECONDS);
				} catch (Exception exception) {
					throw new IllegalStateException(exception);
				}
				return proof;
			}
		};
		reserveSignup(email, "concurrent-one");
		AuthService signup = authService(bothReadTheProof, mock(EmailVerificationOperationsAlertPort.class));
		LocalDateTime beforeConcurrentSignup = LocalDateTime.now(ZoneOffset.UTC);
		List<SignupOutcome> outcomes;
		try {
			var first = executor.submit(() -> trySignup(signup, command(email, "concurrent-one"), start));
			var second = executor.submit(() -> trySignup(signup, command(email, "concurrent-one"), start));
			outcomes = List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
		} finally {
			executor.shutdownNow();
		}

		LocalDateTime afterConcurrentSignup = LocalDateTime.now(ZoneOffset.UTC);
		assertThat(outcomes).filteredOn(outcome -> outcome.errorCode() == null).hasSize(1);
		assertThat(outcomes).filteredOn(outcome -> outcome.errorCode() != null)
				.extracting(SignupOutcome::errorCode)
				.allMatch(code -> List.of("EMAIL_ALREADY_EXISTS", "NICKNAME_ALREADY_EXISTS",
						"NICKNAME_RESERVATION_REQUIRED").contains(code));

		String winningNickname = outcomes.stream()
				.filter(outcome -> outcome.errorCode() == null)
				.findFirst()
				.orElseThrow()
				.nickname();
		User saved = users.findByEmail(new Email(email)).orElseThrow();
		assertThat(saved.getNickname()).isEqualTo(winningNickname);
		assertThat(users.count()).isEqualTo(1);
		assertCurrentSignupAgreements(saved.getId(), beforeConcurrentSignup, afterConcurrentSignup);
	}

	@Test
	void committedSignupSurvivesRedisCleanupFailureAndReportsItOperationally() {
		String email = "cleanup@example.com";
		RedisEmailVerificationAdapter delegate = new RedisEmailVerificationAdapter(redis);
		verifyCode(delegate, email, "123456");
		EmailVerificationStorePort failingCleanup = new DelegatingStore(delegate) {
			@Override
			public boolean removeProofIfVersionMatches(String emailKey, String version) {
				throw new IllegalStateException("Redis unavailable");
			}
		};
		EmailVerificationOperationsAlertPort alerts = mock(EmailVerificationOperationsAlertPort.class);

		reserveSignup(email, "cleanup-nickname");
		authService(failingCleanup, alerts).signUp(command(email, "cleanup-nickname"));

		assertThat(users.findByEmail(new Email(email))).isPresent();
		assertThat(delegate.loadProof(EmailVerificationService.hash(email),
				EmailVerificationService.hash(SIGNUP_TOKEN))).isPresent();
		verify(alerts).signupProofCleanupFailed("IllegalStateException");
	}

	private AuthService authService(EmailVerificationStorePort store, EmailVerificationOperationsAlertPort alerts) {
		return authService(store, alerts, transactions, new RedisNicknameReservationAdapter(redis));
	}

	private AuthService authService(EmailVerificationStorePort store, EmailVerificationOperationsAlertPort alerts,
			SignUpTransactionPort signupTransactions, NicknameReservationStorePort reservations) {
		CheckSignUpCharacterSelectionPort characters = mock(CheckSignUpCharacterSelectionPort.class);
		given(characters.isSelectableFixedCharacter(1L)).willReturn(true);
		PasswordProtectionPort passwords = mock(PasswordProtectionPort.class);
		given(passwords.protect("abc@123")).willReturn("password-hash");
		return new AuthService(
				mock(LoadUserForPasswordResetPort.class),
				accounts,
				userPersistence,
				mock(LoadVerificationPort.class),
				mock(ManageVerificationPort.class),
				mock(LoadCompletedEmailVerificationPort.class),
				mock(RecordCompletedEmailVerificationPort.class),
				mock(IssueVerificationEmailPort.class),
				passwords,
				characters,
				new EmailVerificationPolicy(),
				new PasswordPolicy(),
				store,
				alerts,
				signupTransactions,
				new MySqlNicknameIdentityAdapter(jdbcTemplate),
				reservations);
	}

	private static final class ObservedReservationStore implements NicknameReservationStorePort {
		private final NicknameReservationStorePort delegate;
		private final Runnable onRelease;

		private ObservedReservationStore(NicknameReservationStorePort delegate, Runnable onRelease) {
			this.delegate = delegate;
			this.onRelease = onRelease;
		}

		@Override
		public NicknameReservationResult reserve(String ownerKey, String nicknameKey, String nickname) {
			return delegate.reserve(ownerKey, nicknameKey, nickname);
		}

		@Override
		public Optional<NicknameReservationResult> load(String ownerKey) {
			return delegate.load(ownerKey);
		}

		@Override
		public boolean isHeldBy(String nicknameKey, String ownerKey) {
			return delegate.isHeldBy(nicknameKey, ownerKey);
		}

		@Override
		public Optional<NicknameReservationResult> loadVerified(String ownerKey, String nicknameKey) {
			return delegate.loadVerified(ownerKey, nicknameKey);
		}

		@Override
		public boolean releaseIfVersionMatches(String ownerKey, String nicknameKey, String version) {
			onRelease.run();
			return delegate.releaseIfVersionMatches(ownerKey, nicknameKey, version);
		}
	}

	private static void verifyCode(EmailVerificationStorePort store, String email, String code) {
		String emailKey = EmailVerificationService.hash(email);
		String generation = "generation-" + email;
		store.reserve(emailKey, generation, EmailVerificationService.hash(code), UUID.randomUUID().toString());
		store.activate(emailKey, generation);
		assertThat(store.verify(emailKey, EmailVerificationService.hash(code), UUID.randomUUID().toString(),
				EmailVerificationService.hash(SIGNUP_TOKEN)).status())
				.isEqualTo(EmailVerificationStorePort.VerificationStatus.VERIFIED);
	}

	private void assertCurrentSignupAgreements(String userId, LocalDateTime notBefore, LocalDateTime notAfter) {
		assertThat(jdbcTemplate.queryForList(
				"SELECT agreement_type FROM user_agreements WHERE user_id = ? ORDER BY agreement_type",
				String.class, userId)).containsExactly("PRIVACY", "TERMS");
		assertThat(jdbcTemplate.queryForList(
				"SELECT agreement_version FROM user_agreements WHERE user_id = ? ORDER BY agreement_type",
				String.class, userId)).containsOnly("2025-07-24");
		List<LocalDateTime> acceptedAtValues = jdbcTemplate.queryForList(
				"SELECT accepted_at FROM user_agreements WHERE user_id = ? ORDER BY agreement_type",
				LocalDateTime.class, userId);
		assertThat(acceptedAtValues).hasSize(2);
		assertThat(acceptedAtValues).containsOnly(acceptedAtValues.get(0));
		assertThat(acceptedAtValues.get(0)).isBetween(notBefore.minusSeconds(1), notAfter.plusSeconds(1));
		assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_agreements", Integer.class)).isEqualTo(2);
	}

	private static Throwable rootCause(Throwable throwable) {
		Throwable current = throwable;
		while (current.getCause() != null) {
			current = current.getCause();
		}
		return current;
	}

	private static SignupOutcome trySignup(AuthService signup, SignUpCommand command, CyclicBarrier start)
			throws Exception {
		start.await();
		try {
			signup.signUp(command);
			return new SignupOutcome(command.nickname(), null);
		} catch (AuthException exception) {
			return new SignupOutcome(command.nickname(), exception.getErrorCode().name());
		} catch (com.pikume.back.user.application.exception.NicknameReservationRequiredException exception) {
			return new SignupOutcome(command.nickname(), "NICKNAME_RESERVATION_REQUIRED");
		}
	}

	private record SignupOutcome(String nickname, String errorCode) {
	}

	private NicknameReservationResult reserveSignup(String email, String nickname) {
		String key = new MySqlNicknameIdentityAdapter(jdbcTemplate).keyFor(new Nickname(nickname));
		return new RedisNicknameReservationAdapter(redis).reserve(
				"signup:" + EmailVerificationService.hash(email), key, nickname);
	}

	private static SignUpCommand command(String email, String nickname) {
		return new SignUpCommand(email, "abc@123", nickname, 1L, SIGNUP_TOKEN, true, true);
	}

	private abstract static class DelegatingStore implements EmailVerificationStorePort {
		private final EmailVerificationStorePort delegate;

		private DelegatingStore(EmailVerificationStorePort delegate) {
			this.delegate = delegate;
		}

		@Override
		public ReservationResult reserve(String emailKey, String generation, String codeHash, String requestId) {
			return delegate.reserve(emailKey, generation, codeHash, requestId);
		}

		@Override
		public Optional<LocalDateTime> activate(String emailKey, String generation) {
			return delegate.activate(emailKey, generation);
		}

		@Override
		public VerificationResult verify(String emailKey, String submittedCodeHash, String version, String tokenHash) {
			return delegate.verify(emailKey, submittedCodeHash, version, tokenHash);
		}

		@Override
		public Optional<com.pikume.back.user.auth.application.dto.SignupEmailProof> loadProof(String emailKey,
				String tokenHash) {
			return delegate.loadProof(emailKey, tokenHash);
		}

		@Override
		public boolean removeProofIfVersionMatches(String emailKey, String version) {
			return delegate.removeProofIfVersionMatches(emailKey, version);
		}
	}
}
