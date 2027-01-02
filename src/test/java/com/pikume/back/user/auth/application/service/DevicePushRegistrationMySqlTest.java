package com.pikume.back.user.auth.application.service;

import com.pikume.back.fixture.AgreementTestImages;
import com.pikume.back.notification.adapter.out.persistence.FcmTokenJpaRepository;
import com.pikume.back.notification.adapter.out.persistence.FcmTokenPersistenceAdapter;
import com.pikume.back.notification.application.service.PushTokenService;
import com.pikume.back.notification.domain.FcmToken;
import com.pikume.back.user.adapter.out.crosscontext.NotificationAdapterForUser;
import com.pikume.back.user.application.port.in.QueryUserIdentityUseCase;
import com.pikume.back.user.auth.application.port.out.AuthenticationTokenPort;
import com.pikume.back.user.auth.application.port.out.RefreshSessionPort;
import com.pikume.back.user.auth.application.port.out.RevokeDevicePushTokenPort;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DataJpaTest(properties = {"spring.flyway.enabled=true", "spring.jpa.hibernate.ddl-auto=none"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Import(DevicePushRegistrationMySqlTest.Configuration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DevicePushRegistrationMySqlTest {
	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer(AgreementTestImages.MYSQL)
			.withDatabaseName("push_test").withUsername("test").withPassword("test");
	@Container
	private static final GenericContainer<?> REDIS = new GenericContainer<>(AgreementTestImages.REDIS).withExposedPorts(6379);

	@DynamicPropertySource
	static void configure(DynamicPropertyRegistry properties) {
		properties.add("spring.datasource.url", MYSQL::getJdbcUrl);
		properties.add("spring.datasource.username", MYSQL::getUsername);
		properties.add("spring.datasource.password", MYSQL::getPassword);
		properties.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
	}

	@Autowired private FcmTokenPersistenceAdapter push;
	@Autowired private FcmTokenJpaRepository repository;
	@Autowired private RefreshSessionPort sessions;
	@Autowired private PlatformTransactionManager transactions;
	@Autowired private JdbcTemplate jdbc;

	@Test
	void reRegistrationAfterSessionCheckSurvivesDelayedLogout() throws Exception {
		String oldToken = token("old");
		String newToken = token("new");
		sessions.startSession("user", "Phone", "old-session", oldToken);
		push.registerPushToken("user", "same-push", "Phone");
		push.registerPushToken("user", "other-device", "phone");
		push.registerPushToken("other", "other-user", "Phone");
		var oldRegistrations = push.findDevicePushRegistrations("user", "Phone");
		var checked = new CountDownLatch(1);
		var resume = new CountDownLatch(1);
		RefreshSessionPort delayed = mock(RefreshSessionPort.class, delegatesTo(sessions));
		when(delayed.hasActiveSession(anyString(), anyString())).thenAnswer(call -> {
			boolean active = sessions.hasActiveSession(call.getArgument(0), call.getArgument(1));
			checked.countDown();
			if (!resume.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
			return active;
		});
		var notifications = new NotificationAdapterForUser(new PushTokenService(push, push));
		var service = new UserSessionService(mock(AuthenticationTokenPort.class), delayed, notifications,
				mock(QueryUserIdentityUseCase.class));
		var executor = Executors.newSingleThreadExecutor();
		try {
			var logout = executor.submit(() -> service.logoutWithRefreshToken(oldToken, "Phone"));
			assertThat(checked.await(10, TimeUnit.SECONDS)).isTrue();
			sessions.startSession("user", "Phone", "new-session", newToken);
			push.registerPushToken("user", "same-push", "Phone");
			var newRegistrations = push.findDevicePushRegistrations("user", "Phone");
			assertThat(newRegistrations).hasSize(1).doesNotContainAnyElementsOf(oldRegistrations);
			assertThat(push.loadPushDeliveryTokens("user")).containsExactlyInAnyOrder("same-push", "other-device");
			resume.countDown();
			logout.get(10, TimeUnit.SECONDS);
			assertThat(sessions.hasActiveSession("user", "Phone")).isTrue();
			assertThat(push.findDevicePushRegistrations("user", "Phone")).isEqualTo(newRegistrations);
			assertThat(push.loadPushDeliveryTokens("user")).containsExactlyInAnyOrder("same-push", "other-device");
			assertThat(push.loadPushDeliveryTokens("other")).containsExactly("other-user");
		} finally {
			resume.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	void missingOrUnidentifiablePushRegistrationDoesNotRestoreRevokedSession() {
		for (boolean lookupFails : List.of(false, true)) {
			String user = lookupFails ? "lookup-failed" : "lookup-empty";
			String refresh = token(user);
			sessions.startSession(user, "phone", "session", refresh);
			var pushCleanup = mock(RevokeDevicePushTokenPort.class);
			if (lookupFails) {
				when(pushCleanup.findDevicePushRegistrations(user, "phone"))
						.thenThrow(new IllegalStateException("lookup failed"));
			} else {
				when(pushCleanup.findDevicePushRegistrations(user, "phone")).thenReturn(List.of());
			}
			var service = new UserSessionService(mock(AuthenticationTokenPort.class), sessions, pushCleanup,
					mock(QueryUserIdentityUseCase.class));

			service.logoutWithRefreshToken(refresh, "phone");

			verify(pushCleanup).findDevicePushRegistrations(user, "phone");
			verify(pushCleanup, never()).revokeDevicePushRegistrations(org.mockito.ArgumentMatchers.anyList());
			assertThat(sessions.hasActiveSession(user, "phone")).isFalse();
			assertThat(sessions.rotate(refresh, token("next-" + user))).isEmpty();
		}
	}

	@Test
	void duplicateRowsAndConcurrentRegistrationsLeaveOneDeliveryTarget() throws Exception {
		repository.saveAllAndFlush(List.of(new FcmToken("duplicate", "same", "phone"),
				new FcmToken("duplicate", "same", "phone")));
		var old = push.findDevicePushRegistrations("duplicate", "phone");
		push.registerPushToken("duplicate", "same", "phone");
		push.revokeDevicePushRegistrations(old);
		assertThat(push.findDevicePushRegistrations("duplicate", "phone")).hasSize(1);
		assertThat(push.loadPushDeliveryTokens("duplicate")).containsExactly("same");
		push.revokeDevicePushRegistrations(push.findDevicePushRegistrations("duplicate", "phone"));

		var executor = Executors.newFixedThreadPool(2);
		try {
			for (int i = 0; i < 20; i++) {
				var start = new CountDownLatch(1);
				String second = i % 2 == 0 ? "same" : "different";
				var first = executor.submit(() -> { start.await(); push.registerPushToken("race", "same", "phone"); return null; });
				var next = executor.submit(() -> { start.await(); push.registerPushToken("race", second, "phone"); return null; });
				start.countDown();
				first.get(10, TimeUnit.SECONDS);
				next.get(10, TimeUnit.SECONDS);
				assertThat(push.findDevicePushRegistrations("race", "phone")).hasSize(1);
				assertThat(push.loadPushDeliveryTokens("race")).hasSize(1);
				push.revokeDevicePushRegistrations(push.findDevicePushRegistrations("race", "phone"));
			}
		} finally {
			executor.shutdownNow();
		}
	}

	@Test
	void registrationAfterDeletionSurvivesRepeatedCleanup() {
		push.registerPushToken("deleted-first", "old", "phone");
		var old = push.findDevicePushRegistrations("deleted-first", "phone");
		push.revokeDevicePushRegistrations(old);
		push.registerPushToken("deleted-first", "new", "phone");
		push.revokeDevicePushRegistrations(old);
		assertThat(push.findDevicePushRegistrations("deleted-first", "phone")).hasSize(1);
		assertThat(push.loadPushDeliveryTokens("deleted-first")).containsExactly("new");
	}

	@Test
	void distinguishesTrailingSpacesAndNullRegistrationKeys() {
		push.registerPushToken("spaces", "plain", "Phone");
		push.registerPushToken("spaces", "trailing", "Phone ");
		push.registerPushToken("spaces", "lower", "phone");
		push.revokeDevicePushRegistrations(push.findDevicePushRegistrations("spaces", "Phone"));
		assertThat(push.loadPushDeliveryTokens("spaces")).containsExactlyInAnyOrder("trailing", "lower");
		assertThat(push.findDevicePushRegistrations("spaces", "Phone ")).hasSize(1);

		push.registerPushToken("nullable", "old", null);
		push.registerPushToken("nullable", "new", null);
		assertThat(push.findDevicePushRegistrations("nullable", null)).hasSize(1);
		assertThat(push.loadPushDeliveryTokens("nullable")).containsExactly("new");
		push.registerPushToken(null, "null-old", "nullable-device");
		push.registerPushToken(null, "null-new", "nullable-device");
		assertThat(push.findDevicePushRegistrations(null, "nullable-device")).hasSize(1);
		assertThat(repository.findAll()).filteredOn(row -> row.getUserId() == null)
				.extracting(FcmToken::getToken).containsExactly("null-new");
	}

	@Test
	void laterInsertWaitsForEarlierUncommittedRegistration() throws Exception {
		var inserted = new CountDownLatch(1);
		var commit = new CountDownLatch(1);
		var started = new CountDownLatch(1);
		var executor = Executors.newFixedThreadPool(2);
		try {
			var first = executor.submit(() -> {
				var tx = new TransactionTemplate(transactions);
				tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
				tx.executeWithoutResult(status -> {
					var registration = repository.saveAndFlush(new FcmToken("ordered", "first", "phone"));
					repository.deleteOtherRegistrations("ordered", "phone", registration.getId());
					inserted.countDown();
					try {
						if (!commit.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
					} catch (InterruptedException exception) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(exception);
					}
				});
			});
			assertThat(inserted.await(10, TimeUnit.SECONDS)).isTrue();
			var second = executor.submit(() -> {
				started.countDown();
				push.registerPushToken("ordered", "second", "phone");
			});
			assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
			assertThatThrownBy(() -> second.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
			commit.countDown();
			first.get(10, TimeUnit.SECONDS);
			second.get(10, TimeUnit.SECONDS);
			assertThat(push.findDevicePushRegistrations("ordered", "phone")).hasSize(1);
			assertThat(push.loadPushDeliveryTokens("ordered")).containsExactly("second");
		} finally {
			commit.countDown();
			executor.shutdownNow();
		}
	}

	@Test
	void lowerIdInsertedAfterHigherIdRemovesTheHigherId() {
		var reserved = repository.saveAndFlush(new FcmToken("reverse", "reserved", "phone")).getId();
		push.revokeDevicePushRegistrations(List.of(reserved));
		push.registerPushToken("reverse", "higher", "phone");
		new TransactionTemplate(transactions).executeWithoutResult(status -> {
			jdbc.update("INSERT INTO fcm (id, user_id, token, device_id) VALUES (?, ?, ?, ?)", reserved, "reverse", "lower", "phone");
			repository.deleteOtherRegistrations("reverse", "phone", reserved);
		});
		assertThat(push.findDevicePushRegistrations("reverse", "phone")).containsExactly(reserved);
		assertThat(push.loadPushDeliveryTokens("reverse")).containsExactly("lower");
	}

	@Test
	void logoutDeletesAllDuplicateRegistrationsWithoutReregistration() {
		repository.saveAllAndFlush(List.of(new FcmToken("duplicates-only", "same", "phone"),
				new FcmToken("duplicates-only", "same", "phone")));
		var ids = push.findDevicePushRegistrations("duplicates-only", "phone");
		assertThat(ids).hasSize(2);
		push.revokeDevicePushRegistrations(ids);
		assertThat(push.loadPushDeliveryTokens("duplicates-only")).isEmpty();
	}

	private static String token(String value) {
		byte[] bytes = new byte[32];
		byte[] input = value.getBytes(StandardCharsets.US_ASCII);
		System.arraycopy(input, 0, bytes, 0, input.length);
		return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
	}

	@TestConfiguration(proxyBeanMethods = false)
	@ComponentScan(basePackages = "com.pikume.back.security.adapter.out.persistence", useDefaultFilters = false,
			includeFilters = @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE, classes = RefreshSessionPort.class))
	static class Configuration {
		@Bean FcmTokenPersistenceAdapter push(FcmTokenJpaRepository repository, PlatformTransactionManager transactions) {
			return new FcmTokenPersistenceAdapter(repository, transactions);
		}
		@Bean LettuceConnectionFactory redisConnections() {
			return new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
		}
		@Bean StringRedisTemplate redis(LettuceConnectionFactory connections) { return new StringRedisTemplate(connections); }
	}
}
