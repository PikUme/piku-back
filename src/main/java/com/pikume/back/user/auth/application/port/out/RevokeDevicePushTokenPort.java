package com.pikume.back.user.auth.application.port.out;

import java.util.List;

public interface RevokeDevicePushTokenPort {
	List<Long> findDevicePushRegistrations(String userId, String deviceId);
	void revokeDevicePushRegistrations(List<Long> ids);
}
