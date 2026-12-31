package com.pikume.back.notification.adapter.out.persistence;

import com.pikume.back.notification.application.port.out.LoadPushDeliveryTokensPort;
import com.pikume.back.notification.application.port.out.RegisterPushTokenPort;
import com.pikume.back.notification.application.port.out.RevokePushTokenPort;
import com.pikume.back.notification.domain.FcmToken;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Component
@Profile("prod")
@Slf4j
public class FcmTokenPersistenceAdapter implements
		LoadPushDeliveryTokensPort,
		RegisterPushTokenPort,
		RevokePushTokenPort {

	private final FcmTokenJpaRepository fcmTokenJpaRepository;
	private final TransactionTemplate registrationTransaction;

	public FcmTokenPersistenceAdapter(FcmTokenJpaRepository repository, PlatformTransactionManager transactions) {
		this.fcmTokenJpaRepository = repository;
		this.registrationTransaction = new TransactionTemplate(transactions);
		this.registrationTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.registrationTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
	}

	@Override
	public Set<String> loadPushDeliveryTokens(String userId) {
		return fcmTokenJpaRepository.findAllByUserId(userId).stream()
				.map(FcmToken::getToken)
				.collect(Collectors.toSet());
	}

	@Override
	public void registerPushToken(String userId, String token, String deviceId) {
		for (int attempt = 1; ; attempt++) {
			try {
				registrationTransaction.executeWithoutResult(status -> {
					FcmToken registration = fcmTokenJpaRepository.saveAndFlush(new FcmToken(userId, token, deviceId));
					fcmTokenJpaRepository.deleteOtherRegistrations(userId, deviceId, registration.getId());
				});
				return;
			} catch (PessimisticLockingFailureException exception) {
				if (attempt >= 3) throw exception;
			}
		}
	}

	@Override
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void revokePushToken(String token) {
		fcmTokenJpaRepository.deleteByToken(token);
		log.info("event=fcm_token_deleted outcome=success");
	}

	@Override
	@Transactional
	public List<Long> findDevicePushRegistrations(String userId, String deviceId) {
		return fcmTokenJpaRepository.findRegistrationIds(userId, deviceId);
	}

	@Override
	@Transactional
	public void revokeDevicePushRegistrations(List<Long> ids) {
		if (!ids.isEmpty()) fcmTokenJpaRepository.deleteRegistrations(ids);
	}
}
