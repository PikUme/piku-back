package com.pikume.back.notification.application.port.out;

import java.util.List;

public interface RevokePushTokenPort {

	void revokePushToken(String token);

	List<Long> findDevicePushRegistrations(String userId, String deviceId);
	void revokeDevicePushRegistrations(List<Long> ids);
}
