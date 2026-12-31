package com.pikume.back.notification.adapter.out.persistence;

import com.pikume.back.notification.domain.FcmToken;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.BDDMockito.then;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;

@ExtendWith(MockitoExtension.class)
class FcmTokenPersistenceAdapterTest {
	@InjectMocks private FcmTokenPersistenceAdapter adapter;
	@Mock private FcmTokenJpaRepository repository;
	@Mock private PlatformTransactionManager transactions;

	@Test
	void insertsNewRegistrationBeforeRemovingOlderIds() {
		FcmToken registration = mock(FcmToken.class);
		given(transactions.getTransaction(any())).willReturn(new SimpleTransactionStatus());
		given(registration.getId()).willReturn(42L);
		given(repository.saveAndFlush(any(FcmToken.class))).willReturn(registration);

		adapter.registerPushToken("user", "token", "phone");

		var order = org.mockito.Mockito.inOrder(repository);
		order.verify(repository).saveAndFlush(any(FcmToken.class));
		order.verify(repository).deleteOtherRegistrations("user", "phone", 42L);
	}

	@Test
	void capturesAndDeletesOnlyIdentifiedRegistrations() {
		given(repository.findRegistrationIds("user", "phone")).willReturn(List.of(1L, 2L));
		assertThat(adapter.findDevicePushRegistrations("user", "phone")).containsExactly(1L, 2L);
		adapter.revokeDevicePushRegistrations(List.of(1L, 2L));
		adapter.revokeDevicePushRegistrations(List.of());
		then(repository).should().deleteRegistrations(List.of(1L, 2L));
		then(repository).should(never()).deleteRegistrations(List.of());
	}

	@Test
	void retriesRegistrationInANewTransactionAfterLockConflict() {
		FcmToken registration = mock(FcmToken.class);
		given(registration.getId()).willReturn(42L);
		given(transactions.getTransaction(any())).willAnswer(invocation -> new SimpleTransactionStatus());
		given(repository.saveAndFlush(any(FcmToken.class))).willReturn(registration);
		doThrow(new CannotAcquireLockException("conflict")).doNothing()
				.when(repository).deleteOtherRegistrations("user", "phone", 42L);

		adapter.registerPushToken("user", "token", "phone");

		verify(transactions).rollback(any());
		verify(transactions).commit(any());
		verify(repository, times(2)).saveAndFlush(any(FcmToken.class));
	}

	@Test
	void deduplicatesDeliveryTokensAndRevokesFailedToken() {
		given(repository.findAllByUserId("user")).willReturn(List.of(
				new FcmToken("user", "token", "one"), new FcmToken("user", "token", "two")));
		assertThat(adapter.loadPushDeliveryTokens("user")).containsExactly("token");
		adapter.revokePushToken("bad-token");
		then(repository).should().deleteByToken("bad-token");
	}
}
