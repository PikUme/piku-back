package com.pikume.back.user.adapter.out.persistence;

import com.pikume.back.user.domain.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
class UserAuthenticationPersistenceIntegrationTest {
	@Autowired private UserJpaRepository users;
	@Autowired private EntityManager entityManager;

	@Test
	void withdrawnUserCannotLogInOrLoadSession() {
		var user = new User("withdrawn@example.com", "password", "withdrawn", 1L);
		users.saveAndFlush(user);
		var adapter = new UserAccountPersistenceAdapter(users);
		assertThat(adapter.loadForLogin("withdrawn@example.com")).isPresent();
		assertThat(adapter.loadForSession(user.getId())).isPresent();

		user.withdraw();
		users.saveAndFlush(user);
		entityManager.clear();

		assertThat(adapter.loadForLogin("withdrawn@example.com")).isEmpty();
		assertThat(adapter.loadForSession(user.getId())).isEmpty();
	}
}
