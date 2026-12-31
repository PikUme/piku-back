package com.pikume.back.notification.application.service;

import java.util.List;

import com.pikume.back.notification.application.port.in.RegisterPushTokenUseCase;
import com.pikume.back.notification.application.port.in.RevokePushTokenUseCase;
import com.pikume.back.notification.application.port.out.RegisterPushTokenPort;
import com.pikume.back.notification.application.port.out.RevokePushTokenPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
@Slf4j
public class PushTokenService implements RegisterPushTokenUseCase, RevokePushTokenUseCase {

	private final RegisterPushTokenPort registerPushTokenPort;
	private final RevokePushTokenPort revokePushTokenPort;

	@Override
	public void registerPushToken(String userId, String token, String deviceId) {
		log.info("event=fcm_token_save_requested userId={}", userId);
		registerPushTokenPort.registerPushToken(userId, token, deviceId);
	}

	@Override
	public List<String> findDevicePushRegistrations(String userId, String deviceId) {
		return revokePushTokenPort.findDevicePushRegistrations(userId, deviceId);
	}

	@Override
	public void revokeDevicePushRegistrations(List<String> ids) {
		revokePushTokenPort.revokeDevicePushRegistrations(ids);
	}

}
