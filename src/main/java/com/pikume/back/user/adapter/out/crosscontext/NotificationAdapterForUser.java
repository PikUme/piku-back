package com.pikume.back.user.adapter.out.crosscontext;

import java.util.List;

import com.pikume.back.notification.application.port.in.RevokePushTokenUseCase;
import com.pikume.back.user.auth.application.port.out.RevokeDevicePushTokenPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class NotificationAdapterForUser implements RevokeDevicePushTokenPort {
	private final RevokePushTokenUseCase revokePushTokenUseCase;

	@Override
	public List<String> findDevicePushRegistrations(String userId, String deviceId) {
		return revokePushTokenUseCase.findDevicePushRegistrations(userId, deviceId);
	}

	@Override
	public void revokeDevicePushRegistrations(List<String> ids) {
		revokePushTokenUseCase.revokeDevicePushRegistrations(ids);
	}

}
