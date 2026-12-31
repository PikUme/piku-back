package com.pikume.back.notification.adapter.out.persistence;

import java.util.List;

import com.pikume.back.notification.application.port.out.LoadPushDeliveryTokensPort;
import com.pikume.back.notification.application.port.out.RegisterPushTokenPort;
import com.pikume.back.notification.application.port.out.RevokePushTokenPort;
import com.pikume.back.notification.domain.FcmToken;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
@Profile("prod")
@RequiredArgsConstructor
@Slf4j
public class FcmTokenPersistenceAdapter implements
		LoadPushDeliveryTokensPort,
		RegisterPushTokenPort,
		RevokePushTokenPort {

	private final FcmTokenJpaRepository fcmTokenJpaRepository;

	@Override
	public Set<String> loadPushDeliveryTokens(String userId) {
		return fcmTokenJpaRepository.findAllByUserId(userId).stream()
				.map(FcmToken::getToken)
				.collect(Collectors.toSet());
	}

	@Override
	@Transactional
	public void registerPushToken(String userId, String token, String deviceId) {
		var registrations = fcmTokenJpaRepository.findRegistrationIds(userId, deviceId);
		int updated = 0;
		for (String registration : registrations) {
			updated += fcmTokenJpaRepository.replaceRegistration(userId, deviceId, registration, token, UUID.randomUUID().toString());
		}
		if (updated == 0) fcmTokenJpaRepository.save(new FcmToken(userId, token, deviceId));
	}

	@Override
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void revokePushToken(String token) {
		fcmTokenJpaRepository.deleteByToken(token);
		log.info("event=fcm_token_deleted outcome=success");
	}

	@Override
	public List<String> findDevicePushRegistrations(String userId, String deviceId) {
		return fcmTokenJpaRepository.findRegistrationIds(userId, deviceId);
	}

	@Override
	@Transactional
	public void revokeDevicePushRegistrations(List<String> ids) {
		if (!ids.isEmpty()) fcmTokenJpaRepository.deleteRegistrations(ids);
	}

}
