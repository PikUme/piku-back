package com.pikume.back.user.auth.adapter.out.cache;

import com.pikume.back.user.auth.application.dto.GoogleAuthenticationProofResult;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationClient;
import com.pikume.back.user.auth.domain.google.GoogleAuthenticationPurpose;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(properties = {
		"spring.flyway.enabled=false",
		"spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import(GoogleProofReadOnlyTransactionRedisIntegrationTest.RedisConfiguration.class)
@DisplayName("Google proof Redis access inside JPA transactions")
class GoogleProofReadOnlyTransactionRedisIntegrationTest {

	@Container
	private static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.4")
			.withDatabaseName("google_proof_redis_transaction_test")
			.withUsername("test")
			.withPassword("test");

	@Container
	private static final GenericContainer<?> REDIS =
			new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

	@DynamicPropertySource
	static void configureDataSource(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
		registry.add("spring.datasource.username", MYSQL::getUsername);
		registry.add("spring.datasource.password", MYSQL::getPassword);
		registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
		registry.add("spring.jpa.database-platform", () -> "org.hibernate.dialect.MySQLDialect");
	}

	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private PlatformTransactionManager transactionManager;
	@Autowired
	private StringRedisTemplate redis;

	@BeforeEach
	void prepareStorage() {
		jdbc.execute("""
				CREATE TABLE IF NOT EXISTS google_proof_transaction_marker (
					id BIGINT PRIMARY KEY
				) ENGINE=InnoDB
				""");
		jdbc.update("DELETE FROM google_proof_transaction_marker");
		redis.getConnectionFactory().getConnection().serverCommands().flushDb();
	}

	@Test
	@DisplayName("외부 read-only JPA transaction에서도 proof 조회는 성공하고 소비하지 않는다")
	void readsProofInsideReadOnlyJpaTransactionWithoutConsumingIt() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		GoogleAuthenticationRedisTestFixture.Flow flow =
				fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		fixture.complete(flow);
		GoogleAuthenticationProofResult proof = fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LOGIN, null);

		Boolean validInsideReadOnlyTransaction = transaction(true).execute(status -> {
			assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
			assertThat(TransactionSynchronizationManager.isCurrentTransactionReadOnly()).isTrue();
			return fixture.credentials.findValid(
					proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN,
					GoogleAuthenticationClient.WEB, null).isPresent();
		});

		assertThat(validInsideReadOnlyTransaction).isTrue();
		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isPresent();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isPresent();
	}

	@Test
	@DisplayName("proof를 소비한 뒤 MySQL transaction을 rollback해도 Redis 증거는 복구되지 않는다")
	void databaseRollbackDoesNotRestoreConsumedRedisProof() {
		GoogleAuthenticationRedisTestFixture fixture = new GoogleAuthenticationRedisTestFixture(redis);
		GoogleAuthenticationRedisTestFixture.Flow flow =
				fixture.start(GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null);
		fixture.complete(flow);
		GoogleAuthenticationProofResult proof = fixture.exchange(
				flow, flow.clientVerifier(), GoogleAuthenticationPurpose.LOGIN, null);

		Boolean consumedInsideRolledBackTransaction = transaction(false).execute(status -> {
			assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
			jdbc.update("INSERT INTO google_proof_transaction_marker (id) VALUES (1)");
			boolean consumed = fixture.credentials.consume(
					proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null)
					.isPresent();
			status.setRollbackOnly();
			return consumed;
		});

		assertThat(consumedInsideRolledBackTransaction).isTrue();
		assertThat(jdbc.queryForObject(
				"SELECT COUNT(*) FROM google_proof_transaction_marker", Long.class)).isZero();
		assertThat(fixture.credentials.findValid(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
		assertThat(fixture.credentials.consume(
				proof.googleProofToken(), GoogleAuthenticationPurpose.LOGIN, GoogleAuthenticationClient.WEB, null))
				.isEmpty();
	}

	private TransactionTemplate transaction(boolean readOnly) {
		TransactionTemplate transaction = new TransactionTemplate(transactionManager);
		transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
		transaction.setReadOnly(readOnly);
		return transaction;
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class RedisConfiguration {

		@Bean
		RedisConnectionFactory googleAuthRedisConnectionFactory() {
			return new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
		}

		@Bean
		StringRedisTemplate googleAuthStringRedisTemplate(RedisConnectionFactory connectionFactory) {
			return new StringRedisTemplate(connectionFactory);
		}
	}
}
