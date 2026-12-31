package com.pikume.back.user.auth.application.port.out;

import java.util.List;

public interface RevokeDevicePushTokenPort {
	List<String> findDevicePushRegistrations(String userId, String deviceId);
	void revokeDevicePushRegistrations(List<String> ids);
}
