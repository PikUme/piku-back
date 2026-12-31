package com.pikume.back.notification.application.port.out;

import java.util.List;

public interface RevokePushTokenPort {
	void revokePushToken(String token);
	List<String> findDevicePushRegistrations(String userId, String deviceId);
	void revokeDevicePushRegistrations(List<String> ids);
}
