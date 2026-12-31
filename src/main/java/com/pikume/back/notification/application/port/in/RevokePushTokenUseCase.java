package com.pikume.back.notification.application.port.in;

import java.util.List;

public interface RevokePushTokenUseCase {
	List<String> findDevicePushRegistrations(String userId, String deviceId);
	void revokeDevicePushRegistrations(List<String> ids);
}
