package com.pikume.back.notification.adapter.out.persistence;

import com.pikume.back.notification.domain.FcmToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.never;

@ExtendWith(MockitoExtension.class)
class FcmTokenPersistenceAdapterTest {
	@InjectMocks private FcmTokenPersistenceAdapter adapter;
	@Mock private FcmTokenJpaRepository repository;

	@Test
	void loadsDeliveryTokens() {
		given(repository.findAllByUserId("user")).willReturn(List.of(
				new FcmToken("user", "one", "phone"), new FcmToken("user", "two", "tablet")));
		assertThat(adapter.loadPushDeliveryTokens("user")).containsExactlyInAnyOrder("one", "two");
	}

	@Test
	void replacesEveryCapturedRegistrationWithoutReusingIds() {
		given(repository.findRegistrationIds("user", "phone")).willReturn(List.of("old-one", "old-two"));
		given(repository.replaceRegistration(eq("user"), eq("phone"), anyString(), eq("same"), anyString()))
				.willReturn(1);

		adapter.registerPushToken("user", "same", "phone");

		var ids = ArgumentCaptor.forClass(String.class);
		then(repository).should().replaceRegistration(eq("user"), eq("phone"), eq("old-one"), eq("same"), ids.capture());
		then(repository).should().replaceRegistration(eq("user"), eq("phone"), eq("old-two"), eq("same"), ids.capture());
		assertThat(ids.getAllValues()).doesNotHaveDuplicates().allSatisfy(id -> UUID.fromString(id));
		then(repository).should(never()).save(org.mockito.ArgumentMatchers.any());
	}

	@Test
	void insertsWhenCapturedRegistrationsWereAlreadyDeleted() {
		given(repository.findRegistrationIds("user", "phone")).willReturn(List.of("old"));
		adapter.registerPushToken("user", "token", "phone");
		then(repository).should().replaceRegistration(eq("user"), eq("phone"), eq("old"), eq("token"), anyString());
		then(repository).should().save(org.mockito.ArgumentMatchers.any(FcmToken.class));
	}

	@Test
	void insertsNewDeviceRegistration() {
		adapter.registerPushToken("user", "token", "phone");
		then(repository).should().save(org.mockito.ArgumentMatchers.any(FcmToken.class));
	}

	@Test
	void revokesOnlyCapturedRegistrationsAndFailedDeliveryToken() {
		adapter.revokePushToken("bad-token");
		adapter.revokeDevicePushRegistrations(List.of("old"));
		then(repository).should().deleteByToken("bad-token");
		then(repository).should().deleteRegistrations(List.of("old"));
	}
}
