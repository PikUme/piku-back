package com.pikume.back.notification.adapter.out.persistence;

import com.pikume.back.notification.domain.FcmToken;
import com.pikume.back.testsupport.AbstractJpaQueryCountIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.assertj.core.api.Assertions.assertThat;

class FcmTokenJpaRepositoryTest extends AbstractJpaQueryCountIntegrationTest {
	@Autowired private FcmTokenJpaRepository repository;

	@Test
	void deletesOnlyCapturedRegistrationsForUserAndDevice() {
		repository.save(new FcmToken("user-a", "token-a", "shared-device"));
		repository.save(new FcmToken("user-b", "token-b", "shared-device"));
		repository.save(new FcmToken("user-a", "token-c", "other-device"));
		var captured = repository.findRegistrationIds("user-a", "shared-device");
		repository.deleteRegistrations(captured);
		flushAndClear();

		assertThat(repository.findAll()).extracting(FcmToken::getToken)
				.containsExactlyInAnyOrder("token-b", "token-c");
	}
}
