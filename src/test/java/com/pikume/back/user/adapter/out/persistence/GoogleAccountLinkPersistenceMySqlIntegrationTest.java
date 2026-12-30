package com.pikume.back.user.adapter.out.persistence;

import com.pikume.back.user.application.port.out.GoogleAccountLinkStorePort;
import com.pikume.back.user.domain.GoogleAccountLink;
import com.pikume.back.user.domain.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest(properties = {
		"spring.flyway.enabled=true",
		"spring.jpa.hibernate.ddl-auto=none",
		"spring.jpa.properties.hibernate.cache.use_second_level_cache=false",
		"spring.jpa.properties.hibernate.cache.use_query_cache=false"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
@Tag("mysql-migration")
@Import(GoogleAccountLinkPersistenceAdapter.class)
@DisplayName("Google account link MySQL persistence")
class GoogleAccountLinkPersistenceMySqlIntegrationTest {

	@Container
	private static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4")
			.withDatabaseName("google_account_link_test")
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
	private EntityManager entityManager;

	@Autowired
	private GoogleAccountLinkStorePort googleAccountLinks;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Test
	@DisplayName("V16 MySQL 스키마에서 Google sub의 대소문자를 구분해 회원을 조회한다")
	void loadsDistinctGoogleSubjectsByExactCase() {
		assertThat(jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM flyway_schema_history WHERE version = '16' AND success = 1",
				Integer.class)).isEqualTo(1);
		User first = persistAndFlush(
				new User("first-link@example.com", null, "first-link", 1L));
		User second = persistAndFlush(
				new User("second-link@example.com", null, "second-link", 1L));
		googleAccountLinks.insert(new GoogleAccountLink(first.getId(), "GoogleSubA", "first@example.com"));
		googleAccountLinks.insert(new GoogleAccountLink(second.getId(), "googlesuba", "second@example.com"));
		entityManager.flush();
		entityManager.clear();

		GoogleAccountLink firstLink = googleAccountLinks.loadByGoogleSubject("GoogleSubA").orElseThrow();
		assertThat(firstLink.getUserId()).isEqualTo(first.getId());
		assertThat(firstLink.getGoogleSubject()).isEqualTo("GoogleSubA");
		entityManager.clear();
		GoogleAccountLink secondLink = googleAccountLinks.loadByGoogleSubject("googlesuba").orElseThrow();
		assertThat(secondLink.getUserId()).isEqualTo(second.getId());
		assertThat(secondLink.getGoogleSubject()).isEqualTo("googlesuba");
		assertThat(secondLink.getUserId()).isNotEqualTo(firstLink.getUserId());
		entityManager.clear();
		assertThat(googleAccountLinks.loadByGoogleSubject("GOOGLESUBA")).isEmpty();
	}

	@Test
	@DisplayName("생성·수정 시각을 실제 MySQL에 저장한다")
	void storesCreatedAndUpdatedTimes() throws InterruptedException {
		User user = new User("google-link@example.com", null, "google-link-user", 1L);
		user.markOnboardingRequired();
		user = persistAndFlush(user);
		GoogleAccountLink link = new GoogleAccountLink(user.getId(), "google-sub", "first@example.com");

		googleAccountLinks.insert(link);
		entityManager.flush();
		entityManager.clear();

		GoogleAccountLink inserted = googleAccountLinks.loadByUserId(user.getId()).orElseThrow();
		LocalDateTime createdAt = inserted.getCreatedAt();
		LocalDateTime firstUpdatedAt = inserted.getUpdatedAt();
		assertThat(createdAt).isNotNull();
		assertThat(firstUpdatedAt).isNotNull();

		Thread.sleep(10);
		inserted.updateVerifiedGoogleEmail("updated@example.com");
		entityManager.flush();
		entityManager.clear();

		GoogleAccountLink updated = googleAccountLinks.loadByUserId(user.getId()).orElseThrow();
		assertThat(updated.getGoogleEmail()).isEqualTo("updated@example.com");
		assertThat(updated.getCreatedAt()).isEqualTo(createdAt);
		assertThat(updated.getUpdatedAt()).isAfter(firstUpdatedAt);
		User storedUser = entityManager.find(User.class, user.getId());
		assertThat(storedUser.isOnboardingRequired()).isTrue();
		assertThat(jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM user_agreements WHERE user_id = ?", Integer.class, user.getId())).isZero();
	}
	private <T> T persistAndFlush(T entity) {
		entityManager.persist(entity);
		entityManager.flush();
		return entity;
	}

}
